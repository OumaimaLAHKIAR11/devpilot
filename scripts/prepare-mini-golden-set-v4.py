import argparse
import copy
import csv
import hashlib
import importlib.util
import json
import sys
from collections import Counter
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
EVALUATION = ROOT / "knowledge" / "evaluation"
WORKFLOW_PATH = ROOT / "scripts" / "golden-set-llm-assist.py"
V3_PATH = EVALUATION / "golden-set-v3-llm-assisted.jsonl"
V3_POOL_PATH = EVALUATION / "document-candidate-pools-v3.jsonl"
V3_SCHEMA_PATH = EVALUATION / "golden-set-v3.schema.json"
SNAPSHOT_PATH = EVALUATION / "corpus-snapshot-v2.json"
OUTPUT_PATH = EVALUATION / "golden-set-v4-exploratory.jsonl"
POOL_OUTPUT_PATH = EVALUATION / "document-candidate-pools-v4.jsonl"
QUEUE_PATH = EVALUATION / "human-review-queue-v4.csv"
REPORT_PATH = EVALUATION / "phase-10.5-mini-golden-set-report.md"
MAX_CASES = 10
PASSAGES_PER_DOCUMENT = 3
MAX_PASSAGES_PER_CASE = 30

SPEC = importlib.util.spec_from_file_location("golden_set_llm_assist", WORKFLOW_PATH)
WORKFLOW = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(WORKFLOW)


def read_json(path):
    with path.open(encoding="utf-8") as stream:
        return json.load(stream)


def read_jsonl(path):
    return WORKFLOW.read_jsonl(path)


def write_jsonl(path, rows):
    WORKFLOW.write_jsonl(path, rows)


def build_tool(record):
    tools = record["technical_context"].get("tools", [])
    for tool in tools:
        if tool.get("name", "").casefold() in {"maven", "gradle"}:
            return tool["name"]
    return "UNKNOWN"


def select_cases(records, categories, limit=MAX_CASES):
    if limit < 1 or limit > MAX_CASES:
        raise ValueError(f"sample size must be from 1 to {MAX_CASES}")
    selected = []
    selected_ids = set()
    groups = {}
    for record in records:
        groups.setdefault(build_tool(record), []).append(record)

    tools = [tool for tool in ("Maven", "Gradle") if tool in groups]
    if not tools:
        raise ValueError("no Maven or Gradle candidates are available")

    quota, remainder = divmod(limit, len(tools))
    for index, tool in enumerate(tools):
        group_limit = quota + (1 if index < remainder else 0)
        candidates = groups[tool]
        category_order = []
        by_category = {}
        for record in candidates:
            category = categories.get(record["case_id"], "unknown")
            if category not in by_category:
                by_category[category] = []
                category_order.append(category)
            by_category[category].append(record)

        chosen = []
        for category in category_order:
            if len(chosen) >= group_limit:
                break
            candidate = by_category[category][0]
            if candidate["case_id"] not in selected_ids:
                chosen.append(candidate)
                selected_ids.add(candidate["case_id"])
        for candidate in candidates:
            if len(chosen) >= group_limit:
                break
            if candidate["case_id"] not in selected_ids:
                chosen.append(candidate)
                selected_ids.add(candidate["case_id"])
        selected.extend(chosen)

    return selected[:limit]


def prepare_record(record):
    prepared = copy.deepcopy(record)
    prepared["annotation_method"] = "PREPARED_AWAITING_LLM_AUTHORIZATION"
    prepared["annotation_status"] = "NEEDS_REVIEW"
    prepared["automatic_verification"] = {
        "status": "NOT_RUN",
        "checks": [],
        "invalid_references": [],
        "human_review_required": True,
        "semantic_relevance_proven": False,
    }
    return prepared


def sample_case_pool(pool):
    by_document = {}
    for passage in pool["passages"]:
        by_document.setdefault(passage["document_path"], []).append(passage)

    chosen = []
    chosen_ids = set()
    for document_path in sorted(by_document):
        candidates = sorted(
            by_document[document_path],
            key=lambda passage: hashlib.sha256(
                f"{pool['case_id']}|{passage['passage_id']}".encode("utf-8")
            ).hexdigest(),
        )
        for passage in candidates[:PASSAGES_PER_DOCUMENT]:
            chosen.append(passage)
            chosen_ids.add(passage["passage_id"])

    if len(chosen) < MAX_PASSAGES_PER_CASE:
        remaining = [
            passage
            for passage in pool["passages"]
            if passage["passage_id"] not in chosen_ids
        ]
        remaining.sort(
            key=lambda passage: hashlib.sha256(
                f"{pool['case_id']}|{passage['passage_id']}".encode("utf-8")
            ).hexdigest()
        )
        chosen.extend(remaining[:MAX_PASSAGES_PER_CASE - len(chosen)])

    return {
        **pool,
        "passages": sorted(chosen, key=lambda passage: passage["passage_id"]),
        "pool_status": "READY_FOR_LLM_PROPOSAL",
        "selection_note": (
            "Deterministic, document-stratified sample from independent_corpus_scan; "
            "not a retrieval result and not semantically ranked."
        ),
    }


