# DevPilot Knowledge Engine: handover audit (Copilot → Claude Code)

- **Audit date:** 2026-12-05
- **Branch:** `feature/knowledge-ingestion`
- **Scope:** read-only audit. This report is the only file I created. I changed no source, migration, configuration or evaluation artifact.

---

## 1. Executive summary

**Verdict: `PHASE_13_PARTIALLY_IMPLEMENTED`.** Phase 13 is functionally complete, but two items keep it from being closed.

Copilot did not stop at the question about the `INDEXING` / `INDEXING_FAILED` migration. It went on to implement Phase 13 end to end:

- the enum values;
- the migration `V12__document_indexing_lifecycle.sql`;
- the `POST /api/knowledge/documents/{id}/index` and `GET /api/knowledge/documents/{id}` endpoints;
- compare-and-set claiming, idempotence, retry and job tracking;
- integration and controller tests;
- a Phase 13 report.

I re-ran the suites during this audit (provider variables stripped, ephemeral Testcontainers):

- **148/148 Java unit tests pass.**
- **46/47 Java integration tests pass.**
- **27/27 Python tests pass.**
- All Phase 13 tests pass.

The one failing IT is `RetrievalEvaluationHarnessIT`. It is a **pre-existing Phase 11 defect**, not a Phase 13 regression: the harness needs `-Devaluation.*` properties and has no guard. As a result, a plain `mvn verify` is **red**.

Two things are still needed to close Phase 13:

1. **Stale `INDEXING` recovery.** If the JVM dies while indexing, the document stays in `INDEXING` forever. Every retry is then rejected with `INDEXING_IN_PROGRESS`, and only manual SQL can unblock it.
2. **A green default build.** The harness IT must be gated so that `mvn verify` passes.

Biggest project risk: **none of Phases 7–13 is committed.** The last commit is Lot 6 (`abd30bc`). Hybrid retrieval, RAG, evaluation, Golden Sets v2–v4 and Phase 13 all exist only in the working tree.

---

## 2. Actual Git state (verified)

| Item | Value |
|---|---|
| Current branch | `feature/knowledge-ingestion` |
| HEAD | `abd30bc feat(knowledge): complete lot 6 chunking and vector indexing` |
| Staged changes | none (`git diff --cached --stat` is empty) |
| Stashes | none |
| Modified tracked files | 10 (`+485 / −44`) |
| `git status --short` entries | 93 (10 `M` + 83 `??`, some of them whole directories) |

**Modified tracked files (diffed against Lot 6):**

- `DocumentStatus`
- `DocumentChunkEmbeddingService`
- `DocumentIndexingResult`
- `DocumentIndexingService`
- `JdbcKnowledgeChunkRepository`
- `JdbcKnowledgeDocumentRepository`
- `KnowledgeChunkRepository`
- `KnowledgeDocumentRepository`
- `KnowledgeIndexingAndRetrievalIT`
- `knowledge/evaluation/README.md`

**Untracked work, grouped by phase (from file contents and mtimes, all on 2026-12-02):**

- **Phase 7 (hybrid retrieval):** `internal/retrieval/*`, which includes:
  - `HybridRetrievalService`, `ReciprocalRankFusion`, `RrfCandidateReranker`, `JdbcLexicalChunkSearch`;
  - `KnowledgeContext`, `KnowledgeContextBuilder`, `SearchFilters`;
  - their tests.
- **Phase 8 (RAG):** `internal/rag/`, plus `api/RagAskRequest`, `RagAskResponse`, `AnswerCitation`, `internal/web/RagAskController`, and their tests.
- **Phase 10 (Golden Set data):** `knowledge/evaluation/*-v2/v3/v4*`, the `phase-10*.md` reports, and the scripts `prepare-*`, `qualify-*`, `validate-*`, `golden-set-llm-assist.py`.
- **Phase 11 (evaluation harness):**
  - `RetrievalEvaluationHarnessIT`;
  - `scripts/retrieval-evaluation.py`, `scripts/map-retrieval-results-to-pool.py`, `scripts/tests/`;
  - `knowledge/evaluation/run-phase-11/`;
  - `phase-11-evaluation-architecture.md`.
