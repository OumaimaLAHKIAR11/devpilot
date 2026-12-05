# Phase 10.4 — Technical coverage

| Family | Incident candidates | Corpus documents | LLM analyses | Human qrels | Status |
|---|---:|---:|---:|---:|---|
| Maven / Gradle | 30 | 3 Maven-specific; no dedicated general Gradle runbook | 0 | 0 | Existing candidates only; source terms and diagnosis unresolved |
| Docker | 0 | 2 | 0 | 0 | Documentation only; no incident logs in local datasets |
| GitHub Actions | 0 | 2 | 0 | 0 | GHALogs not downloaded; a selected-run workflow remains future work |
| Java / Spring Boot | 0 separately identified Spring incidents | 1 Java, 1 Spring Boot | 0 separately identified | 0 | Maven/Gradle logs do not establish Spring incidents |
| Automated tests / JUnit | 0 new incidents | 1 JUnit | 0 | 0 | No local test-failure incident source identified |

Frozen corpus snapshot: `sha256:045751f8b0b5d9b1aee3e12b05c981a47434992030239e9e96121f9b3ea0644b` (10 Markdown documents).

The current passage pool is the complete, deterministic scan of corpus paragraphs, with exact UTF-8 byte offsets and SHA-256 references. Retrieval result ingestion is supported by `retrieval-pool-input-v3.schema.json` and `retrieval-pool-input-v3.jsonl`; no production lexical, vector, hybrid or reranker results have been supplied yet. The workflow records uncovered methods rather than claiming those methods participated.

Do not treat family presence in the documentation as incident coverage.
