# Phase 10.5 — Mini Golden Set status

## Verdict

**PREPARED_AWAITING_LLM_AUTHORIZATION** — the v4 file is a prepared sample, not an LLM-generated mini Golden Set. No provider request was made.

## External-transfer gate

- Existing configuration identifies Azure OpenAI / an OpenAI-compatible endpoint and model `gpt-5-mini` (`application.yml` and the Phase 10.4 workflow).
- No explicit approval to transfer these data was present in the request or configuration inspected. The mere presence of credentials would not count as approval.
- The incident-analysis request would include case/source metadata, technical context, and the machine-redacted log excerpt.
- The qrel request would include the generated diagnostic query and analysis, plus exact corpus passage text, document paths, hashes, and offsets.
- No API key was read, printed, or used. No external call was attempted.

## Prepared sample

- Existing candidates selected: 10 of the 30 available (maximum 10).
- Build-tool coverage: {'Maven': 5, 'Gradle': 5}.
- Source error-category coverage: {'dependencies': 1, 'Java compilation': 1, 'documentation generation': 2, 'build files parsing/interpretation': 2, 'non-Java compilation': 1, 'external program execution': 1, 'file not found': 1, 'configuration': 1}.
- Phase 10.3 qualification status: {'NEEDS_REVIEW': 10}.
- LLM incident analyses: 0; LLM qrel proposals: 0; qrel annotations: 0.
- Passage candidates: 300 across 10 cases, selected deterministically with up to 3 passages per document.
- Passage discovery is only `independent_corpus_scan`; no lexical, vector, hybrid, reranker, or human-manual results were available.
- Root causes and answerability remain unassessed; no incident was invented or promoted to `QUALIFIED`.

## Automatic checks and human status

- Candidate schema/source/safety checks: 10/10 passed.
- Passage source references (document hash, UTF-8 byte offsets, passage hash): 300/300 passed.
- Automatic validation errors: 0.
- `AUTOMATICALLY_VERIFIED` denotes structural/provenance checks only; it does not establish semantic relevance, answerability, or diagnosis.
- Human validations: 0; all selected cases require review.
- The candidate file reuses the v3 schema (schema version 3.0); v4 denotes the exploratory sample release, not a new annotation schema.

## Limits and next step

The sample is a deterministic subset of 30 unqualified Maven/Gradle candidates, not a representative benchmark. Versions are mostly unavailable; source licensing/provenance and redaction remain unresolved. The current corpus candidate pool does not include production retrieval output.

After explicit transfer authorization and human review of excerpts, adapt the Phase 10.4 provider runner to consume this v4 subset (its current CLI targets v3/30 cases), then inspect every proposed reference and retain LLM labels as proposals. Do not pass v4 data to the existing v3 commands as-is. Next, implement the retrieval evaluation harness and compare lexical, vector, hybrid RRF, and reranker configurations on the same approved queries and frozen corpus.
