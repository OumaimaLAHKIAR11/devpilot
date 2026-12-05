# Phase 10.4 — LLM-assisted workflow and review protocol

## Status and scope

The v3 JSONL is a candidate/proposal format, not a validated benchmark. It
preserves the v2 source hashes and qualification states and pins passages to
the corpus snapshot. Current preparation creates 30 records and a deterministic
pool of corpus paragraphs. It makes no provider calls, assigns no qrels, and
does not validate the source license, redact logs with human assurance, or
establish root causes. The current qualification state remains
`NEEDS_REVIEW`.

This protocol applies to v3 exploratory work and does not weaken the
requirements for publishing adjudicated benchmark labels. No candidate may be
promoted to `HUMAN_VALIDATED` without an actual review decision.

## Reproducible workflow

From the repository root, prepare from the existing artifacts and run the
offline checks:

```powershell
python scripts\golden-set-llm-assist.py prepare
python scripts\golden-set-llm-assist.py validate
python scripts\golden-set-llm-assist.py report
python -m unittest discover -s scripts\tests -v
```

The corpus snapshot must still match the source files. Preparation fails on a
stale corpus or inconsistent source references; do not regenerate or replace
the snapshot merely to make validation pass.

### Retrieval candidate pool

The default passage pool is an exhaustive, deterministic scan of frozen
Markdown paragraphs. It is an independent candidate source, not a human search
and not a production retriever result. To include real method results, export
JSONL rows conforming to `retrieval-results-export-v3.schema.json` with
`case_id`, `method`, `document_path`, exact `text`, `rank`, and `score`.
Offsets may be included when a passage occurs more than once. Map and validate
the exact bytes with:

```powershell
python scripts\map-retrieval-results-to-pool.py path\to\retrieval-results.jsonl
python scripts\golden-set-llm-assist.py prepare
```

The mapper rejects unknown documents, stale document hashes, duplicate rows,
and text that is not an exact substring. It does not execute or export backend
retrieval itself. The same cases, filters, frozen corpus, and candidate query
must be used when comparing lexical, vector, hybrid RRF, and reranker methods.

### Optional provider calls

`analyze` and `qrels` require an explicit `--allow-external-provider` option
and `AZURE_OPENAI_API_KEY`. Before calling either command, obtain approval to
send the sanitized excerpts/passages to the configured endpoint and manually
inspect the excerpts for sensitive data. Automated pattern scanning is not a
privacy guarantee. Record the provider, model identifier, generation date,
and available parameters from each run. Never print or store the API key in
the dataset.

Run analysis before qrel generation so queries and analysis proposals are
available. Provider output remains `LLM_PROPOSED`; a successful structural
check does not promote semantic labels. The model cannot confirm a root cause
from the log alone. Invalid passage references, offsets, hashes, schemas, or
known-secret patterns must be corrected or rejected, not manually coerced into
valid references.

## Targeted human review

Use the generated `human-review-queue-v3.csv` to select approximately 10–20%
of cases when time allows. Prioritize low-confidence cases, conflicting
evidence, ambiguous or non-answerable hypotheses, multiple plausible causes,
and uncertain references. The queue is a work aid; its existence is not proof
that a person reviewed a case.

For each reviewed record, the reviewer should:

1. Recheck the incident excerpt and provenance without treating the model's
   explanation as evidence.
2. Verify each cited passage against the pinned source offsets and hashes.
3. Independently judge relevance (0/1/2), relation
   (`SUPPORTS`/`CONTRADICTS`/`CONTEXT`), rationale, and answerability against
   the frozen corpus.
4. Record reviewer ID, UTC date, decision, rationale, and any disagreement in
   the v3 record. Keep the LLM proposal and human decision distinguishable.
5. Escalate disagreements for adjudication; do not invent an adjudicator or
   overwrite the original proposal.

`AUTOMATICALLY_VERIFIED` means only that structural and provenance checks
passed. It is not a semantic qrel, a verified root cause, or a human
validation. No currently blank or unreviewed field should be populated as if
review had occurred.

## Evaluation readiness

Prepare project/repository groups before any split. Keep correlated incidents,
forks, and multiple queries for the same incident in one group. With too few
independent groups, report only exploratory development results and state
that validation/test independence is unavailable. Do not tune against a test
set.

The future comparison uses identical queries, filters, corpus/index snapshot,
top-k, and context budget for lexical, vector, hybrid RRF, and hybrid RRF with
reranking. Use the metric definitions and reporting requirements in
`phase-10-evaluation-protocol.md`. Retrieval metrics require stable passage
references and adjudicated qrels; LLM qrel proposals alone do not satisfy
that requirement. Keep structural citation validity distinct from claim
support, and report abstention separately for answerable, unanswerable, and
ambiguous cases.

## Current limits

- The 30 v2-derived candidates are not cleared for reuse and remain
  `NEEDS_REVIEW`; no source license or human redaction review is inferred.
- No LLM analyses, qrel proposals, human annotations, or adjudications are
  currently available.
- The frozen corpus contains 10 Markdown documents; its scan does not replace
  lexical/vector/hybrid/reranker output or a manual search.
- There are no local incident candidates for Docker, GitHub Actions, separately
  identified Spring Boot, or new automated-test failures. Documentation
  coverage is not incident coverage.
- No statistically independent split or benchmark score is justified yet.

Until these gaps are addressed, the status is **GOLDEN SET NON PRÊT** for
comparative benchmark evaluation. The artifacts support starting the
reproducible workflow and exploratory tooling only.
