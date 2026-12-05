# Phase 13.1: Regression fix and interrupted-indexing recovery

| | |
|---|---|
| Date | 2026-12-05 |
| Branch | `feature/knowledge-ingestion` (uncommitted, nothing staged) |
| Follows | [`copilot-to-claude-handover-report.md`](copilot-to-claude-handover-report.md), [`phase-13-indexing-lifecycle-report.md`](phase-13-indexing-lifecycle-report.md) |

## 1. Verdict

**`READY_FOR_END_TO_END_RAG_VALIDATION`**

| Evidence | Result |
|---|---|
| Full `mvn verify`, run with no Azure/OpenAI variables in the environment | `BUILD SUCCESS` |
| Java unit tests | 148/148 pass |
| Java integration tests | 53/53 pass |
| Python tests | 27/27 pass |
| Phase 11 harness | Now runs inside the default build and replays the stored Phase 11 run identically (80/80 rows) |

Documents interrupted during indexing are now recoverable. Every indexing attempt is fenced, so an attempt that has been superseded cannot corrupt the index. No migration was needed.

---

## 2. Task A: `RetrievalEvaluationHarnessIT`

### Reproduction

Running `./mvnw -B verify` from `backend/` failed with:

```
BeanCreation … PlaceholderResolutionException:
Could not resolve placeholder 'evaluation.repo-root' in value "${evaluation.repo-root}"
```

### Root cause

This was **not a regression introduced by Phase 13**.

- The harness reads nine `@Value("${evaluation.*}")` properties. Eight of them had no default.
- Only `scripts/retrieval-evaluation.py` supplies these properties, in its `command_for_maven`.
- Any run of the IT without them fails during Spring context creation, before any retrieval code executes.

**Evidence that the defect predates Phase 13:** `phase-12-finalization-report.md` already records it.

- §6: "An initial unconfigured `mvn verify` … its Phase 11 evaluation IT failed during Spring property injection."
- Limitation #10 says the same.

The IT passed at 14:24 on 2026-12-02 only because Copilot supplied the properties by hand. Retrieval code and context wiring are not involved:

- The harness's own context loads fine once the properties are present.
- The IT produces identical results before and after Phase 13 (§2.3).

The defect: an IT that sits in the default Failsafe suite but depends on external inputs, so the default build was red.

### Fix

The fix is in test code only. The IT is still enabled and its assertions are not weakened.

1. **Defaults for every `evaluation.*` property.** They reproduce the pinned Phase 11 run:

   | Input | Default |
   |---|---|
   | Cases | `knowledge/evaluation/run-phase-11/retrieval-evaluation-cases.json` (10 cases) |
   | Snapshot | `corpus-snapshot-v2.json` |
   | Pool | `document-candidate-pools-v3.jsonl` |
   | Strategies | All 4 |
   | Result limit / repeats | 5 / 2 |

   In a plain `mvn verify`, the harness therefore runs as a real regression test against the real pgvector container, the real lexical, vector and RRF searches, and the frozen corpus.

2. **Default output goes to `backend/target/retrieval-evaluation/`.** Committed evaluation artifacts are never overwritten.

3. **Path handling.** Paths are injected as strings and resolved against the repository root, which is located by walking up from the working directory to the folder containing both `backend/pom.xml` and `scripts/retrieval-evaluation.py`. Two problems found while fixing this:
   - Spring's `String → Path` conversion resolves relative values against the classpath.
   - Pre-existing empty, untracked directories `backend/knowledge/evaluation/` and `backend/backend/src/` defeated a directory-based root check. I left them in place.

4. **Script mode is unchanged.** Absolute `-D` paths behave exactly as before.

5. **New assertion.** The output must contain exactly `cases × strategies × repeats` rows, each with a selected strategy. This makes the test strictly stronger than before.

### Verification

| Mode | Result |
|---|---|
| Default (no `-D`) | Passed. 80 rows, all `SUCCESS`. Compared with the stored `run-phase-11/retrieval-evaluation-raw.jsonl`: same keys, and **80/80 identical passage rankings**. |
| Script-style `-D` properties (absolute paths, 2 strategies, limit 3, 1 repeat, output to a temp dir) | Passed. 20 rows, as expected. |

The 80/80 identical rankings show that the Phase 13 changes did not alter retrieval behavior.

---

## 3. Task B: recovering interrupted indexing

### What the existing schema provides (no migration needed)

