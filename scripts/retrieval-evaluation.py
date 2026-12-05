import argparse
import csv
import hashlib
import json
import math
import os
import platform
import re
import statistics
import subprocess
import sys
import time
import uuid
from collections import Counter, defaultdict
from datetime import datetime, timezone
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
EVALUATION = ROOT / "knowledge" / "evaluation"
DEFAULT_INPUT = EVALUATION / "golden-set-v4-exploratory.jsonl"
DEFAULT_SCHEMA = EVALUATION / "golden-set-v3.schema.json"
DEFAULT_SNAPSHOT = EVALUATION / "corpus-snapshot-v2.json"
DEFAULT_POOL = EVALUATION / "document-candidate-pools-v3.jsonl"
DEFAULT_V2 = EVALUATION / "golden-set-v2.jsonl"
RUNNER_TEST = "RetrievalEvaluationHarnessIT"
STRATEGIES = (
    "lexical",
    "vector",
    "hybrid-rrf",
    "hybrid-reranker",
)


class EvaluationError(Exception):
    pass


def sha256_bytes(value):
    return hashlib.sha256(value).hexdigest()


def read_json(path):
    with path.open(encoding="utf-8") as stream:
        return json.load(stream)


def read_jsonl(path):
    rows = []
    with path.open(encoding="utf-8") as stream:
        for line_number, line in enumerate(stream, start=1):
            if not line.strip():
                continue
            try:
                rows.append(json.loads(line))
            except json.JSONDecodeError as error:
                raise EvaluationError(
                    f"{path.name}:{line_number}: invalid JSON"
                ) from error
    return rows


def validate_case_rows(rows, schema_path=DEFAULT_SCHEMA, expected_snapshot_id=None):
    try:
        from jsonschema import Draft202012Validator
    except ImportError as error:
        raise EvaluationError(
            "Install knowledge/evaluation/requirements.txt for JSON Schema validation"
        ) from error

    validator = Draft202012Validator(read_json(schema_path))
    valid = []
    skipped = []
    seen = set()
    for line_number, row in enumerate(rows, start=1):
        issues = sorted(
            validator.iter_errors(row),
            key=lambda issue: list(issue.absolute_path),
        )
        case_id = row.get("case_id") if isinstance(row, dict) else None
        if issues:
            skipped.append({
                "line": line_number,
                "case_id": case_id,
                "reason": "SCHEMA_INVALID: " + "; ".join(
                    issue.message for issue in issues[:3]
                ),
            })
            continue
        if (
            expected_snapshot_id is not None
            and row["corpus_snapshot"]["id"] != expected_snapshot_id
        ):
            skipped.append({
                "line": line_number,
                "case_id": case_id,
                "reason": "CORPUS_SNAPSHOT_MISMATCH",
            })
            continue
        if case_id in seen:
            skipped.append({
                "line": line_number,
                "case_id": case_id,
                "reason": "DUPLICATE_CASE_ID",
            })
            continue
        seen.add(case_id)
        valid.append(row)
    return valid, skipped


def tool_name(record):
    for tool in record["technical_context"].get("tools", []):
        name = tool.get("name", "").strip()
        if name.casefold() in {"maven", "gradle"}:
            return name
    return "Java"


def resolve_query(record, v2_by_id):
    query = record.get("query", {}).get("primary")
    if isinstance(query, str) and query.strip():
        return query.strip(), record["query"].get("status", "RECORDED")

    source = v2_by_id.get(record["case_id"])
    if source is None:
        return None, "MISSING_QUERY_AND_SOURCE_CATEGORY"
    error_category = source.get("expected", {}).get("observed_error")
    if not isinstance(error_category, str) or not error_category.strip():
        return None, "MISSING_QUERY_AND_SOURCE_CATEGORY"
    query = (
        f"How can I diagnose {error_category.strip()} "
        f"in a {tool_name(record)} build?"
    )
    return query, "SYNTHETIC_FROM_V2_ERROR_CATEGORY"