- **Phase 12 (finalization):** `KnowledgeEngineEndToEndIT`, `knowledge/knowledge-engine.md`, `phase-12-finalization-report.md`.
- **Phase 13 (indexing lifecycle):** see §6.
- **Not project work:**
  - `devpilot-source.zip`, `lot5.pdf`, `lot7_8.pdf`;
  - `scripts/__pycache__/`.

  These must not be committed.

**Copilot's work versus earlier work.** Everything in commits `048e8a8 … abd30bc` (Lots 1–6) predates the uncommitted Copilot session. Everything in the working tree (Phases 7–13) is uncommitted Copilot-session output.

One limit on this split: because the changes are not committed, Git cannot show how the 10 modified files were divided between phases. For example, `JdbcKnowledgeChunkRepository.search(SearchFilters)` is Phase 7 code, while `countByDocumentId` is Phase 13 code. I made that attribution from code content, not from Git history.

---

## 3. Verified architecture

### Backend layout

The backend is Spring Boot, with Flyway, JdbcClient, pgvector and Spring AI. The Knowledge Engine lives in `ma.ensias.devpilot.knowledge`:

| Package | Contents (verified) |
|---|---|
| `api/` | Public DTOs: `DocumentIndexingResponse`, `KnowledgeDocumentStatusResponse`, `RagAskRequest`/`Response`, `AnswerCitation` |
| `internal/domain` | `KnowledgeDocument`, `DocumentStatus`, `IngestionJob`, `IngestionJobStatus` |
| `internal/ingestion` | Extractor router, PDF and plain-text extractors, `TextCleaner`, `SecretMasker`, `DocumentIngestionService` |
| `internal/chunking` | `SlidingWindowDocumentChunker` |
| `internal/embedding` | `TextEmbedder`, `DocumentChunkEmbeddingService` |
| `internal/indexing` | `DocumentIndexingService`, `DocumentIndexingResult`, `…RejectedException`, `…FailedException` |
| `internal/persistence` | JDBC repositories for documents, chunks and ingestion jobs |
| `internal/retrieval` | Lexical, vector and hybrid search (RRF), a pass-through reranker, the context builder |
| `internal/rag` | `RagAnswerService`, `RagPromptBuilder`, `CitationValidator`, `SpringAiGroundedAnswerGenerator` |
| `internal/web` | `KnowledgeIngestionController`, `KnowledgeDocumentLifecycleController`, `RagAskController` |

### Migrations

- `V1__init`
- `V10__knowledge_foundation`
- `V11__knowledge_chunk_metadata_and_offsets`
- `V12__document_indexing_lifecycle` (untracked)

### Routes (verified by grep)

| Route | Controller |
|---|---|
| `POST /api/knowledge/documents` (upload) | `KnowledgeIngestionController` |
| `POST /api/knowledge/documents/{documentId}/index` | `KnowledgeDocumentLifecycleController` |
| `GET /api/knowledge/documents/{documentId}` | `KnowledgeDocumentLifecycleController` |
| `POST /api/knowledge/ask` | `RagAskController` |

There are no route conflicts. `SecurityConfig` ends with `.anyRequest().authenticated()`, so all knowledge routes require authentication. `SecurityConfig` is not in the diff, so it is unchanged.

### Test configuration

- `src/test/resources/application-test.yml` sets `spring.ai.model.chat/embedding: none` and `devpilot.knowledge.embedding.provider: fake`.
- `EmbeddingProbeIT` is `@Tag("azure")` and excluded by failsafe `<excludedGroups>azure</excludedGroups>`.
- All ITs use ephemeral `pgvector/pgvector:pg16` Testcontainers.

---

## 4. Completed phases and evidence