| Information needed | Already available as |
|---|---|
| When the current claim was taken, by the DB clock | `knowledge_document.updated_at`. Every status transition sets it from `CURRENT_TIMESTAMP`, and nothing else touches it while a document is `INDEXING`. |
| Which attempt owns the document | Nothing explicit. I derived a **fencing token** from `updated_at` by making every claim move it strictly forward (`GREATEST(CURRENT_TIMESTAMP, created_at, updated_at + 1 µs)`) and return it with `RETURNING`. |
| The abandoned attempt's job | A `knowledge_ingestion_job` row with `document_id` set, `status='RUNNING'`, and exactly `message='Document indexing started'`. Upload jobs use different messages and are never matched. |

### Design

The recovery is lazy, compare-and-set based, and fenced.

```
index(id):
  doc = read
  INDEXED                     → alreadyIndexed (unchanged)
  EXTRACTED | INDEXING_FAILED → token = claimForIndexing(id, status)
  INDEXING                    → in one REQUIRES_NEW transaction:
                                  token = reclaimStaleIndexing(id, staleAfter)
                                    -- UPDATE … WHERE status='INDEXING' AND active
                                    --   AND updated_at < CURRENT_TIMESTAMP - staleAfter
                                    --   RETURNING updated_at
                                  if token: failRunningJobs(id, "Document indexing started",
                                                            "INDEXING_INTERRUPTED", …)
  no token → re-read: INDEXED → alreadyIndexed;
                      INDEXING → 409 INDEXING_IN_PROGRESS;
                      else → 409 DOCUMENT_NOT_ELIGIBLE
  start job → embed (outside any transaction) → persist(token) in one transaction
  on error → failIndexing(id, token)   -- fenced; its own failure is added as suppressed
```

`persist` runs in a single transaction:

1. `SELECT … FOR UPDATE` on the document.
2. Require `active`, `status = INDEXING`, `updated_at = token`. Otherwise fail with `INDEXING_SUPERSEDED`.
3. Require the extracted text to be unchanged.
4. Delete the old chunks and insert the new ones.
5. `completeIndexing(id, token)` → `INDEXED`. This is fenced, and the transaction aborts if it matches 0 rows.
6. `jobs.finish(SUCCEEDED)`.

**Configuration:** `devpilot.knowledge.indexing.stale-after`, default `PT15M`. It is set in `application.yml` and must be positive.

### Why this design

- **No startup reset.** A restart never touches `INDEXING` documents. In a multi-instance deployment, another node might still own them.
- **No scheduler.** Recovery happens only when someone asks to index the document. Nothing runs in the background, so there are no extra concurrency paths.
- **Fencing makes the threshold a liveness setting, not a safety setting.** "Never mark an active operation as stale" cannot be guaranteed purely from time without a heartbeat. With fencing, though, a wrongly reclaimed live attempt can still never commit or clobber anything. The worst case is wasted work (§5).
- **No Redis, Kafka, or other broker.** It uses only PostgreSQL row-level compare-and-set and `FOR UPDATE`.

---

## 4. Concurrency guarantees

| Scenario | Guarantee | Mechanism | Test |
|---|---|---|---|
| Two requests on an `EXTRACTED` document | Exactly one embeds | Compare-and-set `claimForIndexing` | `concurrentIndexRequestDoesNotStartAnotherEmbedding` (Phase 13) |
| Fresh `INDEXING` claim | Never reclaimed. 409, job stays `RUNNING`, no embedding | `updated_at < now − staleAfter` predicate | `freshIndexingClaimIsNeverTreatedAsStale` |
| Stale claim, single request | Recovered and indexed. Old job → `FAILED/INDEXING_INTERRUPTED`. Upload job untouched. | Reclaim + `failRunningJobs`, in one transaction | `staleIndexingDocumentIsRecoveredOnNextIndexRequest` |
| Stale claim, two instances at once | Exactly one winner, one embedding; the other gets 409 without waiting for the embedding | Row-level compare-and-set on the DB clock. The loser's predicate fails after the winner commits. | `concurrentRecoveryOfStaleDocumentHasSingleWinner` |
| Superseded ("zombie") attempt resumes while the new attempt owns the claim | Cannot commit chunks (`INDEXING_SUPERSEDED`). Cannot set `INDEXING_FAILED`; the status stays `INDEXING`. Previous chunks intact. The new attempt then commits normally. | Token check under `FOR UPDATE`, plus fenced `completeIndexing` and `failIndexing` | `supersededAttemptCannotCommitOrOverwriteTheRecoveringAttempt` |

Staleness uses only `CURRENT_TIMESTAMP` from the database, so clock skew between application instances is irrelevant.