def corpus_snapshot(snapshot_path=DEFAULT_SNAPSHOT):
    snapshot = read_json(snapshot_path)
    actual_documents = []
    for entry in snapshot.get("documents", []):
        path = (ROOT / entry["path"]).resolve()
        if ROOT.resolve() not in path.parents or not path.is_file():
            raise EvaluationError(
                f"Corpus document missing or outside workspace: {entry['path']}"
            )
        digest = sha256_bytes(path.read_bytes())
        if digest != entry["sha256"]:
            raise EvaluationError(
                f"Corpus snapshot hash mismatch for {entry['path']}"
            )
        actual_documents.append({
            "path": entry["path"],
            "sha256": digest,
        })
    return snapshot, actual_documents


def validated_qrels(record, passage_refs=None):
    review = record.get("human_review", {})
    if (
        record.get("annotation_status") != "HUMAN_VALIDATED"
        or review.get("status") != "HUMAN_VALIDATED"
        or not review.get("reviewer_id")
        or not review.get("reviewed_at_utc")
        or record.get("query", {}).get("status") != "HUMAN_VALIDATED"
        or record.get("query", {}).get("review_status") != "HUMAN_VALIDATED"
    ):
        return None

    qrels = record.get("relevant_passages")
    if not isinstance(qrels, list) or not qrels:
        return None
    grades = {}
    seen = set()
    for qrel in qrels:
        if (
            qrel.get("annotation_status") != "HUMAN_VALIDATED"
            or qrel.get("human_validation") != "HUMAN_VALIDATED"
            or not isinstance(qrel.get("relevance"), int)
            or qrel["relevance"] not in (0, 1, 2)
            or not isinstance(qrel.get("passage_id"), str)
        ):
            return None
        passage_id = qrel["passage_id"]
        if passage_id in seen:
            return None
        if passage_refs is not None:
            reference = passage_refs.get(passage_id)
            if reference is None or any(
                qrel.get(key) != reference.get(key)
                for key in (
                    "document_path",
                    "document_sha256",
                    "start_offset",
                    "end_offset",
                    "passage_sha256",
                    "text",
                )
            ):
                return None
        seen.add(passage_id)
        grades[passage_id] = qrel["relevance"]
    return grades


def discounted_gain(grades, k=5):
    return sum(
        (2 ** grade - 1) / math.log2(rank + 1)
        for rank, grade in enumerate(grades[:k], start=1)
    )


def per_query_relevance(ranked_passage_ids, qrels, k=5):
    relevant = {passage_id for passage_id, grade in qrels.items() if grade > 0}
    top = ranked_passage_ids[:k]
    relevant_top = [passage_id for passage_id in top if qrels.get(passage_id, 0) > 0]
    hit = int(bool(relevant_top))
    precision = len(relevant_top) / k
    reciprocal_rank = next(
        (
            1.0 / rank
            for rank, passage_id in enumerate(top, start=1)
            if qrels.get(passage_id, 0) > 0
        ),
        0.0,
    )
    recall = len(set(relevant_top) & relevant) / len(relevant) if relevant else None
    dcg = discounted_gain([qrels.get(passage_id, 0) for passage_id in top], k)
    ideal = discounted_gain(sorted(qrels.values(), reverse=True), k)
    ndcg = dcg / ideal if ideal > 0 else None
    return {
        "hit_at_5": hit,
        "precision_at_5": precision,
        "recall_at_5": recall,
        "mrr": reciprocal_rank,
        "ndcg_at_5": ndcg,
    }


