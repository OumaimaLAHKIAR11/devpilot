import csv
import hashlib
import json
import re
import tarfile
from collections import Counter, defaultdict
from datetime import datetime, timezone
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
EVALUATION = ROOT / "knowledge" / "evaluation"
DATA_ROOT = ROOT / "datasets" / "extracted" / "build-data"
ARCHIVE = ROOT / "java-build-results.tar.gz"
INPUT = EVALUATION / "golden-set-v2.jsonl"

OUTPUTS = {
    "qualification": EVALUATION / "qualification-v2.jsonl",
    "qualified": EVALUATION / "incidents-qualified-v2.csv",
    "review": EVALUATION / "candidates-needing-review-v2.jsonl",
    "rejected": EVALUATION / "candidates-rejected-v2.csv",
    "excerpts": EVALUATION / "cleaned-excerpts-v2.jsonl",
    "provenance": EVALUATION / "provenance-registry-v2.jsonl",
    "causes": EVALUATION / "root-cause-register-v2.jsonl",
    "risk_summary": EVALUATION / "log-screening-summary-v2.jsonl",
}
PRIOR_MANUAL_REVIEW = ROOT / "datasets" / "golden-set-manual-review-reviewed-v2.csv"

DOCUMENT_MANIFEST = EVALUATION / "corpus-snapshot-v2.json"
ANNOTATION_CSVS = {
    "annotator-a": EVALUATION / "document-annotation-annotator-a-v2.csv",
    "annotator-b": EVALUATION / "document-annotation-annotator-b-v2.csv",
    "adjudication": EVALUATION / "document-annotation-adjudication-v2.csv",
}

STATUS_PENDING = "NEEDS_REVIEW"
EXCERPT_CHAR_LIMIT = 1800
MATCHING_TERMS = re.compile(
    r"\b(error|exception|failed|failure|fatal|could not|cannot|unable|"
    r"not found|compilation|BUILD\s+FAILURE|BUILD\s+FAILED|"
    r"FAILURE:\s*Build failed)\b",
    re.IGNORECASE,
)

PATTERNS = {
    "github_token": re.compile(r"\b(?:gh[pousr]_[A-Za-z0-9_]{20,}|github_pat_[A-Za-z0-9_]{20,})\b"),
    "common_service_token": re.compile(
        r"\b(?:xox[baprs]-[A-Za-z0-9-]{10,}|npm_[A-Za-z0-9]{20,}|"
        r"pypi-[A-Za-z0-9_-]{20,}|ya29\.[A-Za-z0-9._-]{20,})\b"
    ),
    "aws_key": re.compile(r"\bAKIA[0-9A-Z]{16}\b"),
    "private_key": re.compile(
        r"-----BEGIN (?:RSA |EC |OPENSSH |DSA )?PRIVATE KEY-----.*?"
        r"-----END (?:RSA |EC |OPENSSH |DSA )?PRIVATE KEY-----",
        re.IGNORECASE | re.DOTALL,
    ),
    "bearer": re.compile(r"\bBearer\s+[A-Za-z0-9._~+/=-]{12,}", re.IGNORECASE),
    "credential_assignment": re.compile(
        r"(?i)\b(password|passwd|secret|api[_-]?key|access[_-]?token|"
        r"client[_-]?secret)\b(\s*[:=]\s*)([\"']?)[^\s\"',;]{6,}"
    ),
    "email": re.compile(r"\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}\b", re.IGNORECASE),
    "url": re.compile(r"\bhttps?://[^\s<>\"']+", re.IGNORECASE),
    "home_path": re.compile(
        r"(?i)(?:[A-Z]:\\Users\\[^\\\s]+|/home/[^/\s]+|/Users/[^/\s]+)"
        r"(?:[/\\][^\s:;,]*)?"
    ),
    "system_path": re.compile(
        r"(?i)(?:[A-Z]:\\[^\s\"']+|/(?:root|tmp|var/lib/jenkins|"
        r"opt/atlassian/pipelines/agent/build)/[^\s:;,]*)"
    ),
    "account_handle": re.compile(r"(?<![\w.+-])@[A-Za-z0-9][A-Za-z0-9_-]{1,38}\b"),
    "ip_address": re.compile(r"\b(?:\d{1,3}\.){3}\d{1,3}\b"),
}