## 5. Transaction guarantees

Embedding runs before the write transaction. The write transaction (`REQUIRES_NEW`) contains:

- chunk deletion;
- chunk insertion, embeddings included;
- the fenced `INDEXED` transition;
- the `SUCCEEDED` job completion.

All commit together or not at all. The previous index stays in place until a replacement commits.

| Failure point | Outcome | Test |
|---|---|---|
| Embedding provider error | `INDEXING_FAILED`, job `FAILED`, old chunks kept, retry succeeds | `embeddingFailureCanBeRetriedWithoutLosingExistingChunks` (Phase 13) |
| Chunk insert fails (DB trigger) | Rolled back, old chunks kept, retry succeeds | `indexingRollsBackChunkReplacementAndStatusOnDatabaseFailure` (Phase 13) |
| **`INDEXED` status update fails** | Delete and insert rolled back, old chunks kept, `INDEXING_FAILED`, job `FAILED`, retry succeeds | `failureWhileMarkingDocumentIndexedRollsBackChunkReplacement` (**new**) |
| **Job `SUCCEEDED` update fails** | Whole replacement rolled back, so success is never reported. `INDEXING_FAILED`, job `FAILED`, retry succeeds. | `failureWhileCompletingJobRollsBackChunkReplacement` (**new**) |
| Crash at any point | Either the transaction committed (`INDEXED`), or nothing from it is visible and the document is `INDEXING` and recoverable | Covered by the recovery tests in §4 |

The failure handler itself (`failIndexing`) is now wrapped. If the database rejects the `INDEXING_FAILED` update, the original cause is kept and the secondary error is attached as suppressed. The document stays `INDEXING` and becomes recoverable after the threshold.

---

## 6. Tests executed and exact results

All runs were on 2026-12-05 with every `AZURE*` and `OPENAI*` variable removed from the environment. Each IT class used its own ephemeral `pgvector/pgvector:pg16` Testcontainer.

> **Correction (2026-12-05).** An earlier version of this report said "the
> developer's local database was not touched". That was wrong.
>
> The pre-existing unit test `DevpilotBackendApplicationTests` (a plain
> `@SpringBootTest`) connects to the main datasource,
> `localhost:5433/devpilot`, with Flyway enabled. V12 had already been applied
> there on 2026-12-02 at 14:48:25 by Copilot's Phase 13 build, so these runs
> found nothing to migrate, but they did connect.
>
> See `pre-commit-audit-report.md` §3 and §9.

| Command (from `backend/` unless noted) | Result |
|---|---|
| `./mvnw -B verify` | **`BUILD SUCCESS`** (3 min 22 s). Surefire **148** run / 0 failures / 0 errors / 0 skipped. Failsafe **53** run / 0 / 0 / 0. |
| `./mvnw -B verify -Dtest=__none__ -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=RetrievalEvaluationHarnessIT,KnowledgeIndexingAndRetrievalIT` with script-style `-Devaluation.*` properties (output to a temp dir) | `BUILD SUCCESS`. 12 + 1 passed. 20 output rows. |
| From the repository root: `python -B -m unittest discover -s scripts/tests -p "test_*.py"` | **27 run, OK** |

Integration tests per class, from the full run:

| IT class | Tests | Result |
|---|---:|---|
| `KnowledgeRepositoriesIT` | 17 | ✅ |
| `PgVectorSchemaIT` | 5 | ✅ |
| `DocumentIngestionServiceIT` | 2 | ✅ |
| `JdbcKnowledgeChunkRepositoryIT` | 4 | ✅ |
| `HybridRetrievalIT` | 10 | ✅ |
| `KnowledgeIndexingAndRetrievalIT` (Phase 13 lifecycle) | 12 (6 new) | ✅ Passed in 3 separate runs |
| `KnowledgeEngineEndToEndIT` (Phase 12 E2E) | 2 | ✅ |
| `RetrievalEvaluationHarnessIT` (Phase 11) | 1 | ✅ |
| **Total** | **53** | |

`EmbeddingProbeIT` (`@Tag("azure")`) is excluded by the existing Failsafe `excludedGroups`, as before.

**Intermediate failures, for transparency.** The first runs of the new tests failed because of bugs in my own code, both fixed before the results above:

- My backdating helper set `updated_at` earlier than `created_at`, which `KnowledgeDocument` rejects.
- The harness root-detection problem described in §2.3.

## 7. Remaining limitations