def write_review_queue(records, categories):
    fields = [
        "case_id",
        "repository",
        "build_tool",
        "observed_error_category",
        "priority",
        "review_tasks",
        "status",
    ]
    with QUEUE_PATH.open("w", encoding="utf-8-sig", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=fields)
        writer.writeheader()
        for record in records:
            writer.writerow({
                "case_id": record["case_id"],
                "repository": record["source"]["repository"],
                "build_tool": build_tool(record),
                "observed_error_category": categories.get(record["case_id"], "unknown"),
                "priority": "Before external transfer",
                "review_tasks": (
                    "Review provenance, license status, and machine-redacted excerpt; "
                    "confirm suitability for external transmission"
                ),
                "status": "NOT_REVIEWED",
            })


def validate(records, pools, snapshot):
    try:
        from jsonschema import Draft202012Validator
    except ImportError as error:
        raise RuntimeError(
            "Install knowledge/evaluation/requirements.txt for schema validation"
        ) from error

    schema = read_json(V3_SCHEMA_PATH)
    validator = Draft202012Validator(schema)
    errors = []
    seen_case_ids = set()
    for index, record in enumerate(records, start=1):
        errors.extend(
            f"record {index}: {issue.message}"
            for issue in validator.iter_errors(record)
        )
        if record["case_id"] in seen_case_ids:
            errors.append(f"{record['case_id']}: duplicate case ID")
        seen_case_ids.add(record["case_id"])
        if record["corpus_snapshot"]["id"] != snapshot["snapshot_id"]:
            errors.append(f"{record['case_id']}: corpus snapshot mismatch")
        if WORKFLOW.scan_known_secrets(record["logs"]["excerpt"]):
            errors.append(f"{record['case_id']}: known-secret pattern detected")
        source_path = (ROOT / record["source"]["log_path"]).resolve()
        if ROOT.resolve() not in source_path.parents or not source_path.is_file():
            errors.append(f"{record['case_id']}: source log missing/outside repository")
        elif WORKFLOW.sha256_bytes(source_path.read_bytes()) != record["source"]["source_hash"]:
            errors.append(f"{record['case_id']}: source SHA-256 mismatch")

    errors.extend(WORKFLOW.verify_passages(pools, snapshot))
    pool_ids = {pool["case_id"] for pool in pools}
    record_ids = {record["case_id"] for record in records}
    if pool_ids != record_ids:
        errors.append("candidate records and passage pools have different case IDs")
    if any(record["relevant_passages"] for record in records):
        errors.append("prepared candidate unexpectedly contains qrel annotations")
    if any(record["generated_analysis"]["status"] != "NOT_GENERATED_NO_LLM_CALL"
           for record in records):
        errors.append("prepared candidate unexpectedly contains an LLM analysis")
    return errors


