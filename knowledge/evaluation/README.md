
# LOGMIND — Golden Set RAG v1

## Purpose

This dataset evaluates the retrieval quality of the LOGMIND
Knowledge Engine.

## Dataset

- Version: v1
- Target size: 20 cases
- Main source: LogChunks
- Initial focus: Java build failures

## Annotation policy

Each case contains:
- A real build failure excerpt.
- A diagnostic query.
- Technology metadata.
- Relevant runbook identifiers.
- An answerability judgment.
- An annotation rationale.

## Answerability

- `true`: at least one current corpus document provides
  useful evidence for the query.
- `false`: the current corpus does not provide sufficient
  knowledge to answer the query reliably.

## Relevance

Relevant documents must be selected from the current
10-document corpus.

## Limitations

The initial set is a pilot and is not statistically
representative of all software build failures.

Annotations derived from LogChunks must be checked
against the original logs.

## v2 candidate qualification

`golden-set-v2.jsonl` is a separate, candidate-only inventory. Do not mix v2
records into v1 or use the v2 candidates for benchmark scores until source
rights, log redaction, root causes, corpus passages, two independent human
annotations and adjudication are complete.

Phase 10.3's current qualification and remaining work are documented in
`phase-10.3-qualification-report.md`. Its CSV annotation workbooks are blank
human-review forms, not labels. Machine-scrubbed excerpts are explicitly not
human-approved or cleared for redistribution.

To reproduce the local checks, run:

```powershell
python scripts\qualify-golden-set-v2.py
python scripts\validate-golden-set-v2.py
```

Qualification reads the local extracted Java Build Results files and archive;
it does not download data. The generator produces review registries and
annotation workbooks, but never changes v1 or claims human approval.

## v3 LLM-assisted candidates

`golden-set-v3-llm-assisted.jsonl` is a separate, non-benchmark candidate
artifact derived from v2. The deterministic preparation and checks are:

```powershell
python scripts\golden-set-llm-assist.py prepare
python scripts\golden-set-llm-assist.py validate
python scripts\golden-set-llm-assist.py report
python -m unittest discover -s scripts\tests -v
```

Preparation reuses the v2 provenance/qualification records and frozen corpus.
The passage pool currently comes from a deterministic corpus scan; it does not
represent results from the production lexical, vector, hybrid, or reranker
retrievers. To add exported results, use
`retrieval-results-export-v3.schema.json` as the export contract, map exact
passage text to frozen-source offsets with
`scripts\map-retrieval-results-to-pool.py`, then rerun `prepare`. Unknown,
ambiguous, or changed source passages are rejected rather than approximated.

The optional `analyze` and `qrels` commands transmit redacted logs and corpus
passages to the configured OpenAI-compatible provider. They require
`--allow-external-provider` and `AZURE_OPENAI_API_KEY`; obtain approval for that
transfer and inspect redactions before invoking either command. Model output
is a proposal, not ground truth. Validation establishes structure and
provenance only; it cannot prove relevance, entailment, answerability, or a
root cause.

Use `human-review-queue-v3.csv` for a targeted review sample, prioritizing
low-confidence, conflicting, ambiguous, and no-evidence cases. Record only
reviews actually performed in the v3 record; never fill reviewer identity,
decision, or timestamp speculatively. For v3 exploratory work, unlike a fully
adjudicated benchmark, unreviewed model proposals must remain explicitly
`LLM_PROPOSED` and must not be reported as human qrels. See
`phase-10.4-llm-assist-protocol.md` and the retrieval metric definitions in
`phase-10-evaluation-protocol.md`.

## v4 exploratory mini-sample (Phase 10.5)

Prepare at most 10 existing cases, balanced across Maven/Gradle and distinct
source error categories where available, without making any provider request:

```powershell
python scripts\prepare-mini-golden-set-v4.py --limit 10
python -m unittest discover -s scripts\tests -v
```

This writes `golden-set-v4-exploratory.jsonl`,
`document-candidate-pools-v4.jsonl`, `human-review-queue-v4.csv`, and
`phase-10.5-mini-golden-set-report.md`. It reuses the v3 schema (schema
version 3.0) and frozen corpus; the v4 filename identifies this exploratory
sample, not a new annotation schema. The passage pool is a deterministic,
document-stratified sample from the independent corpus scan, not ranked
retrieval output. Candidate selection and automatic reference checks do not
qualify the incident or validate its diagnosis.

The configured provider is Azure OpenAI/OpenAI-compatible with model
`gpt-5-mini`. Do not invoke provider commands based only on key availability:
explicit approval to transfer the redacted excerpts, source/technical
metadata, proposed queries, and exact corpus passages is required first.
No such approval is currently recorded, so this phase has produced only the
prepared sample: zero LLM analyses, zero qrels, and zero human validations.
Review provenance, licensing, and every redacted excerpt before any later
transfer; see `phase-10.5-mini-golden-set-report.md`.

## Phase 11 retrieval evaluation harness

The local harness compares lexical, vector, hybrid RRF, and hybrid with the
configured reranker against the same frozen corpus, filters, queries, and
result limit. Its architecture and interpretation limits are described in
`phase-11-evaluation-architecture.md`. The Java integration runner calls the
existing retrieval components against an ephemeral PostgreSQL/pgvector
Testcontainers database; it does not change production retrieval behavior.

Prerequisites are Python with the evaluation requirements installed, the
repository Maven wrapper, and Docker available to Testcontainers:

```powershell
python -m pip install -r knowledge\evaluation\requirements.txt
python scripts\retrieval-evaluation.py --input knowledge\evaluation\golden-set-v4-exploratory.jsonl --strategy all --limit 5 --repeats 2 --output-dir knowledge\evaluation\run-phase-11
```

`--strategy` accepts `all`, `lexical`, `vector`, `hybrid-rrf`, or
`hybrid-reranker`; `--limit` accepts 1–50 (default 5), `--repeats` accepts
1–10 (default 2), and `--technology` optionally accepts comma-separated
metadata values such as `MAVEN,JAVA`. The output directory contains the
machine-readable results, raw ranked results, CSV summary, Markdown report,
evaluation input, and sanitized Maven log. Use a fresh output directory to
preserve earlier runs.

Relevance metrics use only qrels with recorded human validation and verifiable
frozen-passage provenance. With fewer than five returned-result slots, the
top-5 metrics are reported as `NOT_AVAILABLE`. Cases without valid human qrels
are counted as excluded, not as zero relevance. The current v4 sample has no
validated qrels, so its relevance metrics are unavailable. Synthetic queries,
the local `local-token-hash-v1` embedding, and the temporary paragraph index
support technical exploration only; they do not establish semantic retrieval
quality. The configured reranker is presently an RRF pass-through. No external
LLM or embedding-provider calls are made.

Run the local deterministic harness unit tests with:

```powershell
python -m unittest discover -s scripts\tests -p "test_retrieval_evaluation.py" -v
```