| Phase | Status | Evidence |
|---|---|---|
| 1–6 (Lots) | Committed | Commits `bacb0f6`…`abd30bc`. `PgVectorSchemaIT`, `KnowledgeRepositoriesIT`, `DocumentIngestionServiceIT`, `JdbcKnowledgeChunkRepositoryIT` pass. |
| 7 Hybrid retrieval | Implemented, uncommitted | `HybridRetrievalService`, `ReciprocalRankFusion`, `JdbcLexicalChunkSearch`. `HybridRetrievalIT` (10/10) and the unit tests pass. The reranker (`RrfCandidateReranker`) is a pass-through. |
| 8 Grounded RAG | Implemented, uncommitted | `RagAnswerService`, `CitationValidator`, `RagAskController`. Unit tests pass. Citation validation is structural only. |
| 9 Stabilization | No separate artifact found | No phase-9 report exists. Its effects can't be isolated without commits. |
| 10 Golden Set data | Present, uncommitted | v2/v3/v4 artifacts and `phase-10*.md` reports. v4 is "exploratory". There are no human-validated qrels. |
| 11 Evaluation harness | Implemented, **has a defect** | `RetrievalEvaluationHarnessIT` plus `scripts/retrieval-evaluation.py`. Passes only when launched by the script (see §11, D1). |
| 12 Finalization | Implemented, uncommitted | `KnowledgeEngineEndToEndIT` (2/2 pass). This is a service-level E2E: it calls `ingestion.ingest` and then `indexing.index`, not HTTP. |
| 13 Indexing lifecycle | **Functionally implemented**, uncommitted | See §6. |

---

## 5. Exact Copilot stopping point

File modification times on 2026-12-02 reconstruct the sequence:

| Time | Event |
|---|---|
| 14:30:03 | `phase-12-finalization-report.md` written (end of Phase 12) |
| 14:38:52 | `V12__document_indexing_lifecycle.sql`, `DocumentStatus`, repository interfaces and implementations written (start of Phase 13) |
| 14:40–14:43 | DTOs, `DocumentIndexingFailedException`, `KnowledgeDocumentLifecycleController` and its test written |
| 14:46:35 | `DocumentIndexingService` (last source edit) |
| 14:46:49 | `KnowledgeIndexingAndRetrievalIT` (last test edit) |
| 14:47–14:49 | Maven `verify` run, filtered to the two Phase 13 ITs |
| 14:50:42 | `knowledge/knowledge-engine.md` updated |
| **14:52:02** | **`phase-13-indexing-lifecycle-report.md`: the last modified file** |

**Stopping point:** Copilot finished Phase 13 and wrote its report. The report's verdict is `READY_FOR_END_TO_END_RAG_VALIDATION`. Copilot did not:

- re-run the full IT suite;
- address stale-lock recovery;
- commit anything.

---

## 6. Phase 13 implementation status

