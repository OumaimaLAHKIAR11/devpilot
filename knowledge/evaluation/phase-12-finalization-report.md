# Phase 12 — RAG Socle finalization report

## 1. Executive summary

**Verdict: `PARTIALLY_READY`.** The existing Knowledge Engine components work
as an independently composed service pipeline on PostgreSQL/pgvector. A new
deterministic integration test ingested a controlled Markdown document,
explicitly indexed it, retrieved it lexically and through hybrid retrieval,
built context, generated a stubbed answer, and validated the citation against
the persisted chunk/document. The no-result path also abstained without
calling generation.

The test demonstrates the service pipeline, not an automatic production
workflow: document upload stops at `EXTRACTED`, while indexing is a separate
service with no HTTP endpoint/background trigger. In addition, no independent
semantic sufficiency or contradiction validator exists, and no live provider
call was authorized or made. These are material limitations before agent
integration. No production service/API, SecurityConfig, migration, MCP, or
Agents IA code was changed.

## 2. Audited architecture

Reviewed API/controller and DTOs, ingestion/extraction/cleaning/masking,
document lifecycle, chunking, embedding, JDBC persistence, PostgreSQL/pgvector
search, RRF/fusion/reranking, context assembly, prompt/generation/citation
validation, configuration, migrations V10/V11, unit/integration tests, and the
Phase 10.5/11 evaluation artifacts.

The component map, lifecycle, configuration values, invocation commands,
limitations, and proposed future integration payload are documented in
[`knowledge-engine.md`](../knowledge-engine.md). The pipeline is:

`upload → extract/clean/mask → persist EXTRACTED → explicit indexing → chunk/embed/persist INDEXED → lexical/vector retrieval → RRF/reranker → bounded context → grounded prompt → structured generation → citation membership validation`.

The configured production model names are `gpt-5-mini` for chat and
`text-embedding-3-small` at 1536 dimensions. Application configuration refers
to credentials through environment variables; no credential values were read
or used. All tests used doubles where needed, and no external LLM/embedding
call was made.

## 3. Maturity matrix

| Fonctionnalité | État | Preuves | Problèmes | Action |
|---|---|---|---|---|
| Ingestion de documents | PARTIAL | `DocumentIngestionServiceIT`, job/idempotence/versioning code, input/metadata limits | Upload persists `EXTRACTED`; no API/background trigger invokes indexing | Decide and implement an indexing lifecycle before treating upload as searchable |
| Extraction et nettoyage | DONE | Text/PDF extractor tests; strict UTF-8, PDF page/text bounds, normalization | PDF is native-text only; no OCR | Documented; OCR is outside this phase |
| Chunking | DONE | Sliding-window unit tests; preserves final remainder and offsets | Character-based, not token-based | No change |
| Embeddings | PARTIAL | Batch/dimension/finite-value tests; E2E uses a deterministic local embedder | Production provider and failure/timeout behavior not exercised | Optional authorized provider smoke test and timeout policy later |
| Persistance et métadonnées | DONE | JDBC and schema integration tests; V10/V11; atomic index replacement | No new migration required | No schema change |
| Vector retrieval | PARTIAL | `KnowledgeIndexingAndRetrievalIT`, filters and pgvector query verified | Returns nearest candidates without a minimum-similarity threshold | Calibrate an independent sufficiency policy with approved qrels before adding threshold |
| Recherche lexicale | PARTIAL | `HybridRetrievalIT` proves exact identifiers/phrases and filters; bound query/filter/limit parameters | Phase 11 template queries all returned empty; no GIN FTS index in V10/V11 | Improve query construction/evaluation first; do not mask results or add migration now |
| Hybrid retrieval / RRF | DONE | Unit/IT coverage for common filters, deduplication, deterministic ties, limits and failure path | Fail-closed when either retriever errors, by current contract | No change |
| Reranking | PARTIAL | Candidate-preservation tests and E2E path | Configured reranker only copies RRF score/order; no learned relevance gains demonstrated | Keep replaceable interface; do not claim relevance improvement |
| Context assembly | DONE | Context-builder tests; real passage IDs/metadata carried into context | Character budget, not token budget; overflow aborts retrieval rather than trimming | Documented; current defaults fit tested corpus |
| Génération RAG | PARTIAL | Prompt, strict JSON parser, output bounds, provider error wrapper and service tests | No live provider/timeout test; model adherence is not a semantic guarantee | Provider smoke test only with explicit authorization; define timeout/retry behavior |
| Citations | PARTIAL | Validator maps citation IDs to actual context chunks/documents and rejects unknown IDs | Structural provenance does not prove claim entailment; every factual claim cannot be independently checked | Preserve limitation; consider semantic validation only with an explicit design |
| Abstention | PARTIAL | Empty context, insufficient/malformed output and invalid citations abstain; tests cover cases | No independent contradiction detector or evidence-confidence threshold; prompt instruction alone is not detection | Keep model instruction as a fallback, not as a verified safety mechanism |
| Error handling | PARTIAL | Retrieval/generation wrappers and controller map failures to controlled responses; unit tests | No end-to-end live timeout; context budget failure currently maps to 503 | Existing controlled behavior retained; decide API semantics separately |
| Evaluation | PARTIAL | Phase 11 harness tested all four strategies; 10 cases, 2 repeats, 80 results | 0 validated qrels; synthetic queries, local token-hash embeddings and paragraph corpus | Obtain reviewed queries/qrels before relevance comparisons |
| Sécurité et limites d’entrée | PARTIAL | Ask request bounds; ingestion bounds; SQL bind parameters; auth controller test; secret masker tests | Masking is pattern-based and incomplete; global CSRF configuration was not changed or threat-model reviewed here | Do not treat masking as a guarantee; review deployment threat model separately |

