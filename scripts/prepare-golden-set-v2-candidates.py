import csv
import hashlib
import json
from collections import defaultdict, deque
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
DATA_ROOT = ROOT / "datasets" / "extracted" / "build-data"
OUTPUT = ROOT / "knowledge" / "evaluation" / "golden-set-v2.jsonl"
CORPUS_MANIFEST = ROOT / "knowledge" / "evaluation" / "corpus-snapshot-v2.json"
DATASET_REFERENCE = "https://doi.org/10.3390/data5030086"
QUOTAS = {
    (2016, "Maven"): 8,
    (2016, "Gradle"): 7,
    (2020, "Maven"): 8,
    (2020, "Gradle"): 7,
}


def sha256_file(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def corpus_snapshot():
    digest = hashlib.sha256()
    documents = sorted((ROOT / "knowledge" / "corpus").glob("*.md"))
    manifest_documents = []
    for path in documents:
        content = path.read_bytes()
        digest.update(path.relative_to(ROOT).as_posix().encode("utf-8"))
        digest.update(b"\0")
        digest.update(content)
        digest.update(b"\0")
        metadata = {}
        for line in content.decode("utf-8-sig").splitlines():
            if line.strip() == "---":
                if metadata:
                    break
                continue
            if ":" not in line:
                continue
            key, value = line.split(":", 1)
            if key.strip() in {"title", "version", "source_url"}:
                metadata[key.strip()] = value.strip().strip("\"'")
        manifest_documents.append(
            {
                "path": path.relative_to(ROOT).as_posix(),
                "sha256": hashlib.sha256(content).hexdigest(),
                "title": metadata.get("title"),
                "version": metadata.get("version"),
                "source_url": metadata.get("source_url"),
            }
        )
    snapshot_id = f"sha256:{digest.hexdigest()}"
    return snapshot_id, manifest_documents


def collect_candidates(year, tool):
    csv_path = DATA_ROOT / str(year) / "builds.csv"
    log_dir = DATA_ROOT / str(year) / "logs"
    groups = defaultdict(list)

    with csv_path.open(encoding="utf-8-sig", newline="") as stream:
        for row in csv.DictReader(stream):
            if row.get("status", "").strip().upper() != "F":
                continue
            if row.get("tool", "").strip().casefold() != tool.casefold():
                continue

            repository = row.get("name", "").strip()
            log_path = log_dir / (repository.replace("/", "_") + ".fail")
            if not repository or not log_path.is_file():
                continue

            groups[row.get("error_category", "").strip() or "unclassified"].append(
                {
                    "repository": repository,
                    "log_path": log_path,
                    "error_category": row.get("error_category", "").strip(),
                }
            )

    for candidates in groups.values():
        candidates.sort(key=lambda item: (item["repository"], item["log_path"].name))

    ordered_categories = sorted(groups)
    queues = {category: deque(groups[category]) for category in ordered_categories}
    selected = []
    seen_repositories = set()
    seen_hashes = set()

    while len(selected) < QUOTAS[(year, tool)]:
        made_progress = False
        for category in ordered_categories:
            while queues[category]:
                candidate = queues[category].popleft()
                digest = sha256_file(candidate["log_path"])
                if candidate["repository"].casefold() in seen_repositories or digest in seen_hashes:
                    continue
                candidate["log_sha256"] = digest
                candidate["category"] = category
                selected.append(candidate)
                seen_repositories.add(candidate["repository"].casefold())
                seen_hashes.add(digest)
                made_progress = True
                break
            if len(selected) == QUOTAS[(year, tool)]:
                break
        if not made_progress:
            break

    if len(selected) != QUOTAS[(year, tool)]:
        raise RuntimeError(
            f"Expected {QUOTAS[(year, tool)]} unique {tool} cases for {year}, "
            f"found {len(selected)}."
        )
    return selected


def make_record(candidate, year, tool, snapshot_id, document_count):
    digest = candidate["log_sha256"]
    return {
        "schema_version": "2.0",
        "record_status": "candidate",
        "case_id": f"jbr-{year}-{digest[:12]}",
        "split": "unassigned",
        "source": {
            "dataset": "Java Build Results",
            "dataset_reference": DATASET_REFERENCE,
            "dataset_license_status": "unverified",
            "source_year": year,
            "repository": candidate["repository"],
            "workflow_or_build_id": None,
            "log_path": candidate["log_path"].relative_to(ROOT).as_posix(),
            "log_sha256": digest,
        },
        "query": {
            "text": None,
            "authoring_status": "pending",
        },
        "technical_context": {
            "families": ["maven_gradle"],
            "tools": [
                {"name": tool, "version": None},
                {"name": "Java", "version": None},
            ],
            "environment_notes": (
                f"Dataset year {year}; the specific build and runtime versions "
                "are not present in the candidate record."
            ),
        },
        "logs": {
            "excerpt": None,
            "redaction_status": "not_reviewed",
        },
        "expected": {
            "answerability": "unassessed",
            "observed_error": candidate["category"],
            "immediate_cause": None,
            "root_cause": None,
            "alternative_causes": [],
            "sufficient_evidence": [],
            "rationale": None,
        },
        "relevant_passages": [],
        "annotation": {
            "status": "pending",
            "annotators": [],
            "adjudication_status": "not_started",
            "candidate_pool_methods": [],
        },
        "corpus_snapshot": {
            "id": snapshot_id,
            "document_count": document_count,
        },
    }


def main():
    snapshot_id, manifest_documents = corpus_snapshot()
    document_count = len(manifest_documents)
    with CORPUS_MANIFEST.open("w", encoding="utf-8", newline="\n") as stream:
        json.dump(
            {
                "snapshot_id": snapshot_id,
                "document_count": document_count,
                "documents": manifest_documents,
            },
            stream,
            ensure_ascii=False,
            indent=2,
            sort_keys=True,
        )
        stream.write("\n")
    records = []
    for year, tool in sorted(QUOTAS):
        for candidate in collect_candidates(year, tool):
            records.append(make_record(candidate, year, tool, snapshot_id, document_count))

    records.sort(
        key=lambda record: (
            record["source"]["source_year"],
            record["technical_context"]["tools"][0]["name"],
            record["case_id"],
        )
    )
    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    with OUTPUT.open("w", encoding="utf-8", newline="\n") as stream:
        for record in records:
            stream.write(json.dumps(record, ensure_ascii=False, sort_keys=True) + "\n")
    print(f"Wrote {len(records)} candidate records to {OUTPUT.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