1. **Recovery is lazy.** `GET /documents/{id}` reports `INDEXING` until someone calls `POST /index` after the threshold. There is no background sweeper, by design for the MVP.
2. **The threshold must exceed the worst-case indexing time.** That is up to about 2 M characters, roughly 2,300 chunks, in a single `embedAll` call. If a live attempt outlives the threshold and another request arrives, the live attempt is superseded: its work is wasted and its HTTP call gets 503. The data is never corrupted (§4).
3. **Deactivation during indexing.** Superseding upload calls `deactivate`, which also moves `updated_at`. An in-flight attempt then aborts safely, but its fenced `INDEXING_FAILED` write does not apply, so the inactive document keeps the label `INDEXING`. This is cosmetic only: inactive documents are neither searchable nor indexable.
4. **Indexing jobs are identified by their exact start message.** A dedicated job-type column would be cleaner but requires a migration. It is not needed for correctness, and I did not add one.
5. **`updated_at` doubles as the fencing token.** Any future code that updates an `INDEXING` document's `updated_at` will abort the in-flight attempt. This fails in the safe direction, and it is documented in the repository code.
6. **The harness's default mode reads untracked Phase 11 artifacts** (`run-phase-11/retrieval-evaluation-cases.json`, `corpus-snapshot-v2.json`, `document-candidate-pools-v3.jsonl`, `knowledge/corpus`). They must be committed together with the IT.
7. **Carried over from Phase 12/13, unchanged:**
   - synchronous indexing;
   - no forced re-index;
   - no single HTTP upload → index → ask test against the real database;
   - structural, not semantic, citation validation;
   - pass-through reranker;
   - no human qrels;
   - no live provider timeout test.

## 8. Modified files (Phase 13.1)

**Production code:**

- `backend/src/main/java/ma/ensias/devpilot/knowledge/internal/indexing/DocumentIndexingService.java`: fencing token, stale reclaim, fenced fail and complete, robust failure path.
- `backend/src/main/java/ma/ensias/devpilot/knowledge/internal/persistence/KnowledgeDocumentRepository.java` and `JdbcKnowledgeDocumentRepository.java`: added `claimForIndexing`, `reclaimStaleIndexing`, `completeIndexing` and `failIndexing`; removed the Phase 13 `transitionStatus`, which is superseded and has no other callers.
- `backend/src/main/java/ma/ensias/devpilot/knowledge/internal/persistence/IngestionJobRepository.java` and `JdbcIngestionJobRepository.java`: added `failRunningJobs`.
- `backend/src/main/resources/application.yml`: added `devpilot.knowledge.indexing.stale-after: PT15M`.

**Tests:**

- `backend/src/test/java/ma/ensias/devpilot/knowledge/internal/indexing/KnowledgeIndexingAndRetrievalIT.java`: 6 new tests and helpers.
- `backend/src/test/java/ma/ensias/devpilot/knowledge/internal/rag/evaluation/RetrievalEvaluationHarnessIT.java`: defaults, path resolution and the row-count assertion.

**Documentation:**

- `knowledge/evaluation/phase-13-indexing-lifecycle-report.md`: updated.
- `knowledge/evaluation/phase-13.1-regression-recovery-report.md`: this file.

**Not changed:**

- migrations (V12 untouched; no V13);
- `SecurityConfig`;
- public API DTOs and controllers;
- Agents IA, MCP;
- Golden Sets v1–v4;
- stored evaluation runs.

## 9. Final Git state

| Item | Value |
|---|---|
| Branch | `feature/knowledge-ingestion` |
| HEAD | `abd30bc` (unchanged) |
| Staged changes | none |
| Commits / pushes | none |
| `git status --short` entries | 98 |

The 98 entries are the 93 found at the handover audit, plus:

- 3 tracked files newly modified: `IngestionJobRepository.java`, `JdbcIngestionJobRepository.java`, `application.yml`;
- 2 new untracked reports: the handover report and this report.

The other files changed in 13.1 were already listed as modified or untracked. All pre-existing uncommitted changes were preserved, and no reset, clean or `git add` was run.

## 10. Next step

Priority 2 from the handover plan: one HTTP-level `@SpringBootTest(webEnvironment = RANDOM_PORT)` IT with a fake embedder and fake generator. It should cover:

- upload → status `EXTRACTED`;
- index → `INDEXED`;
- a repeated index;
- a forced failure with 503, then a retry;
- parallel index requests;
- `/ask` with a cited answer;
- out-of-corpus abstention.

Before then, commit Phases 7–13.1 in logical commits, after you confirm V12 and with explicit paths.