## 4. Issues identified and Phase 11 empty lexical results

### Upload does not index

`KnowledgeIngestionController` calls `DocumentIngestionService`. That service
imports a new record in `EXTRACTED` state and returns success. The search
repositories require `INDEXED` by default. `DocumentIndexingService` performs
chunking, embedding and persistence, but search found no controller, job or
event that invokes it. The Phase 12 integration test calls indexing explicitly
to validate all components without changing the production lifecycle.

This is the main operational gap. Choosing synchronous indexing, a queue/job,
or a separate administrative operation changes lifecycle/API behavior and
should be decided before implementing it.

### Phase 11 lexical empty-result rate

The recorded Phase 11 dataset had ten synthetic queries, each templated as a
full natural-language sentence such as “How can I diagnose dependencies in a
Maven build?”. PostgreSQL `websearch_to_tsquery('simple', ...)` keeps ordinary
terms and combines unquoted terms conjunctively; unlike an English
configuration, `simple` does not remove stop words. Requiring all words from
the template to occur in a corpus passage plausibly explains the 10/10 lexical
empty results. This does **not** show that the SQL retriever is universally
empty: a PostgreSQL IT confirms matches for exact error codes,
`IllegalStateException`, and technical phrases. The new E2E test also confirms
an ingested/indexed exact token is found lexically. No artificial result,
ranking change, or migration was introduced.

The migrations include an HNSW vector index but no GIN full-text index;
lexical query text vectors are computed in the predicate. That is a scale
consideration, not an explanation for the observed all-empty result rate.

### Grounding and answer limits

Citation validation confirms that cited IDs exist in the exact retrieved
context, that answer markers correspond to the returned IDs, and that response
citations resolve to real chunk/document metadata. It cannot verify semantic
entailment. Similarly, a prompt asking the model to detect contradictions is
not an independent contradiction detector. The vector retriever has no
minimum-similarity filter and can return nearest-neighbor passages for an
unrelated question whenever indexed documents exist. The explicit empty-result
abstention path therefore does not equal a reliable semantic answerability
test.

The system prompt treats documents as untrusted data and the prompt builder
serializes/masks supplied values. `SecretMasker` covers a set of common token,
Bearer, password and private-key forms, not every possible secret. No claim is
made that this heuristic guarantees redaction.

## 5. Corrections and changes