| Requirement | Status | Evidence |
|---|---|---|
| New statuses | ✅ | `DocumentStatus` adds `INDEXING` and `INDEXING_FAILED` |
| Explicit trigger | ✅ | `KnowledgeDocumentLifecycleController.index` maps to `POST /{documentId}/index` and calls `DocumentIndexingService.index` |
| Status endpoint | ✅ | `KnowledgeDocumentLifecycleController.getStatus`. Returns id, title, status, active and updatedAt, with no extracted content. |
| Idempotence | ✅ | `DocumentIndexingService.java:73`: an `INDEXED` document returns `alreadyIndexed=true` with its existing chunk count and is not re-embedded. Tested in `indexingReplacesPreviousChunksAndMarksDocumentIndexed` (`verify(embedder, times(1))`). |
| Concurrency protection | ✅ (live process) | `:83`: the compare-and-set `transitionStatus(current → INDEXING)` uses `UPDATE … WHERE status = :expected` (`JdbcKnowledgeDocumentRepository.java:217`). The loser gets `INDEXING_IN_PROGRESS`, mapped to 409. Tested in `concurrentIndexRequestDoesNotStartAnotherEmbedding`. |
| Retry after failure | ✅ (in-process failures) / ❌ (crash) | `:141` catch → `INDEXING → INDEXING_FAILED`, and `ensureIndexable` accepts `INDEXING_FAILED`. Tested in `embeddingFailureCanBeRetriedWithoutLosingExistingChunks` and `indexingRollsBackChunkReplacementAndStatusOnDatabaseFailure`. **Gap:** nothing recovers a document stuck in `INDEXING` after a crash (D2). |
| Atomic replacement / no duplicates | ✅ | `persist()` (`:190`) runs in a single `TransactionTemplate`: `lockById` (`:195`) re-checks for `INDEXING` and unchanged text, then `deleteByDocumentId` (`:221`), `insertAll` (`:222`), `updateStatus(INDEXED)` (`:223`) and `jobs.finish(SUCCEEDED)`. Embedding happens before the transaction. Tested in `indexingRollsBackChunkReplacementAndStatusOnDatabaseFailure`, where a DB trigger forces a failure and the previous chunk survives. |
| Controlled errors | ✅ | 404 `DOCUMENT_NOT_FOUND`; 409 for inactive, ineligible or in-progress; 503 `INDEXING_FAILED` with a generic message plus documentId and jobId, so no provider detail leaks. Tested in `reportsConflictingAndFailedIndexingWithoutLeakingProviderDetails`. |
| Job audit trail | ✅ | Each attempt writes a `knowledge_ingestion_job` row, `RUNNING → SUCCEEDED/FAILED`. |
| PostgreSQL/pgvector ITs | ✅ | `KnowledgeIndexingAndRetrievalIT` (6 tests). V12 is applied by Flyway in Testcontainers. |
| No external calls | ✅ | Mocked `TextEmbedder`, `provider: fake`, azure tag excluded |

Upload behavior is unchanged: upload still ends in `EXTRACTED`, and indexing is a separate, explicit call. This matches the MVP design that was chosen.

---

## 7. Migration status

- **Created:** yes. `backend/src/main/resources/db/migration/V12__document_indexing_lifecycle.sql` (untracked).
- **Content:** it drops `knowledge_document_status_check` and adds `chk_knowledge_document_status` with the six values. The dropped name is correct: it is PostgreSQL's auto-generated name for the inline `CHECK` in `V10__knowledge_foundation.sql:19`. The migration changes no tables or columns.
- **Applied to Testcontainers databases:** yes, verified. Flyway ran V12 in every IT context during my `verify` run, and the lifecycle ITs that write `INDEXING`/`INDEXING_FAILED` pass.
- **Applied to the developer's local or shared database:** ~~unknown. I did not connect to any non-test database~~

  > **Correction (2026-12-05, pre-commit audit).** That statement was wrong.
  > `DevpilotBackendApplicationTests` is a plain `@SpringBootTest` with no
  > Testcontainers and no `test` profile. It therefore uses the main
  > datasource (`localhost:5433/devpilot`, the `devpilot-db` container) with
  > Flyway enabled. Every `mvn verify`, including the one I ran in this
  > audit, connected to the local database.
  >
  > A read-only check of `flyway_schema_history` shows that **V12 was applied
  > there on 2026-12-02 at 14:48:25**, during Copilot's Phase 13 build. The
  > applied checksum (1596155041) matches the V12 file. My later runs found
  > nothing pending. See `pre-commit-audit-report.md` §3.
- **Was the migration authorized?** There is no evidence either way. Git history has no trace, because nothing was committed. Copilot's report says the migration "was necessary" but does not record an approval. **You should confirm that you accept V12 before it is committed.**

---

## 8. Endpoint status

The endpoint exists: `KnowledgeDocumentLifecycleController`, mapped at `@RequestMapping("/api/knowledge/documents")`.