def write_report(records, pools, errors, categories):
    qualification = Counter(
        record["source"]["qualification_status"] for record in records
    )
    tools = Counter(build_tool(record) for record in records)
    error_categories = Counter(
        categories.get(record["case_id"], "unknown") for record in records
    )
    passage_count = sum(len(pool["passages"]) for pool in pools)
    verified_passages = passage_count if not errors else 0
    report = [
        "# Phase 10.5 — Mini Golden Set status",
        "",
        "## Verdict",
        "",
        "**PREPARED_AWAITING_LLM_AUTHORIZATION** — the v4 file is a prepared "
        "sample, not an LLM-generated mini Golden Set. No provider request was made.",
        "",
        "## External-transfer gate",
        "",
        "- Existing configuration identifies Azure OpenAI / an OpenAI-compatible "
        "endpoint and model `gpt-5-mini` (`application.yml` and the Phase 10.4 workflow).",
        "- No explicit approval to transfer these data was present in the request or "
        "configuration inspected. The mere presence of credentials would not count as approval.",
        "- The incident-analysis request would include case/source metadata, technical "
        "context, and the machine-redacted log excerpt.",
        "- The qrel request would include the generated diagnostic query and analysis, "
        "plus exact corpus passage text, document paths, hashes, and offsets.",
        "- No API key was read, printed, or used. No external call was attempted.",
        "",
        "## Prepared sample",
        "",
        f"- Existing candidates selected: {len(records)} of the 30 available (maximum 10).",
        f"- Build-tool coverage: {dict(tools)}.",
        f"- Source error-category coverage: {dict(error_categories)}.",
        f"- Phase 10.3 qualification status: {dict(qualification)}.",
        f"- LLM incident analyses: 0; LLM qrel proposals: 0; qrel annotations: 0.",
        f"- Passage candidates: {passage_count} across {len(pools)} cases, selected "
        f"deterministically with up to {PASSAGES_PER_DOCUMENT} passages per document.",
        "- Passage discovery is only `independent_corpus_scan`; no lexical, vector, "
        "hybrid, reranker, or human-manual results were available.",
        "- Root causes and answerability remain unassessed; no incident was invented "
        "or promoted to `QUALIFIED`.",
        "",
        "## Automatic checks and human status",
        "",
        f"- Candidate schema/source/safety checks: {len(records) if not errors else 0}/"
        f"{len(records)} passed.",
        f"- Passage source references (document hash, UTF-8 byte offsets, passage hash): "
        f"{verified_passages}/{passage_count} passed.",
        f"- Automatic validation errors: {len(errors)}.",
        "- `AUTOMATICALLY_VERIFIED` denotes structural/provenance checks only; it "
        "does not establish semantic relevance, answerability, or diagnosis.",
        "- Human validations: 0; all selected cases require review.",
        "- The candidate file reuses the v3 schema (schema version 3.0); v4 denotes "
        "the exploratory sample release, not a new annotation schema.",
        "",
        "## Limits and next step",
        "",
        "The sample is a deterministic subset of 30 unqualified Maven/Gradle "
        "candidates, not a representative benchmark. Versions are mostly unavailable; "
        "source licensing/provenance and redaction remain unresolved. The current "
        "corpus candidate pool does not include production retrieval output.",
        "",
        "After explicit transfer authorization and human review of excerpts, adapt "
        "the Phase 10.4 provider runner to consume this v4 subset (its current CLI "
        "targets v3/30 cases), then inspect every proposed reference and retain LLM "
        "labels as proposals. Do not pass v4 data to the existing v3 commands as-is. "
        "Next, implement the retrieval evaluation harness and compare lexical, "
        "vector, hybrid RRF, and reranker configurations on the same approved queries "
        "and frozen corpus.",
        "",
    ]
    if errors:
        report.extend(["### Validation errors", ""])
        report.extend(f"- {error}" for error in errors)
        report.append("")
    REPORT_PATH.write_text("\n".join(report), encoding="utf-8")


def prepare(limit):
    records = read_jsonl(V3_PATH)
    v2_records = read_jsonl(EVALUATION / "golden-set-v2.jsonl")
    categories = {
        record["case_id"]: record["expected"]["observed_error"]
        for record in v2_records
    }
    source_pools = read_jsonl(V3_POOL_PATH)
    snapshot = read_json(SNAPSHOT_PATH)
    chosen = select_cases(records, categories, limit)
    chosen_ids = {record["case_id"] for record in chosen}
    prepared = [prepare_record(record) for record in chosen]
    pools_by_id = {pool["case_id"]: pool for pool in source_pools}
    pools = [
        sample_case_pool(pools_by_id[record["case_id"]])
        for record in prepared
    ]
    errors = validate(prepared, pools, snapshot)
    if not errors:
        for record in prepared:
            record["automatic_verification"]["status"] = "AUTOMATICALLY_VERIFIED"
            record["automatic_verification"]["checks"] = [
                "v3 schema valid",
                "source log SHA-256 matches",
                "frozen corpus snapshot matches",
                "passage document SHA-256, UTF-8 byte offsets and passage SHA-256 verified",
                "known-secret pattern scan passed",
            ]
    write_jsonl(OUTPUT_PATH, prepared)
    write_jsonl(POOL_OUTPUT_PATH, pools)
    write_review_queue(prepared, categories)
    write_report(prepared, pools, errors, categories)
    if errors:
        print("\n".join(errors), file=sys.stderr)
        print(f"FAILED: {len(errors)} validation error(s).", file=sys.stderr)
        return 1
    print(
        f"Prepared {len(prepared)} cases and "
        f"{sum(len(pool['passages']) for pool in pools)} verified passages. "
        "LLM calls: 0; human validations: 0."
    )
    return 0


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="Prepare a small, source-verified v4 sample without LLM calls."
    )
    parser.add_argument("--limit", type=int, default=MAX_CASES)
    args = parser.parse_args(argv)
    try:
        return prepare(args.limit)
    except (OSError, KeyError, ValueError, RuntimeError) as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