No production defect was changed because the operational indexing trigger,
retrieval sufficiency threshold, and semantic contradiction handling require
behavioral/design decisions and, for thresholds, validated relevance data.
The minimal correction in scope was adding an end-to-end service-pipeline IT.
Documentation records the lifecycle gap and evidence limitations without
changing API contracts or the database schema.

The new test uses ephemeral Testcontainers PostgreSQL/pgvector and local
deterministic doubles. It verifies ingestion, explicit indexing, actual
chunk/embedding persistence, lexical retrieval, hybrid retrieval/context,
mocked grounded response, citation identity/provenance, and a filter-induced
no-result abstention with generation skipped. It does not call the live
`/api/knowledge/ask` endpoint through the whole pipeline; that endpoint's
authentication/request/response contract is separately covered by
`RagAskControllerTest`.

## 6. Tests executed and exact results

| Suite | Result |
|---|---|
| Python evaluation tooling: `python -m unittest discover -s scripts\tests -v` | 27 passed, 0 failed |
| Java unit tests: complete Maven Surefire suite | 142 passed, 0 failures/errors/skips |
| Java integration tests: complete Maven Failsafe suite with the Phase 11 harness inputs supplied | 46 passed, 0 failures/errors/skips |
| New `KnowledgeEngineEndToEndIT` | 2 passed, 0 failures/errors |
| Complete Maven `verify` (configured for `RetrievalEvaluationHarnessIT`) | `BUILD SUCCESS`, 1m56s |

An initial unconfigured `mvn verify` ran 142 unit tests successfully but its
Phase 11 evaluation IT failed during Spring property injection because that
test requires explicit dataset, snapshot, pool and output properties. Rerunning
the full suite with the local Phase 11 input properties supplied passed all
142 unit and 46 integration tests. The documented CLI supplies those
properties. No test contacted a provider.

The Phase 11 stored exploratory run included:

| Strategy | Cases / attempts | Error rate | Empty-result rate | Mean latency | Stable order |
|---|---:|---:|---:|---:|---:|
| Lexical | 10 / 20 | 0 | 1.0000 | 4.6157 ms | 1.0000 |
| Vector | 10 / 20 | 0 | 0.0000 | 8.7202 ms | 1.0000 |
| Hybrid RRF | 10 / 20 | 0 | 0.0000 | 13.6406 ms | 1.0000 |
| Hybrid + reranker | 10 / 20 | 0 | 0.0000 | 13.7909 ms | 1.0000 |

Those technical measurements compare execution only. Relevance metrics remain
`NOT_AVAILABLE`: 0 validated qrel cases. This sample cannot establish that any
strategy is more accurate.

## 7. End-to-end results

| Scenario | Evidence | Result |
|---|---|---|
| Valid controlled document ingestion | `KnowledgeEngineEndToEndIT` | Passed; persisted as `EXTRACTED` |
| Chunk creation and embedding persistence | Explicit `DocumentIndexingService.index` on Testcontainers DB | Passed |
| Lexical and vector/hybrid retrieval | Exact token and filtered retrieval against persisted chunk | Passed |
| RRF, context construction and citations | Hybrid service result mapped to actual document/chunk; generator double returns `[S1]` | Passed |
| No result / no evidence | Nonmatching metadata filter yields empty retrieval | Passed; abstained and skipped generation |
| Unknown citation / malformed response / generation exception | Citation, generator and answer-service unit tests | Passed |
| Live Azure/OpenAI generation and timeout | Not run | Not validated; no external calls |
| Upload automatically produces searchable index | No endpoint/job exists | Not implemented; lifecycle gap remains |

The positive integration case exercises the whole service chain but explicitly
calls indexing between upload and ask. Therefore it is not evidence that a
successful upload is immediately searchable.

## 8. Unresolved issues and technical limitations

1. Indexing must be triggered after ingestion; choose the lifecycle/API
   approach before agent integration.
2. No independent similarity/confidence sufficiency threshold or contradiction
   detector exists. Adding thresholds without validated qrels risks silently
   suppressing valid evidence or overclaiming abstention quality.
3. RRF reranking is a no-op ordering pass-through; Phase 11 measures no
   relevance gains.
4. Phase 11 queries and corpus representation are synthetic/exploratory; no
   human qrels are validated. The local embedding model does not model
   production embedding quality.