- `POST /{documentId}/index` returns `DocumentIndexingResponse(documentId, status="INDEXED", chunkCount, alreadyIndexed, jobId)`.
- `GET /{documentId}` returns `KnowledgeDocumentStatusResponse`, or 404.

`KnowledgeDocumentLifecycleControllerTest` has 6 MockMvc tests, with the service mocked:

- `indexesDocumentAndReturnsCountsAndIdempotenceFlag`
- `deniesUnauthenticatedIndexAndStatusRequests`
- `returnsNotFoundForUnknownDocument`
- `reportsConflictingAndFailedIndexingWithoutLeakingProviderDetails`
- `returnsDocumentLifecycleStatusWithoutExtractedContent`
- `returnsNotFoundWhenStatusDocumentDoesNotExist`

---

## 9. Indexing lifecycle status

```
upload:  RECEIVED → EXTRACTED                (or FAILED on extraction error)
index:   EXTRACTED        ─CAS→ INDEXING ─tx→ INDEXED
         INDEXING         ─on error→  INDEXING_FAILED
         INDEXING_FAILED  ─CAS→ INDEXING   (retry)
         INDEXED          → no-op, alreadyIndexed=true
         INDEXING         → 409 INDEXING_IN_PROGRESS   (forever, if the owner process died: D2)
```

Retrieval paths filter on `status = 'INDEXED' AND active`:

- vector: `JdbcKnowledgeChunkRepository.search`;
- lexical: `JdbcLexicalChunkSearch.java:48-49`.

Chunks belonging to `INDEXING`, `INDEXING_FAILED` or `EXTRACTED` documents are therefore never served.

---

## 10. Test inventory and results

### Results I produced during this audit (2026-12-05)

All runs had every `AZURE*`/`OPENAI*` variable unset.

| Suite | Command | Result |
|---|---|---|
| Java unit (Surefire) | `./mvnw -q -B verify` (from `backend/`) | **148 run, 0 failures, 0 errors** |
| Java IT (Failsafe) | same | **47 run, 1 error.** `BUILD FAILURE` |
| Python | `python -B -m unittest discover -s scripts/tests -p "test_*.py"` | **27 run, OK** |

### Integration tests per class

| IT class | Result |
|---|---|
| `KnowledgeRepositoriesIT` | 17/17 ✅ |
| `PgVectorSchemaIT` | 5/5 ✅ |
| `DocumentIngestionServiceIT` | 2/2 ✅ |
| `JdbcKnowledgeChunkRepositoryIT` | 4/4 ✅ |
| `HybridRetrievalIT` | 10/10 ✅ |
| `KnowledgeIndexingAndRetrievalIT` | 6/6 ✅ |
| `KnowledgeEngineEndToEndIT` | 2/2 ✅ |
| `RetrievalEvaluationHarnessIT` | **0/1 ❌**: `PlaceholderResolutionException: Could not resolve placeholder 'evaluation.repo-root'` |

### Tests Phase 13 added or changed

**`KnowledgeIndexingAndRetrievalIT`:**

- `concurrentIndexRequestDoesNotStartAnotherEmbedding`: new.
- `embeddingFailureCanBeRetriedWithoutLosingExistingChunks`: renamed from `embeddingFailureLeavesExistingIndexUntouched` and extended with a retry.
- `indexingReplacesPreviousChunksAndMarksDocumentIndexed`: idempotence assertions added.
- `indexingRollsBackChunkReplacementAndStatusOnDatabaseFailure`: now expects `INDEXING_FAILED` and tests a retry.

**`KnowledgeDocumentLifecycleControllerTest`:** 6 new tests (listed in §8).

### Comparison with Copilot's claims

- Copilot's Phase 13 run (`target/*-reports` timestamps, 2026-12-02 14:48–14:49) covered only `-Dit.test=KnowledgeIndexingAndRetrievalIT,KnowledgeEngineEndToEndIT`. The other six IT classes had last run at 14:24–14:25, **before** the Phase 13 edits.
- My full run confirms they still pass after Phase 13.
- 148 unit tests and 47 ITs match Phase 12's 142 + 46, plus 6 new controller tests and 1 new concurrency IT.

