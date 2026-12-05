import argparse
import hashlib
import json
import sys
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
EVALUATION = ROOT / "knowledge" / "evaluation"
DEFAULT_SNAPSHOT = EVALUATION / "corpus-snapshot-v2.json"
DEFAULT_OUTPUT = EVALUATION / "retrieval-pool-input-v3.jsonl"
ALLOWED_METHODS = {"lexical", "vector", "hybrid", "reranker"}


def load_json(path):
    with path.open(encoding="utf-8") as stream:
        return json.load(stream)


def load_results(path):
    rows = []
    with path.open(encoding="utf-8") as stream:
        for line_number, line in enumerate(stream, start=1):
            if not line.strip():
                continue
            try:
                rows.append(json.loads(line))
            except json.JSONDecodeError as error:
                raise ValueError(f"{path.name}:{line_number}: invalid JSON") from error
    return rows


def map_results(rows, snapshot, root=ROOT):
    document_bytes = {}
    for document in snapshot["documents"]:
        relative = document["path"]
        path = (root / relative).resolve()
        if root.resolve() not in path.parents or not path.is_file():
            raise ValueError(f"Corpus document missing or outside workspace: {relative}")
        content = path.read_bytes()
        if hashlib.sha256(content).hexdigest() != document["sha256"]:
            raise ValueError(f"Frozen corpus document hash mismatch: {relative}")
        document_bytes[relative] = content

    output = []
    seen = set()
    for index, row in enumerate(rows, start=1):
        case_id = row.get("case_id")
        method = row.get("method")
        document_path = row.get("document_path")
        text = row.get("text")
        rank = row.get("rank")
        score = row.get("score")
        if not isinstance(case_id, str) or not case_id:
            raise ValueError(f"row {index}: case_id is required")
        if method not in ALLOWED_METHODS:
            raise ValueError(f"row {index}: unsupported retrieval method")
        if document_path not in document_bytes:
            raise ValueError(f"row {index}: document is outside the frozen corpus")
        if not isinstance(text, str) or not text:
            raise ValueError(f"row {index}: exact retrieved passage text is required")
        if not isinstance(rank, int) or rank < 1:
            raise ValueError(f"row {index}: rank must be a positive integer")
        if score is not None and not isinstance(score, (int, float)):
            raise ValueError(f"row {index}: score must be numeric or null")

        raw_passage = text.encode("utf-8")
        content = document_bytes[document_path]
        provided_start = row.get("start_offset")
        provided_end = row.get("end_offset")
        if provided_start is not None or provided_end is not None:
            if not isinstance(provided_start, int) or not isinstance(provided_end, int):
                raise ValueError(f"row {index}: both explicit byte offsets are required")
            start, end = provided_start, provided_end
            if start < 0 or end <= start or end > len(content) or content[start:end] != raw_passage:
                raise ValueError(f"row {index}: explicit offsets do not match retrieved text")
        else:
            start = content.find(raw_passage)
            if start < 0:
                raise ValueError(
                    f"row {index}: retrieved text is not an exact byte substring "
                    "of the frozen document"
                )
            if content.find(raw_passage, start + 1) >= 0:
                raise ValueError(
                    f"row {index}: passage occurs more than once; supply explicit source offsets"
                )
            end = start + len(raw_passage)
        passage_hash = hashlib.sha256(raw_passage).hexdigest()
        identity = (case_id, method, document_path, passage_hash)
        if identity in seen:
            raise ValueError(f"row {index}: duplicate passage for method and case")
        seen.add(identity)
        output.append({
            "case_id": case_id,
            "method": method,
            "document_path": document_path,
            "start_offset": start,
            "end_offset": end,
            "text": text,
            "rank": rank,
            "score": score,
        })
    return output


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="Map exact backend retrieval results to frozen-corpus offsets."
    )
    parser.add_argument("input", type=Path, help="JSONL with case_id, method, document_path, text, rank, score")
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    parser.add_argument("--snapshot", type=Path, default=DEFAULT_SNAPSHOT)
    args = parser.parse_args(argv)
    input_path = args.input if args.input.is_absolute() else ROOT / args.input
    output_path = args.output if args.output.is_absolute() else ROOT / args.output
    snapshot_path = args.snapshot if args.snapshot.is_absolute() else ROOT / args.snapshot
    try:
        mapped = map_results(
            load_results(input_path),
            load_json(snapshot_path),
        )
    except (OSError, ValueError, KeyError) as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 2
    output_path.parent.mkdir(parents=True, exist_ok=True)
    with output_path.open("w", encoding="utf-8", newline="\n") as stream:
        for row in mapped:
            stream.write(json.dumps(row, ensure_ascii=False, sort_keys=True) + "\n")
    print(f"Mapped {len(mapped)} retrieval passages to {output_path.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
