# Synthetic test fixtures

These files are fabricated for the unit tests in `scripts/tests/`. They contain
no data from any dataset, CI log, repository or person.

| File | Schema | Content |
|---|---|---|
| `golden-set-v3-synthetic.jsonl` | `knowledge/evaluation/golden-set-v3.schema.json` | 3 cases (`synthetic-case-0001`…`0003`) with invented, clearly labelled log excerpts and no query |
| `golden-set-v2-synthetic.jsonl` | `knowledge/evaluation/golden-set-v2.schema.json` | Matching v2 rows whose only meaningful field is an invented `expected.observed_error` category |

Why they exist: the local research golden sets (`cleaned-excerpts-v2.jsonl`,
`golden-set-v3-llm-assisted.jsonl`, `golden-set-v4-exploratory.jsonl`) contain
third-party CI-log excerpts whose redistribution licence is unverified (see
`knowledge/evaluation/phase-10-provenance.md`). They are kept out of Git, so the
tests must not need them.

What the fixtures deliberately do **not** contain:

- no relevance labels (`relevant_passages` is empty; qrel tests build their
  own records in memory);
- no root-cause hypotheses, generated analysis or answerability judgements;
- no reviewer identity or claim of human review.

Every `*_sha256`/`source_hash` value is the SHA-256 of the invented excerpt, and
`corpus_snapshot` points at the committed `corpus-snapshot-v2.json`. If that
snapshot changes, update `corpus_snapshot.id` here as well; the schema-validation
test checks it.
