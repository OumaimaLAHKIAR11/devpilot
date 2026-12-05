import argparse
import hashlib
import json
import re
import sys
from collections import defaultdict
from pathlib import Path

try:
    from jsonschema import Draft202012Validator
except ImportError:
    print(
        "Missing validation dependency. Install with: "
        "python -m pip install -r knowledge/evaluation/requirements.txt",
        file=sys.stderr,
    )
    raise SystemExit(2)


ROOT = Path(__file__).resolve().parents[1]
SCHEMA_PATH = ROOT / "knowledge" / "evaluation" / "golden-set-v2.schema.json"
SNAPSHOT_PATH = ROOT / "knowledge" / "evaluation" / "corpus-snapshot-v2.json"
DEFAULT_DATA = ROOT / "knowledge" / "evaluation" / "golden-set-v2.jsonl"
SECRET_PATTERNS = [
    re.compile(r"\bgh[pousr]_[A-Za-z0-9_]{20,}\b"),
    re.compile(r"\bgithub_pat_[A-Za-z0-9_]{20,}\b"),
    re.compile(r"\bAKIA[0-9A-Z]{16}\b"),
    re.compile(r"-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----"),
    re.compile(r"\bBearer\s+[A-Za-z0-9._~+/=-]{16,}\b", re.IGNORECASE),
    re.compile(
        r"\b(?:password|passwd|secret|api[_-]?key|access[_-]?token)\s*[:=]\s*"
        r"[\"']?[^\"'\s,;]{8,}",
        re.IGNORECASE,
    ),
]


