# Retrieval evaluation report

- Run ID: `f6408936-04b4-4d0e-bd9e-2f571ed0fa7c`
- Dataset: `golden-set-v4-exploratory` (3.0); 10 input records, 10 evaluated, 0 skipped.
- Corpus snapshot: `sha256:045751f8b0b5d9b1aee3e12b05c981a47434992030239e9e96121f9b3ea0644b`; 10 verified documents.
- Strategies: lexical, vector, hybrid-rrf, hybrid-reranker.
- Result limit: 5; repeats: 2; technology filter: none.
- Local embedding: `local-token-hash-v1`.

## Technical measurements

| Strategy | Cases | Errors | Error rate | Empty rate | Mean passages | Latency mean / p50 / p95 (ms) | Duplicate rate | Stable order rate |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| lexical | 10 | 0 | 0.0000 | 1.0000 | 0.0000 | 4.6157 / 3.9511 / 6.2990 | NOT_AVAILABLE | 1.0000 |
| vector | 10 | 0 | 0.0000 | 0.0000 | 5.0000 | 8.7202 / 6.7252 / 20.2383 | 0.0000 | 1.0000 |
| hybrid-rrf | 10 | 0 | 0.0000 | 0.0000 | 5.0000 | 13.6406 / 10.5768 / 24.2472 | 0.0000 | 1.0000 |
| hybrid-reranker | 10 | 0 | 0.0000 | 0.0000 | 5.0000 | 13.7909 / 10.6969 / 24.4356 | 0.0000 | 1.0000 |

## Relevance measurements

Only qrels with an explicit human-validated case, reviewer identity and timestamp, and individually human-validated passage judgments are eligible. LLM proposals and automatic structural checks are excluded.

| Strategy | Status | Eligible cases | Excluded (no validated qrels) | Eligible without successful retrieval | Hit@5 | Precision@5 | Recall@5 | MRR | nDCG@5 |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| lexical | NOT_AVAILABLE | 0 | 10 | 0 | NOT_AVAILABLE | NOT_AVAILABLE | NOT_AVAILABLE | NOT_AVAILABLE | NOT_AVAILABLE |
| vector | NOT_AVAILABLE | 0 | 10 | 0 | NOT_AVAILABLE | NOT_AVAILABLE | NOT_AVAILABLE | NOT_AVAILABLE | NOT_AVAILABLE |
| hybrid-rrf | NOT_AVAILABLE | 0 | 10 | 0 | NOT_AVAILABLE | NOT_AVAILABLE | NOT_AVAILABLE | NOT_AVAILABLE | NOT_AVAILABLE |
| hybrid-reranker | NOT_AVAILABLE | 0 | 10 | 0 | NOT_AVAILABLE | NOT_AVAILABLE | NOT_AVAILABLE | NOT_AVAILABLE | NOT_AVAILABLE |

## Errors and skipped cases

- None.

## Interpretation and limitations

Technical latency, counts, empty/error/duplicate rates, and repeated-run stability describe this execution only; they do not establish relevance or that one strategy is more accurate. Synthetic queries are templates derived from existing v2 error-category metadata where v4 has no query. Vector retrieval uses the local token-hash embedding and the temporary paragraph index, not the production embedding provider or production chunking. The current reranker implementation is a pass-through over RRF, not a learned reranker. The v4 incidents remain candidate-only.

## Reproducibility

- Dataset SHA-256: `523ca9fc746cb983d3666960642360f0b80b00bc15c80ccad8165a5ffb539762`
- Snapshot ID: `sha256:045751f8b0b5d9b1aee3e12b05c981a47434992030239e9e96121f9b3ea0644b`
- Git revision: `abd30bc699ec16390f9b2c83360fd89580bd0b79`
- Python: `3.13.2`; OS: `Windows-11-10.0.26300-SP0`
- Started UTC: `2026-12-02T14:04:41.280853+00:00`
- External LLM/provider calls: none.