---

## 11. Known defects and limitations

### Defects

| ID | Severity | Origin | Description |
|---|---|---|---|
| D1 | High (build gate) | Phase 11 | `RetrievalEvaluationHarnessIT` (`@Value("${evaluation.repo-root}")` and the others) runs in every `mvn verify` with no `@EnabledIfSystemProperty` guard, so the default build is red. It only passes when launched by `scripts/retrieval-evaluation.py`, which supplies the `evaluation.*` properties. |
| D2 | Medium (reliability) | Phase 13 | **No stale-`INDEXING` recovery.** A crash or restart between the compare-and-set claim (`DocumentIndexingService.java:83`) and the commit or failure transition leaves the document in `INDEXING`. `ensureIndexable` (`:244`) then always rejects it with `INDEXING_IN_PROGRESS`. There is no lease or timeout based on `updated_at`, and no admin reset. |
| D3 | Low | Phase 13 | In the failure path (`:141-147`), if `transitionStatus(INDEXING→INDEXING_FAILED)` throws (for example, the DB is down), the exception escapes, the original cause is lost and D2 is triggered. |
| D4 | Process risk | All of 7–13 | About 40 Java files, a migration and all evaluation data are uncommitted. A single `git clean` or `checkout` would lose Phases 7–13. |

### Limitations

These are documented, carried over from Phase 12, and not blockers for the MVP:

- Indexing runs synchronously inside the HTTP request, so it is tied to embedding latency.
- There is no forced re-index of an `INDEXED` document.
- No single test goes from HTTP upload, to HTTP index, to `/ask` against the real DB. Controller tests mock the service, and the E2E is service-level.
- Citation validation is structural, not semantic.
- There is no evidence-sufficiency or contradiction detector.
- The reranker is a pass-through (RRF order).
- There are no human-validated qrels. Golden Set v4 is exploratory.
- Provider timeout and retry behavior has not been validated against a live provider.

---

## 12. Unfinished work

- **Phase 13 closure:** D2 and D3 (stale-lock recovery) and D1 (green default build).
- **Phase 13 reporting:** the report's §7 only reflects the filtered IT run. It should be updated after a full green run.
- **Commits:** Phases 7–13 need logical commits. You must authorize them, and the zip, PDF and `__pycache__` files must be excluded.
- **Priority 2 work:** the HTTP-level end-to-end scenario has not been started.
- **Markers:** none in the knowledge packages. `grep TODO|FIXME|XXX` over `main` and `test` returned nothing.

---

## 13. Recommended next action

**Close Phase 13 with two small, test-backed changes.** Neither needs a schema change.

1. **D1:** gate the harness IT, for example with `@EnabledIfSystemProperty(named = "evaluation.cases", matches = ".+")` on `RetrievalEvaluationHarnessIT`. This changes test code only. `scripts/retrieval-evaluation.py` already passes this property, so the evaluation workflow is unaffected.
2. **D2 and D3:** add stale-claim recovery to `DocumentIndexingService`. Allow `INDEXING → INDEXING` reclaim (or `INDEXING → INDEXING_FAILED`) when `updated_at` is older than a configurable lease, for example `devpilot.knowledge.indexing.stale-after`, defaulting to about 15 min. Do it with a conditional `UPDATE … WHERE status='INDEXING' AND updated_at < :threshold`. Also make the failure-path transition robust: catch the exception and add it as suppressed. Add an IT that sets a backdated `INDEXING` document and verifies the reclaim, plus a test confirming a fresh `INDEXING` document is still rejected.
3. Re-run the full suite and update the Phase 13 report with the full results:
   ```powershell
   .\backend\mvnw.cmd -f .\backend\pom.xml verify
   ```
   Expected result: 148+ unit tests and 47+ ITs, all green.