def relevance_summary(case_results, eligible_qrels):
    evaluated_case_ids = {row["case_id"] for row in case_results}
    eligible_by_id = {
        case_id: qrels for case_id, qrels in eligible_qrels.items()
        if case_id in evaluated_case_ids
    }
    valid_results = [
        row for row in case_results
        if row.get("status") == "SUCCESS"
        and row.get("repetition") == 0
        and row["case_id"] in eligible_by_id
    ]
    successful_case_ids = {row["case_id"] for row in valid_results}
    excluded = len(evaluated_case_ids) - len(eligible_by_id)
    eligible_without_success = len(eligible_by_id) - len(successful_case_ids)
    if not eligible_by_id:
        return {
            "status": "NOT_AVAILABLE",
            "reason": "No human-validated qrels with recorded reviewer evidence.",
            "eligible_cases": 0,
            "excluded_evaluated_cases": excluded,
            "eligible_cases_without_successful_results": 0,
            "metrics": {name: None for name in (
                "hit_at_5", "precision_at_5", "recall_at_5", "mrr", "ndcg_at_5"
            )},
            "metric_case_counts": {},
        }
    if any(row.get("result_limit", 0) < 5 for row in case_results):
        return {
            "status": "NOT_AVAILABLE",
            "reason": "Configured result limit is below the required top-5 cutoff.",
            "eligible_cases": len(eligible_by_id),
            "cases_with_successful_results": len(successful_case_ids),
            "excluded_evaluated_cases": excluded,
            "eligible_cases_without_successful_results": eligible_without_success,
            "metrics": {name: None for name in (
                "hit_at_5", "precision_at_5", "recall_at_5", "mrr", "ndcg_at_5"
            )},
            "metric_case_counts": {},
        }

    values = defaultdict(list)
    for row in valid_results:
        metrics = per_query_relevance(
            [candidate.get("passage_id") for candidate in row["candidates"]],
            eligible_by_id[row["case_id"]],
        )
        for name, value in metrics.items():
            if value is not None:
                values[name].append(value)
    expected_cases = len(eligible_by_id)
    metrics = {}
    counts = {}
    for name in ("hit_at_5", "precision_at_5", "recall_at_5", "mrr", "ndcg_at_5"):
        counts[name] = len(values[name])
        metrics[name] = (
            sum(values[name]) / len(values[name]) if values[name] else None
        )
    return {
        "status": "AVAILABLE" if valid_results else "NOT_AVAILABLE",
        "reason": (
            None if valid_results else
            "No eligible case had a successful retrieval result."
        ),
        "eligible_cases": expected_cases,
        "cases_with_successful_results": len(successful_case_ids),
        "excluded_evaluated_cases": excluded,
        "eligible_cases_without_successful_results": eligible_without_success,
        "metrics": metrics,
        "metric_case_counts": counts,
    }


def validate_result_fairness(rows, strategies):
    seen = {}
    for row in rows:
        key = (row["case_id"], row["repetition"])
        signature = (
            row.get("query"),
            row.get("query_source"),
            row.get("result_limit"),
        )
        prior = seen.setdefault(key, signature)
        if prior != signature:
            raise EvaluationError(
                f"Strategies received different query/config for "
                f"{row['case_id']} repeat {row['repetition']}"
            )
        if row.get("strategy") == "hybrid-reranker" and row.get("status") == "SUCCESS":
            if row.get("reranker_candidate_provenance_valid") is not True:
                raise EvaluationError(
                    f"Reranker provenance check failed for {row['case_id']}"
                )
    expected = set(strategies)
    for case_id, repetition in seen:
        present = {
            row["strategy"]
            for row in rows
            if row["case_id"] == case_id and row["repetition"] == repetition
        }
        if present != expected:
            raise EvaluationError(
                f"Strategy result set is incomplete for {case_id} repeat {repetition}"
            )


def percentile(values, percentile_value):
    if not values:
        return None
    ordered = sorted(values)
    index = max(
        0,
        min(
            len(ordered) - 1,
            math.ceil((percentile_value / 100) * len(ordered)) - 1,
        ),
    )
    return ordered[index]


def summarize_strategy(strategy, rows, eligible_qrels):
    run_rows = [row for row in rows if row["strategy"] == strategy]
    successes = [row for row in run_rows if row["status"] == "SUCCESS"]
    errors = [row for row in run_rows if row["status"] == "ERROR"]
    first_run_attempts = [row for row in run_rows if row["repetition"] == 0]
    first_runs = [row for row in successes if row["repetition"] == 0]
    latencies = [row["latency_ms"] for row in successes]
    returned = [row["result_count"] for row in first_runs]
    duplicates = sum(row["duplicate_count"] for row in first_runs)
    returned_total = sum(returned)
    by_case = defaultdict(list)
    for row in successes:
        by_case[row["case_id"]].append(row)
    stability_cases = []
    for case_rows in by_case.values():
        case_rows.sort(key=lambda row: row["repetition"])
        if len(case_rows) > 1:
            stability_cases.append(
                len({
                    tuple(
                        candidate["passage_id"]
                        for candidate in row["candidates"]
                    )
                    for row in case_rows
                }) == 1
            )
    relevance = relevance_summary(first_run_attempts, eligible_qrels)
    return {
        "strategy": strategy,
        "attempted_runs": len(run_rows),
        "evaluated_cases": len({row["case_id"] for row in first_run_attempts}),
        "successful_runs": len(successes),
        "error_runs": len(errors),
        "error_rate": len(errors) / len(run_rows) if run_rows else None,
        "empty_result_rate": (
            sum(row["result_count"] == 0 for row in first_runs) / len(first_runs)
            if first_runs else None
        ),
        "mean_returned_passages": (
            statistics.mean(returned) if returned else None
        ),
        "duplicate_passages": duplicates,
        "duplicate_passage_rate": (
            duplicates / returned_total if returned_total else None
        ),
        "latency_ms_mean": statistics.mean(latencies) if latencies else None,
        "latency_ms_p50": percentile(latencies, 50),
        "latency_ms_p95": percentile(latencies, 95),
        "stable_case_rate": (
            sum(stability_cases) / len(stability_cases)
            if stability_cases else None
        ),
        "stability_cases": len(stability_cases),
        "relevance": relevance,
        "errors": [
            {
                "case_id": row["case_id"],
                "repetition": row["repetition"],
                "error_type": row.get("error_type"),
                "error_message": row.get("error_message"),
            }
            for row in errors
        ],
    }