5. Lexical full-text search has no GIN index in V10/V11; query performance on
   a large corpus is unknown. No migration was justified or added.
6. Citation checks are structural, not semantic. The model may still return a
   claim inconsistent with a cited passage despite the grounding prompt.
7. Provider timeout/retry behavior was not verified. Live provider generation
   and embedding are not part of ordinary tests.
8. Secret masking is heuristic and incomplete; source/provider data handling
   still requires policy review.
9. E2E coverage uses real services and database but deterministic fake
   embedding/generation, and the production HTTP ask route is tested
   separately, not end-to-end with the database.
10. A normal Maven `verify` must receive evaluation properties for
    `RetrievalEvaluationHarnessIT`; the Phase 11 script handles this. Without
    them, that IT fails during property injection.

## 9. RAG readiness and future `KnowledgeContext`

The RAG service components are functional and reproducibly tested when a
document has been explicitly indexed. The socle is **partially ready** for
integration because the ingestion lifecycle is not operationally connected to
indexing, and evidence sufficiency/semantic grounding are not independently
verified. Resolve the lifecycle choice and agree on caller-visible statuses
before agent integration; do not present model abstention instructions as
independent verification.

Proposed future contract (not implemented; no Agents IA/MCP integration):

```text
KnowledgeContext {
  contextId: UUID
  query: string
  status: SUCCESS | NO_RESULTS | ERROR
  evidenceSufficiency: UNKNOWN | INSUFFICIENT | SUFFICIENT
  passages: [{
    citationId: string
    chunkId: UUID
    documentId: UUID
    sourceUri: string | null
    title: string | null
    content: string
    metadata: map<string, string>
    scores: { lexical: number | null, vector: number | null,
              fused: number | null, reranker: number | null }
  }]
  error: { code: string, retryable: boolean } | null
  retrievalVersion: string
  createdAt: timestamp
}
```

The contract transports evidence and retrieval state only. It must not move
diagnostic reasoning into the Knowledge Engine. `evidenceSufficiency` should
remain `UNKNOWN` until an independent, measured rule exists.

## 10. Next steps before Agents IA integration

1. Decide and implement the indexing trigger (synchronous, job/queue, or
   separately authorized operation), including failure/retry and status
   semantics.
2. Build reviewed diagnostic queries and human-validated qrels; rerun Phase 11
   before tuning retrieval or adding evidence thresholds.
3. Decide whether and how to add a GIN full-text index based on corpus-scale
   measurements; do not change V10/V11 without that evidence.
4. Define provider timeout/retry settings and run an optional live smoke test
   only after explicit data-transfer authorization.
5. Agree on the proposed context result/error statuses and preserve source
   identity; keep answer reasoning with Agents IA.

## 11. Files changed in Phase 12

| File | Change |
|---|---|
| `backend/src/test/java/ma/ensias/devpilot/knowledge/internal/rag/KnowledgeEngineEndToEndIT.java` | Added two deterministic PostgreSQL/pgvector service-pipeline integration tests |
| `knowledge/knowledge-engine.md` | Added architecture, lifecycle, API/configuration, run instructions, limitations and proposed context contract |
| `knowledge/evaluation/phase-12-finalization-report.md` | Added this audit and validation report |

No pre-existing files were edited in Phase 12.

## 12. Scope and final Git state

- MCP code: not modified.
- Agents IA code: not modified.
- Production Knowledge Engine services/API: not modified.
- `SecurityConfig`: not modified.
- Database migrations: not modified.
- Golden Sets: not modified.
- External LLM/provider calls: none.
- Commit/push: none.

The worktree was already dirty before Phase 12 (including uncommitted
Knowledge Engine, evaluation, and other artifacts). Those changes were
preserved. At final inspection the pre-existing tracked modifications remained
`JdbcKnowledgeChunkRepository.java`, `KnowledgeChunkRepository.java`, and
`knowledge/evaluation/README.md`; the prior untracked RAG/evaluation artifacts
also remained. The three files listed above are the only Phase 12 additions.
HEAD remained `abd30bc`; no staging, commit, or push was performed.