def sha256_file(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def load_jsonl(path):
    with path.open(encoding="utf-8") as stream:
        return [json.loads(line) for line in stream if line.strip()]


def load_build_rows(year):
    path = DATA_ROOT / str(year) / "builds.csv"
    with path.open(encoding="utf-8-sig", newline="") as stream:
        return list(csv.DictReader(stream))


def verify_archive_members(cases):
    expected_names = {
        f"build-data/{case['source']['source_year']}/logs/"
        f"{Path(case['source']['log_path']).name}": case["source"]["log_sha256"]
        for case in cases
    }
    if not ARCHIVE.is_file():
        return {
            name: {
                "archive_present": False,
                "member_present": False,
                "member_sha256_match": False,
                "member_name": None,
            }
            for name in expected_names
        }

    results = {}
    with tarfile.open(ARCHIVE, "r:gz") as archive:
        for member in archive:
            expected_hash = expected_names.get(member.name)
            if expected_hash is None:
                continue
            stream = archive.extractfile(member)
            member_hash = hashlib.sha256()
            if stream is not None:
                for block in iter(lambda: stream.read(1024 * 1024), b""):
                    member_hash.update(block)
            actual_hash = member_hash.hexdigest()
            results[member.name] = {
                "archive_present": True,
                "member_present": stream is not None,
                "member_sha256_match": actual_hash == expected_hash,
                "member_name": member.name,
            }
    for name in expected_names:
        results.setdefault(
            name,
            {
                "archive_present": True,
                "member_present": False,
                "member_sha256_match": False,
                "member_name": None,
            },
        )
    return results


def scan_log(raw_bytes):
    text = raw_bytes.decode("utf-8", errors="replace")
    counts = {
        name: len(pattern.findall(text))
        for name, pattern in PATTERNS.items()
    }
    return text, counts


def scrub_excerpt(text):
    lines = text.splitlines()
    selected_indices = [
        index for index, line in enumerate(lines)
        if MATCHING_TERMS.search(line)
    ]
    if not selected_indices:
        selected_indices = [0] if lines else []

    keep = set()
    for index in selected_indices[:12]:
        keep.update(range(max(0, index - 1), min(len(lines), index + 2)))
    excerpt = "\n".join(lines[index] for index in sorted(keep))
    redaction_counts = Counter()

    for name in (
        "private_key",
        "github_token",
        "common_service_token",
        "aws_key",
        "bearer",
    ):
        excerpt, count = PATTERNS[name].subn(f"<REDACTED_{name.upper()}>", excerpt)
        redaction_counts[name] += count

    def redact_credential(match):
        redaction_counts["credential_assignment"] += 1
        return f"{match.group(1)}{match.group(2)}<REDACTED>"

    excerpt = PATTERNS["credential_assignment"].sub(redact_credential, excerpt)
    for name in (
        "email",
        "url",
        "home_path",
        "system_path",
        "account_handle",
        "ip_address",
    ):
        excerpt, count = PATTERNS[name].subn(f"<REDACTED_{name.upper()}>", excerpt)
        redaction_counts[name] += count

    excerpt = excerpt.strip()
    if len(excerpt) > EXCERPT_CHAR_LIMIT:
        excerpt = excerpt[:EXCERPT_CHAR_LIMIT].rstrip() + "\n[excerpt truncated]"
    return excerpt or None, dict(redaction_counts)


def repository_family(value):
    parts = value.split("/", 1)
    return parts[0].casefold() if len(parts) == 2 else value.casefold()


def main():
    cases = load_jsonl(INPUT)
    archive_members = verify_archive_members(cases)
    snapshot = json.loads(DOCUMENT_MANIFEST.read_text(encoding="utf-8"))
    documents = snapshot["documents"]
    rows_by_year = {year: load_build_rows(year) for year in (2016, 2020)}
    with PRIOR_MANUAL_REVIEW.open(encoding="utf-8-sig", newline="") as stream:
        prior_review_rows = list(csv.DictReader(stream))
    prior_reviews = {
        row.get("name", "").strip().casefold(): row
        for row in prior_review_rows
    }
    now = datetime.now(timezone.utc).isoformat()
    archive_hash = sha256_file(ARCHIVE) if ARCHIVE.is_file() else None
    qualification_rows = []
    review_rows = []
    provenance_rows = []
    excerpt_rows = []
    cause_rows = []
    screening_rows = []
    owner_groups = defaultdict(list)

    for case in cases:
        source = case["source"]
        year = source["source_year"]
        repository = source["repository"]
        expected_log = (ROOT / source["log_path"]).resolve()
        errors = []
        metadata_matches = []
        matching_rows = [
            row for row in rows_by_year[year]
            if row.get("name", "").strip().casefold() == repository.casefold()
        ]
        if len(matching_rows) != 1:
            errors.append(f"metadata_row_count_{len(matching_rows)}")
        else:
            row = matching_rows[0]
            metadata_matches = [
                row.get("status", "").strip().upper() == "F",
                row.get("tool", "").strip().casefold()
                == case["technical_context"]["tools"][0]["name"].casefold(),
            ]
            expected_category = case["expected"]["observed_error"]
            metadata_matches.append(
                row.get("error_category", "").strip() == expected_category
            )
            if not all(metadata_matches):
                errors.append("build_metadata_mismatch")
        prior_review = prior_reviews.get(repository.casefold())

        log_exists = expected_log.is_file() and ROOT.resolve() in expected_log.parents
        actual_hash = sha256_file(expected_log) if log_exists else None
        hash_matches = actual_hash == source["log_sha256"]
        if not log_exists:
            errors.append("local_log_missing_or_outside_workspace")
        elif not hash_matches:
            errors.append("candidate_log_sha256_mismatch")

        archive_member_name = f"build-data/{year}/logs/{expected_log.name}"
        archive = archive_members.get(
            archive_member_name,
            {
                "archive_present": ARCHIVE.is_file(),
                "member_present": False,
                "member_sha256_match": False,
                "member_name": None,
            },
        )
        if not archive["member_present"]:
            errors.append("archive_member_mapping_not_verified")
        elif not archive["member_sha256_match"]:
            errors.append("archive_member_sha256_mismatch")

        if log_exists:
            raw_bytes = expected_log.read_bytes()
            text, risk_counts = scan_log(raw_bytes)
            excerpt, redactions = scrub_excerpt(text)
            log_lines = len(text.splitlines())
            diagnostic_signal_count = len(MATCHING_TERMS.findall(text))
            log_size = len(raw_bytes)
            decode_replacement_count = text.count("\ufffd")
        else:
            risk_counts = {}
            redactions = {}
            excerpt = None
            log_lines = 0
            diagnostic_signal_count = 0
            log_size = 0
            decode_replacement_count = 0

        owner_groups[repository_family(repository)].append(case["case_id"])
        case_qualification = {
            "case_id": case["case_id"],
            "qualification_status": STATUS_PENDING,
            "review_reason_codes": sorted(set(errors + [
                "dataset_license_unverified",
                "upstream_archive_provenance_unverified",
                "workflow_or_build_id_absent",
                "human_log_review_required",
                "root_cause_not_verified",
                "human_qrels_absent",
            ])),
            "local_log_exists": log_exists,
            "local_log_sha256_match": hash_matches,
            "archive_member_exists": archive["member_present"],
            "archive_member_sha256_match": archive["member_sha256_match"],
            "build_metadata_match": all(metadata_matches) if metadata_matches else False,
            "tool_version_verified": False,
            "diagnostic_signal_count_machine_screen": diagnostic_signal_count,
            "incident_study_suitability": "human_review_required",
            "prior_manual_review_record": {
                "file": str(PRIOR_MANUAL_REVIEW.relative_to(ROOT)).replace("\\", "/"),
                "record_present": prior_review is not None,
                "recorded_evidence_status": (
                    prior_review.get("evidence_status_manual")
                    if prior_review else None
                ),
                "recorded_distinct_case": (
                    prior_review.get("distinct_case") if prior_review else None
                ),
                "recorded_answerability": (
                    prior_review.get("answerable") if prior_review else None
                ),
                "recorded_root_cause_confidence": (
                    prior_review.get("root_cause_confidence")
                    if prior_review else None
                ),
                "recorded_corpus_document": (
                    prior_review.get("corpus_document") if prior_review else None
                ),
                "reviewer_identity_and_adjudication": "not_recorded",
                "independently_reverified": False,
            },
            "secret_and_pii_scan": {
                "status": "automated_screen_only",
                "counts_by_pattern": risk_counts,
                "redaction_counts": redactions,
                "unicode_replacement_count": decode_replacement_count,
                "human_approval": False,
            },
            "correlation": {
                "exact_log_hash_duplicate_in_v2": False,
                "repository_duplicate_in_v2": False,
                "same_owner_candidates": [],
                "fork_or_event_correlation": "not_assessed",
            },
            "assessed_at_utc": now,
        }
        qualification_rows.append(case_qualification)
        review_rows.append(case_qualification)

        archive_info = {
            "archive_path": str(ARCHIVE.relative_to(ROOT)).replace("\\", "/"),
            "archive_sha256": archive_hash,
            "archive_member": archive["member_name"],
            "archive_member_mapping_verified": archive["member_present"],
            "archive_member_sha256_match": archive["member_sha256_match"],
        }
        provenance_rows.append(
            {
                "case_id": case["case_id"],
                "dataset": source["dataset"],
                "dataset_reference": source["dataset_reference"],
                "authoritative_source_url": None,
                "archive_provenance_status": "unverified",
                "data_license_status": source["dataset_license_status"],
                "local_archive": archive_info,
                "prior_manual_review": {
                    "file": str(PRIOR_MANUAL_REVIEW.relative_to(ROOT)).replace("\\", "/"),
                    "record_present": prior_review is not None,
                    "evidence_status_manual": (
                        prior_review.get("evidence_status_manual") if prior_review else None
                    ),
                    "distinct_case": (
                        prior_review.get("distinct_case") if prior_review else None
                    ),
                    "answerable": prior_review.get("answerable") if prior_review else None,
                    "reviewer_identity_and_adjudication": "not_recorded",
                },
                "year": year,
                "repository": repository,
                "build_or_workflow_id": source["workflow_or_build_id"],
                "metadata_row_count": len(matching_rows),
                "metadata_fields_match": {
                    "failed_status": metadata_matches[0] if len(metadata_matches) > 0 else False,
                    "tool": metadata_matches[1] if len(metadata_matches) > 1 else False,
                    "error_category": metadata_matches[2] if len(metadata_matches) > 2 else False,
                },
                "local_log_path": source["log_path"],
                "local_log_sha256_expected": source["log_sha256"],
                "local_log_sha256_observed": actual_hash,
                "local_log_sha256_match": hash_matches,
            }
        )
        excerpt_rows.append(
            {
                "case_id": case["case_id"],
                "excerpt": excerpt,
                "excerpt_status": "automatically_scrubbed_not_human_reviewed",
                "source_log_sha256": source["log_sha256"],
                "source_log_bytes": log_size,
                "source_log_lines": log_lines,
                "redaction_counts": redactions,
                "sensitive_scan_counts": risk_counts,
                "redistribution_status": "hold_license_unverified",
            }
        )
        cause_rows.append(
            {
                "case_id": case["case_id"],
                "symptom": None,
                "dataset_error_category": case["expected"]["observed_error"],
                "technical_error": None,
                "immediate_cause": None,
                "root_cause": None,
                "alternative_causes": [],
                "solution": None,
                "resolution_evidence": None,
                "certainty": "UNKNOWN",
                "certainty_evidence": "No human verification or resolution evidence recorded.",
                "status": "pending_human_review",
            }
        )
        screening_rows.append(
            {
                "case_id": case["case_id"],
                "log_bytes": log_size,
                "line_count": log_lines,
                "diagnostic_keyword_hits": diagnostic_signal_count,
                "scan_counts": risk_counts,
                "redaction_counts": redactions,
                "excerpt_created": excerpt is not None,
                "screening_interpretation": "not_a_security_or_privacy_clearance",
            }
        )

    exact_hashes = Counter(case["source"]["log_sha256"] for case in cases)
    repositories = Counter(case["source"]["repository"].casefold() for case in cases)
    for record in qualification_rows:
        record["correlation"]["exact_log_hash_duplicate_in_v2"] = (
            exact_hashes[next(
                case["source"]["log_sha256"]
                for case in cases if case["case_id"] == record["case_id"]
            )] > 1
        )
        repo = next(
            case["source"]["repository"].casefold()
            for case in cases if case["case_id"] == record["case_id"]
        )
        record["correlation"]["repository_duplicate_in_v2"] = repositories[repo] > 1
        owner = repository_family(next(
            case["source"]["repository"]
            for case in cases if case["case_id"] == record["case_id"]
        ))
        record["correlation"]["same_owner_candidates"] = [
            case_id for case_id in owner_groups[owner]
            if case_id != record["case_id"]
        ]

    def write_jsonl(path, items):
        with path.open("w", encoding="utf-8", newline="\n") as stream:
            for item in items:
                stream.write(json.dumps(item, ensure_ascii=False, sort_keys=True) + "\n")

    for key, items in (
        ("qualification", qualification_rows),
        ("review", review_rows),
        ("excerpts", excerpt_rows),
        ("provenance", provenance_rows),
        ("causes", cause_rows),
        ("risk_summary", screening_rows),
    ):
        write_jsonl(OUTPUTS[key], items)

    qualified_columns = ["case_id", "qualification_status", "reason"]
    with OUTPUTS["qualified"].open("w", encoding="utf-8", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=qualified_columns)
        writer.writeheader()
    rejected_columns = ["case_id", "rejection_reason", "reviewed_by", "reviewed_at_utc"]
    with OUTPUTS["rejected"].open("w", encoding="utf-8", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=rejected_columns)
        writer.writeheader()

    worksheet_fields = [
        "case_id",
        "query",
        "document_path",
        "document_title",
        "document_version",
        "document_sha256",
        "passage_start_utf8_byte",
        "passage_end_utf8_byte",
        "passage_sha256",
        "relevance_grade_0_1_2",
        "relation_SUPPORTS_CONTRADICTS_CONTEXT",
        "certainty_CONFIRMED_PROBABLE_AMBIGUOUS_UNKNOWN",
        "justification",
        "disagreement_notes",
        "annotator_id",
        "completed_at_utc",
        "annotator_a_grade",
        "annotator_a_relation",
        "annotator_a_justification",
        "annotator_b_grade",
        "annotator_b_relation",
        "annotator_b_justification",
        "adjudicated_grade",
        "adjudicated_relation",
        "adjudication_reason",
        "adjudicator_id",
        "adjudicated_at_utc",
    ]
    for annotator, output_path in ANNOTATION_CSVS.items():
        with output_path.open("w", encoding="utf-8-sig", newline="") as stream:
            writer = csv.DictWriter(stream, fieldnames=worksheet_fields)
            writer.writeheader()
            for case in cases:
                for document in documents:
                    writer.writerow({
                        "case_id": case["case_id"],
                        "query": "",
                        "document_path": document["path"],
                        "document_title": document.get("title"),
                        "document_version": document.get("version"),
                        "document_sha256": document["sha256"],
                        "passage_start_utf8_byte": "",
                        "passage_end_utf8_byte": "",
                        "passage_sha256": "",
                        "relevance_grade_0_1_2": "",
                        "relation_SUPPORTS_CONTRADICTS_CONTEXT": "",
                        "certainty_CONFIRMED_PROBABLE_AMBIGUOUS_UNKNOWN": "",
                        "justification": "",
                        "disagreement_notes": "",
                        "annotator_id": "",
                        "completed_at_utc": "",
                        "annotator_a_grade": "",
                        "annotator_a_relation": "",
                        "annotator_a_justification": "",
                        "annotator_b_grade": "",
                        "annotator_b_relation": "",
                        "annotator_b_justification": "",
                        "adjudicated_grade": "",
                        "adjudicated_relation": "",
                        "adjudication_reason": "",
                        "adjudicator_id": "",
                        "adjudicated_at_utc": "",
                    })

    totals = {
        "candidate_count": len(cases),
        "qualification_status_counts": dict(Counter(row["qualification_status"] for row in qualification_rows)),
        "local_log_hash_matches": sum(row["local_log_sha256_match"] for row in provenance_rows),
        "archive_member_matches": sum(
            row["local_archive"]["archive_member_mapping_verified"]
            for row in provenance_rows
        ),
        "archive_member_sha256_matches": sum(
            row["local_archive"]["archive_member_sha256_match"]
            for row in provenance_rows
        ),
        "build_metadata_full_matches": sum(
            all(row["metadata_fields_match"].values()) for row in provenance_rows
        ),
        "exact_log_hash_duplicates": sum(value > 1 for value in exact_hashes.values()),
        "repository_duplicates": sum(value > 1 for value in repositories.values()),
        "same_owner_groups_with_multiple_candidates": {
            owner: ids for owner, ids in owner_groups.items() if len(ids) > 1
        },
        "data_license_verified": sum(
            row["data_license_status"] == "verified" for row in provenance_rows
        ),
        "human_redaction_approvals": 0,
        "human_root_cause_annotations": 0,
        "human_document_qrels": 0,
        "adjudicated_cases": 0,
        "prior_review_records_present": sum(
            row["prior_manual_review"]["record_present"] for row in provenance_rows
        ),
        "prior_review_records_marked_confirmed": sum(
            row["prior_manual_review"]["evidence_status_manual"] == "confirmed"
            for row in provenance_rows
        ),
        "annotator_workload_rows_per_independent_reviewer": len(cases) * len(documents),
        "generated_at_utc": now,
    }
    OUTPUTS["risk_summary"].with_suffix(".summary.json").write_text(
        json.dumps(totals, ensure_ascii=False, indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )
    print(json.dumps(totals, ensure_ascii=False, sort_keys=True))


if __name__ == "__main__":
    main()