def format_metric(value):
    if value is None:
        return "NOT_AVAILABLE"
    return f"{value:.4f}"


def write_artifacts(output_dir, run):
    output_dir.mkdir(parents=True, exist_ok=True)
    results_path = output_dir / "retrieval-evaluation-results.json"
    csv_path = output_dir / "retrieval-evaluation-summary.csv"
    report_path = output_dir / "retrieval-evaluation-report.md"
    raw_path = output_dir / "retrieval-evaluation-raw.jsonl"

    results_path.write_text(
        json.dumps(run, ensure_ascii=False, indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )
    with raw_path.open("w", encoding="utf-8", newline="\n") as stream:
        for row in run["results"]:
            stream.write(json.dumps(row, ensure_ascii=False, sort_keys=True) + "\n")

    fieldnames = [
        "strategy", "attempted_runs", "evaluated_cases", "successful_runs",
        "error_runs", "error_rate", "empty_result_rate",
        "mean_returned_passages", "duplicate_passages", "duplicate_passage_rate",
        "latency_ms_mean", "latency_ms_p50", "latency_ms_p95",
        "stable_case_rate", "relevance_status", "eligible_qrel_cases",
        "excluded_cases_without_validated_qrels",
        "Hit@5", "Precision@5", "Recall@5", "MRR", "nDCG@5",
    ]
    with csv_path.open("w", encoding="utf-8-sig", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=fieldnames)
        writer.writeheader()
        for summary in run["strategy_summaries"]:
            relevance = summary["relevance"]
            metrics = relevance["metrics"]
            writer.writerow({
                "strategy": summary["strategy"],
                "attempted_runs": summary["attempted_runs"],
                "evaluated_cases": summary["evaluated_cases"],
                "successful_runs": summary["successful_runs"],
                "error_runs": summary["error_runs"],
                "error_rate": format_metric(summary["error_rate"]),
                "empty_result_rate": format_metric(summary["empty_result_rate"]),
                "mean_returned_passages": format_metric(summary["mean_returned_passages"]),
                "duplicate_passages": summary["duplicate_passages"],
                "duplicate_passage_rate": format_metric(summary["duplicate_passage_rate"]),
                "latency_ms_mean": format_metric(summary["latency_ms_mean"]),
                "latency_ms_p50": format_metric(summary["latency_ms_p50"]),
                "latency_ms_p95": format_metric(summary["latency_ms_p95"]),
                "stable_case_rate": format_metric(summary["stable_case_rate"]),
                "relevance_status": relevance["status"],
                "eligible_qrel_cases": relevance["eligible_cases"],
                "excluded_cases_without_validated_qrels": (
                    relevance["excluded_evaluated_cases"]
                ),
                "Hit@5": format_metric(metrics["hit_at_5"]),
                "Precision@5": format_metric(metrics["precision_at_5"]),
                "Recall@5": format_metric(metrics["recall_at_5"]),
                "MRR": format_metric(metrics["mrr"]),
                "nDCG@5": format_metric(metrics["ndcg_at_5"]),
            })

    lines = [
        "# Retrieval evaluation report",
        "",
        f"- Run ID: `{run['run_id']}`",
        f"- Dataset: `{run['dataset']['name']}` ({run['dataset']['version']}); "
        f"{run['dataset']['record_count']} input records, "
        f"{run['dataset']['evaluated_case_count']} evaluated, "
        f"{len(run['dataset']['skipped_cases'])} skipped.",
        f"- Corpus snapshot: `{run['corpus']['snapshot_id']}`; "
        f"{len(run['corpus']['documents'])} verified documents.",
        f"- Strategies: {', '.join(run['configuration']['strategies'])}.",
        f"- Result limit: {run['configuration']['result_limit']}; "
        f"repeats: {run['configuration']['repeats']}; "
        f"technology filter: {run['configuration']['technology_filter'] or 'none'}.",
        f"- Local embedding: `{run['configuration']['embedding_model']}`.",
        "",
        "## Technical measurements",
        "",
        "| Strategy | Cases | Errors | Error rate | Empty rate | Mean passages | "
        "Latency mean / p50 / p95 (ms) | Duplicate rate | Stable order rate |",
        "|---|---:|---:|---:|---:|---:|---:|---:|---:|",
    ]
    for summary in run["strategy_summaries"]:
        lines.append(
            f"| {summary['strategy']} | {summary['evaluated_cases']} | "
            f"{summary['error_runs']} | {format_metric(summary['error_rate'])} | "
            f"{format_metric(summary['empty_result_rate'])} | "
            f"{format_metric(summary['mean_returned_passages'])} | "
            f"{format_metric(summary['latency_ms_mean'])} / "
            f"{format_metric(summary['latency_ms_p50'])} / "
            f"{format_metric(summary['latency_ms_p95'])} | "
            f"{format_metric(summary['duplicate_passage_rate'])} | "
            f"{format_metric(summary['stable_case_rate'])} |"
        )
    lines.extend([
        "",
        "## Relevance measurements",
        "",
        "Only qrels with an explicit human-validated case, reviewer identity and "
        "timestamp, and individually human-validated passage judgments are eligible. "
        "LLM proposals and automatic structural checks are excluded.",
        "",
        "| Strategy | Status | Eligible cases | Excluded (no validated qrels) | "
        "Eligible without successful retrieval | Hit@5 | Precision@5 | Recall@5 | "
        "MRR | nDCG@5 |",
        "|---|---|---:|---:|---:|---:|---:|---:|---:|---:|",
    ])
    for summary in run["strategy_summaries"]:
        relevance = summary["relevance"]
        metrics = relevance["metrics"]
        lines.append(
            f"| {summary['strategy']} | {relevance['status']} | "
            f"{relevance['eligible_cases']} | "
            f"{relevance['excluded_evaluated_cases']} | "
            f"{relevance['eligible_cases_without_successful_results']} | "
            + " | ".join(format_metric(metrics[name]) for name in (
                "hit_at_5", "precision_at_5", "recall_at_5", "mrr", "ndcg_at_5"
            ))
            + " |"
        )
    lines.extend([
        "",
        "## Errors and skipped cases",
        "",
    ])
    if run["dataset"]["skipped_cases"]:
        lines.extend(
            f"- line {item['line']} ({item.get('case_id')}): {item['reason']}"
            for item in run["dataset"]["skipped_cases"]
        )
    else:
        lines.append("- None.")
    for summary in run["strategy_summaries"]:
        for error in summary["errors"]:
            lines.append(
                f"- {summary['strategy']} / {error['case_id']} / "
                f"repeat {error['repetition']}: {error['error_type']}: "
                f"{error['error_message']}"
            )
    lines.extend([
        "",
        "## Interpretation and limitations",
        "",
        "Technical latency, counts, empty/error/duplicate rates, and repeated-run "
        "stability describe this execution only; they do not establish relevance or "
        "that one strategy is more accurate. Synthetic queries are templates derived "
        "from existing v2 error-category metadata where v4 has no query. Vector "
        "retrieval uses the local token-hash embedding and the temporary paragraph "
        "index, not the production embedding provider or production chunking. The "
        "current reranker implementation is a pass-through over RRF, not a learned "
        "reranker. The v4 incidents remain candidate-only.",
        "",
        "## Reproducibility",
        "",
        f"- Dataset SHA-256: `{run['dataset']['sha256']}`",
        f"- Snapshot ID: `{run['corpus']['snapshot_id']}`",
        f"- Git revision: `{run['environment']['git_revision'] or 'unavailable'}`",
        f"- Python: `{run['environment']['python']}`; OS: "
        f"`{run['environment']['platform']}`",
        f"- Started UTC: `{run['started_at_utc']}`",
        "- External LLM/provider calls: none.",
        "",
    ])
    report_path.write_text("\n".join(lines), encoding="utf-8")
    return results_path, csv_path, report_path, raw_path


def command_for_maven(properties):
    wrapper = ROOT / "backend" / ("mvnw.cmd" if os.name == "nt" else "mvnw")
    if not wrapper.is_file():
        raise EvaluationError(f"Maven wrapper not found: {wrapper}")
    args = [
        str(wrapper),
        "-f",
        str(ROOT / "backend" / "pom.xml"),
        "-Dtest=__retrieval_evaluation_harness_skips_unit_tests__",
        "-DfailIfNoTests=false",
        "-Dsurefire.failIfNoSpecifiedTests=false",
        f"-Dit.test={RUNNER_TEST}",
        "-DskipTests=false",
        "verify",
    ]
    args.extend(f"-D{key}={value}" for key, value in properties.items())
    if os.name == "nt":
        return [
            os.environ.get("COMSPEC", "cmd.exe"),
            "/d",
            "/c",
            subprocess.list2cmdline(args),
        ]
    return args


def sanitize_maven_output(value):
    return re.sub(
        r"(?m)^(Using generated security password:)\s*\S+",
        r"\1 [REDACTED]",
        value,
    )


def run_evaluation(args):
    started_at = datetime.now(timezone.utc).isoformat()
    input_path = args.input.resolve()
    if not input_path.is_file():
        raise EvaluationError(f"Input dataset does not exist: {input_path}")
    source_bytes = input_path.read_bytes()
    rows = read_jsonl(input_path)
    snapshot, documents = corpus_snapshot()
    valid_rows, skipped = validate_case_rows(
        rows, expected_snapshot_id=snapshot["snapshot_id"]
    )
    v2_by_id = {
        row["case_id"]: row for row in read_jsonl(DEFAULT_V2)
    } if DEFAULT_V2.exists() else {}
    passage_refs_by_case = {
        row["case_id"]: {
            passage["passage_id"]: passage for passage in row.get("passages", [])
        }
        for row in read_jsonl(DEFAULT_POOL)
    } if DEFAULT_POOL.exists() else {}

    selected_strategies = list(STRATEGIES) if args.strategy == "all" else [args.strategy]
    if not 1 <= args.limit <= 50:
        raise EvaluationError("--limit must be between 1 and 50")
    if not 1 <= args.repeats <= 10:
        raise EvaluationError("--repeats must be between 1 and 10")
    technologies = [
        value.strip().upper().replace(" ", "_")
        for value in (args.technology or "").split(",")
        if value.strip()
    ]
    if any(len(value) > 30 for value in technologies):
        raise EvaluationError("technology filter values must be at most 30 characters")

    cases = []
    eligible_qrels = {}
    for record in valid_rows:
        query, query_source = resolve_query(record, v2_by_id)
        if query is None:
            skipped.append({
                "line": None,
                "case_id": record["case_id"],
                "reason": query_source,
            })
            continue
        cases.append({
            "case_id": record["case_id"],
            "query": query,
            "query_source": query_source,
        })
        qrels = validated_qrels(
            record,
            passage_refs_by_case.get(record["case_id"], {}),
        )
        if qrels is not None:
            eligible_qrels[record["case_id"]] = qrels

    run_id = str(uuid.uuid4())
    output_dir = args.output_dir.resolve() if args.output_dir else (
        EVALUATION / "runs" / run_id
    )
    output_dir.mkdir(parents=True, exist_ok=True)
    case_input = output_dir / "retrieval-evaluation-cases.json"
    raw_results_path = output_dir / "retrieval-evaluation-raw.jsonl"
    maven_log = output_dir / "maven-run.log"
    case_input.write_text(
        json.dumps({
            "snapshot_id": snapshot["snapshot_id"],
            "strategies": selected_strategies,
            "result_limit": args.limit,
            "repeats": args.repeats,
            "technologies": technologies,
            "cases": cases,
        }, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )
    if cases:
        properties = {
            "evaluation.repo-root": str(ROOT),
            "evaluation.cases": str(case_input),
            "evaluation.output": str(raw_results_path),
            "evaluation.snapshot": str(DEFAULT_SNAPSHOT.resolve()),
            "evaluation.pool": str(DEFAULT_POOL.resolve()),
            "evaluation.strategies": ",".join(selected_strategies),
            "evaluation.result-limit": str(args.limit),
            "evaluation.repeats": str(args.repeats),
            "evaluation.technologies": ",".join(technologies),
        }
        process = subprocess.run(
            command_for_maven(properties),
            cwd=ROOT,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            check=False,
        )
        maven_log.write_text(
            sanitize_maven_output(
                process.stdout + "\n--- STDERR ---\n" + process.stderr
            ),
            encoding="utf-8",
        )
        if process.returncode != 0:
            raise EvaluationError(
                f"Java retrieval runner failed with exit {process.returncode}; "
                f"see {maven_log}"
            )
        java_rows = read_jsonl(raw_results_path)
    else:
        java_rows = []
    validate_result_fairness(java_rows, selected_strategies)

    summaries = [
        summarize_strategy(strategy, java_rows, eligible_qrels)
        for strategy in selected_strategies
    ]
    revision = None
    try:
        revision_result = subprocess.run(
            ["git", "-C", str(ROOT), "rev-parse", "HEAD"],
            capture_output=True,
            text=True,
            encoding="utf-8",
            check=False,
        )
        if revision_result.returncode == 0:
            revision = revision_result.stdout.strip()
    except OSError:
        pass

    run = {
        "run_id": run_id,
        "started_at_utc": started_at,
        "dataset": {
            "name": input_path.stem,
            "version": next(
                (record["schema_version"] for record in valid_rows),
                "unknown",
            ),
            "path": str(input_path.relative_to(ROOT))
            if ROOT in input_path.parents else str(input_path),
            "sha256": sha256_bytes(source_bytes),
            "record_count": len(rows),
            "evaluated_case_count": len(cases),
            "skipped_cases": skipped,
            "query_sources": dict(Counter(case["query_source"] for case in cases)),
            "eligible_human_qrel_cases": len(eligible_qrels),
            "cases_excluded_no_validated_qrels": len(cases) - len(eligible_qrels),
        },
        "corpus": {
            "snapshot_id": snapshot["snapshot_id"],
            "documents": documents,
        },
        "configuration": {
            "strategies": selected_strategies,
            "result_limit": args.limit,
            "candidate_limit": 200,
            "repeats": args.repeats,
            "technology_filter": technologies,
            "filters": {
                "active_only": True,
                "indexed_only": True,
                "technologies": technologies,
                "languages": [],
            },
            "embedding_model": "local-token-hash-v1",
            "index_representation": "frozen-corpus-paragraph-pool",
            "reranker": "configured-production-bean (current implementation: RRF pass-through)",
            "context_budget": "not applicable: retrieval-only run",
            "external_provider_calls": 0,
        },
        "environment": {
            "python": platform.python_version(),
            "platform": platform.platform(),
            "git_revision": revision,
        },
        "results": java_rows,
        "strategy_summaries": summaries,
    }
    paths = write_artifacts(output_dir, run)
    print(f"Evaluation artifacts written to {output_dir}")
    for path in paths:
        print(f"  {path.name}")
    return 0


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="Run offline retrieval comparisons against a frozen corpus."
    )
    parser.add_argument("--input", type=Path, default=DEFAULT_INPUT)
    parser.add_argument(
        "--strategy",
        choices=("all", *STRATEGIES),
        default="all",
    )
    parser.add_argument("--limit", type=int, default=5, help="Top results per case.")
    parser.add_argument("--repeats", type=int, default=2)
    parser.add_argument(
        "--output-dir",
        type=Path,
        help="Output directory (default: knowledge/evaluation/runs/<run-id>).",
    )
    parser.add_argument(
        "--technology",
        help="Optional comma-separated technology metadata filter, e.g. MAVEN,JAVA.",
    )
    args = parser.parse_args(argv)
    try:
        return run_evaluation(args)
    except (EvaluationError, OSError, ValueError, KeyError) as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