---

## 14. Proposed continuation plan

### Priority 0: protect the work (needs your authorization)

- Confirm that V12 is accepted.
- Commit Phases 7–13 as separate logical commits: retrieval, RAG, evaluation data, harness, finalization, lifecycle.
- Stage files explicitly by path. Exclude `devpilot-source.zip`, `lot5.pdf`, `lot7_8.pdf` and `scripts/__pycache__/`. Never use `git add .`.

### Priority 1: complete Phase 13

Fix D1, D2 and D3 as described in §13, then do a full green `verify` and update the Phase 13 report.

### Priority 2: validate the full pipeline at HTTP level

Add one `@SpringBootTest(webEnvironment=RANDOM_PORT)` IT with Testcontainers, a fake embedder and a fake generator. It should exercise:

1. `POST /documents` (upload);
2. `GET /{id}`, expecting `EXTRACTED`;
3. `POST /{id}/index`, expecting `INDEXED`;
4. a repeated index, expecting `alreadyIndexed`;
5. a forced embedding failure, expecting 503 and `INDEXING_FAILED`, then a successful retry;
6. parallel index requests, expecting one 200 and the rest 409 or `alreadyIndexed`;
7. `POST /ask`, expecting a cited answer;
8. `POST /ask` for an out-of-corpus question, expecting abstention.

### Priority 3: final RAG Socle review

Triage the limitations in §11:

- **Candidate blockers:** none, if the MVP scope is "explicit indexing, structural citations".
- **Document for the MVP:**
  - pass-through reranker;
  - no semantic citation check;
  - no human qrels;
  - synchronous indexing;
  - no forced re-index.

### Priority 4: Agent integration preparation

Only after Priorities 1–3 are done, agree on the `KnowledgeContext` contract with the Agents IA owner. `internal/retrieval/KnowledgeContext` already exists. Do not implement Agent or MCP wiring before that agreement.

---

## 15. Files inspected and files changed

### Inspected

**Git:** `status`, `branch`, `log -15`, `diff --stat`, full `diff`, `diff --cached`, `stash list`.

**Source:**

- `DocumentIndexingService`, `DocumentIndexingResult`, `DocumentIndexingFailedException`
- `DocumentStatus`, `DocumentChunkEmbeddingService`
- `JdbcKnowledgeDocumentRepository`, `JdbcKnowledgeChunkRepository` and their interfaces
- `JdbcLexicalChunkSearch`
- `KnowledgeDocumentLifecycleController`, `DocumentIndexingResponse`, `KnowledgeDocumentStatusResponse`
- `SecurityConfig` (matchers)
- Controller route mappings

**Migrations:** `V10`, `V11`, `V12`.

**Tests and configuration:**

- `KnowledgeIndexingAndRetrievalIT`, `KnowledgeDocumentLifecycleControllerTest`, `KnowledgeEngineEndToEndIT`
- `RetrievalEvaluationHarnessIT`, `EmbeddingProbeIT`
- `application-test.yml`
- `pom.xml` (failsafe configuration)
- `scripts/retrieval-evaluation.py` (property passing)

**Documentation:** `knowledge/evaluation/phase-13-indexing-lifecycle-report.md`.

**Build evidence:** Copilot-era `backend/target/surefire-reports` and `failsafe-reports`, captured before I re-ran.

### Changed

- **Created:** `knowledge/evaluation/copilot-to-claude-handover-report.md` (this file).
- **Build output:** `backend/target/` (git-ignored) was regenerated by the `verify` run. No tracked or untracked project file changed: before and after, there were 93 status entries and an identical `+485/−44` diff stat. I staged, committed and pushed nothing.

### Not read in full (stated for transparency)

- `knowledge/knowledge-engine.md`, `phase-12-finalization-report.md` and `knowledge/evaluation/README.md`. I relied on the code and on the reports' file lists instead.
- Golden Set data files. I did not open or modify them.