def sha256_file(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def read_records(path):
    records = []
    errors = []
    with path.open(encoding="utf-8") as stream:
        for line_number, line in enumerate(stream, start=1):
            if not line.strip():
                continue
            try:
                records.append((line_number, json.loads(line)))
            except json.JSONDecodeError as error:
                errors.append(f"line {line_number}: invalid JSON: {error}")
    return records, errors


def read_snapshot(errors):
    try:
        with SNAPSHOT_PATH.open(encoding="utf-8") as stream:
            snapshot = json.load(stream)
    except (OSError, json.JSONDecodeError) as error:
        errors.append(f"cannot read corpus snapshot manifest: {error}")
        return None, {}

    if not isinstance(snapshot, dict):
        errors.append("corpus snapshot manifest must be an object")
        return None, {}
    snapshot_id = snapshot.get("snapshot_id")
    documents = snapshot.get("documents", [])
    hashes = {}
    digest = hashlib.sha256()
    if not isinstance(documents, list):
        errors.append("corpus snapshot documents must be an array")
        return snapshot_id, hashes
    for entry in documents:
        if not isinstance(entry, dict):
            errors.append("corpus snapshot contains a non-object document entry")
            continue
        relative_path = entry.get("path")
        expected_hash = entry.get("sha256")
        if not isinstance(relative_path, str) or not isinstance(expected_hash, str):
            errors.append("corpus snapshot entry lacks a path or SHA-256")
            continue
        document_path = (ROOT / relative_path).resolve()
        if ROOT.resolve() not in document_path.parents:
            errors.append(f"corpus snapshot path escapes repository root: {relative_path}")
        elif not document_path.is_file():
            errors.append(f"corpus snapshot document is missing: {relative_path}")
        else:
            content = document_path.read_bytes()
            if hashlib.sha256(content).hexdigest() != expected_hash:
                errors.append(f"corpus snapshot document SHA-256 mismatch: {relative_path}")
            digest.update(relative_path.encode("utf-8"))
            digest.update(b"\0")
            digest.update(content)
            digest.update(b"\0")
        if relative_path in hashes:
            errors.append(f"duplicate corpus snapshot path: {relative_path}")
        hashes[relative_path] = expected_hash
    if snapshot.get("document_count") != len(documents):
        errors.append("corpus snapshot document_count does not match its manifest")
    if snapshot_id != f"sha256:{digest.hexdigest()}":
        errors.append("corpus snapshot aggregate SHA-256 does not match its documents")
    return snapshot_id, hashes


def main():
    parser = argparse.ArgumentParser(description="Validate DevPilot Golden Set v2 JSONL.")
    parser.add_argument("jsonl", nargs="?", type=Path, default=DEFAULT_DATA)
    parser.add_argument(
        "--require-final",
        action="store_true",
        help="Require adjudicated, split-assigned, redacted records suitable for evaluation.",
    )
    args = parser.parse_args()
    path = args.jsonl if args.jsonl.is_absolute() else ROOT / args.jsonl

    with SCHEMA_PATH.open(encoding="utf-8") as stream:
        schema = json.load(stream)
    records, errors = read_records(path)
    snapshot_id, document_hashes = read_snapshot(errors)
    validator = Draft202012Validator(schema)
    ids = defaultdict(list)
    repositories_by_split = defaultdict(set)
    hashes = defaultdict(list)
    final_failures = []

    for line_number, record in records:
        if not isinstance(record, dict):
            errors.append(f"line {line_number}: each JSONL value must be an object")
            continue
        for error in validator.iter_errors(record):
            location = ".".join(str(part) for part in error.absolute_path) or "<root>"
            errors.append(f"line {line_number}: {location}: {error.message}")

        case_id = record.get("case_id")
        if case_id:
            ids[case_id].append(line_number)
        source = record.get("source")
        if not isinstance(source, dict):
            source = {}
        log_hash = source.get("log_sha256")
        if log_hash:
            hashes[log_hash].append(line_number)

        split = record.get("split")
        repository = source.get("repository")
        if split in {"development", "validation", "test"} and repository:
            repositories_by_split[repository.casefold()].add(split)

        log_path_value = source.get("log_path")
        if log_path_value:
            log_path = (ROOT / log_path_value).resolve()
            if ROOT.resolve() not in log_path.parents:
                errors.append(f"line {line_number}: log_path escapes repository root")
            elif log_path.is_file() and log_hash:
                if sha256_file(log_path) != log_hash:
                    errors.append(f"line {line_number}: source log SHA-256 mismatch")
            elif record.get("record_status") != "candidate":
                errors.append(f"line {line_number}: source log is missing: {log_path_value}")

        logs = record.get("logs")
        if not isinstance(logs, dict):
            logs = {}
        excerpt = logs.get("excerpt")
        if excerpt:
            for pattern in SECRET_PATTERNS:
                if pattern.search(excerpt):
                    errors.append(
                        f"line {line_number}: possible secret detected in logs.excerpt"
                    )
                    break

        corpus_snapshot = record.get("corpus_snapshot")
        if isinstance(corpus_snapshot, dict):
            if corpus_snapshot.get("id") != snapshot_id:
                errors.append(f"line {line_number}: corpus snapshot ID mismatch")
            if corpus_snapshot.get("document_count") != len(document_hashes):
                errors.append(f"line {line_number}: corpus snapshot document count mismatch")
        passages = record.get("relevant_passages")
        if not isinstance(passages, list):
            passages = []
        for passage in passages:
            if not isinstance(passage, dict):
                continue
            document_relative_path = passage.get("document_path")
            if document_relative_path not in document_hashes:
                errors.append(
                    f"line {line_number}: passage references a document outside the corpus snapshot"
                )
                continue
            if passage.get("document_sha256") != document_hashes[document_relative_path]:
                errors.append(f"line {line_number}: passage document SHA-256 mismatch")
                continue
            start_offset = passage.get("start_offset")
            end_offset = passage.get("end_offset")
            if start_offset is None or end_offset is None:
                if args.require_final:
                    final_failures.append(
                        f"line {line_number}: passage offsets are required for final records"
                    )
                continue
            document_path = (ROOT / document_relative_path).resolve()
            if ROOT.resolve() not in document_path.parents or not document_path.is_file():
                errors.append(f"line {line_number}: passage document path is invalid")
                continue
            content = document_path.read_bytes()
            if start_offset >= end_offset or end_offset > len(content):
                errors.append(f"line {line_number}: passage offsets are out of range")
            elif hashlib.sha256(content[start_offset:end_offset]).hexdigest() != passage.get(
                "passage_sha256"
            ):
                errors.append(f"line {line_number}: passage SHA-256 does not match offsets")

        if args.require_final:
            if record.get("record_status") != "adjudicated":
                final_failures.append(f"line {line_number}: record is not adjudicated")
            if split not in {"development", "validation", "test"}:
                final_failures.append(f"line {line_number}: split is not assigned")
            query = record.get("query")
            if not isinstance(query, dict):
                query = {}
            query_text = query.get("text")
            if not isinstance(query_text, str) or not query_text.strip():
                final_failures.append(f"line {line_number}: query is missing")
            if query.get("authoring_status") != "human_reviewed":
                final_failures.append(f"line {line_number}: query is not human-reviewed")
            if logs.get("redaction_status") != "redacted_and_reviewed":
                final_failures.append(f"line {line_number}: log redaction is not reviewed")
            if source.get("dataset_license_status") != "verified":
                final_failures.append(f"line {line_number}: source license is unverified")
            expected = record.get("expected")
            if not isinstance(expected, dict):
                expected = {}
            if expected.get("answerability") == "unassessed":
                final_failures.append(f"line {line_number}: answerability is unassessed")
            annotation = record.get("annotation")
            if not isinstance(annotation, dict):
                annotation = {}
            if annotation.get("status") != "adjudicated":
                final_failures.append(f"line {line_number}: annotations are not adjudicated")
            annotators = annotation.get("annotators", [])
            if not isinstance(annotators, list):
                annotators = []
            completed = {
                item.get("anonymous_id")
                for item in annotators
                if item.get("completed") and item.get("anonymous_id")
            }
            if len(completed) < 2:
                final_failures.append(f"line {line_number}: fewer than two independent annotators")
            if expected.get("answerability") == "answerable" and not passages:
                final_failures.append(f"line {line_number}: answerable case has no passage labels")
            if expected.get("answerability") == "answerable" and not any(
                item.get("relevance", 0) > 0
                for item in passages
                if isinstance(item, dict)
            ):
                final_failures.append(f"line {line_number}: answerable case has no relevant qrel")

    for case_id, lines in ids.items():
        if len(lines) > 1:
            errors.append(f"duplicate case_id {case_id!r} on lines {lines}")
    for log_hash, lines in hashes.items():
        if len(lines) > 1:
            errors.append(f"duplicate log SHA-256 {log_hash} on lines {lines}")
    for repository, splits in repositories_by_split.items():
        if len(splits) > 1:
            errors.append(f"repository {repository!r} leaks across splits: {sorted(splits)}")

    errors.extend(final_failures)
    if errors:
        print("\n".join(errors), file=sys.stderr)
        print(f"FAILED: {len(errors)} issue(s) across {len(records)} records.", file=sys.stderr)
        return 1
    print(f"PASS: {len(records)} JSONL records satisfy the v2 schema and consistency checks.")
    if not args.require_final:
        candidates = sum(record.get("record_status") == "candidate" for _, record in records)
        print(f"Candidate records: {candidates}; use --require-final before evaluation.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
