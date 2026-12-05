# Phase 13 — Document indexing lifecycle report

## 1. Executive summary

**Verdict: `READY_FOR_END_TO_END_RAG_VALIDATION`.**

Document upload still extracts and stores a document as `EXTRACTED`; indexing
is now an explicit authenticated HTTP operation. The lifecycle endpoint calls
the existing indexing service, and integration tests verify atomic chunk
replacement, repeat-request idempotence, concurrent-request exclusion,
failure/retry behavior, and retrieval of indexed content. The PostgreSQL
Testcontainers run applied migration V12 successfully. The service-level
end-to-end test also covers controlled upload through indexing, retrieval,
grounded generation with deterministic doubles, and citation provenance.

> **Phase 13.1 update (2026-12-05).** A handover audit found two gaps:
> documents could stay in `INDEXING` forever after a crash, and the default
> `mvn verify` failed on `RetrievalEvaluationHarnessIT`. Both are fixed: see
> [`phase-13.1-regression-recovery-report.md`](phase-13.1-regression-recovery-report.md).
> The sections below are updated where behavior changed, and the complete
> suite now passes: 148 unit tests and 53 integration tests.

The verdict means the documentary indexing lifecycle is ready for the next
end-to-end RAG validation. It does not claim live-provider behavior, semantic
answer validation, or production-scale latency has been validated.

## 2. Initial state

Before this phase, successful upload/extraction persisted a document as
`EXTRACTED`, but no HTTP route invoked `DocumentIndexingService`. Search
queries only considered active, indexed documents, so newly uploaded content
was not searchable until an internal caller explicitly invoked the service.
The model and database constraint had no dedicated `INDEXING` or
`INDEXING_FAILED` states. Existing chunk replacement already used a
transaction; this phase retained that mechanism.

## 3. Architecture and rationale

The lifecycle remains synchronous and explicit:

```text
POST /api/knowledge/documents
  → extract, clean and mask
  → persist as EXTRACTED
POST /api/knowledge/documents/{documentId}/index
  → atomically claim INDEXING
  → chunk and embed using DocumentIndexingService
  → transactionally replace chunks, finish job and set INDEXED
GET /api/knowledge/documents/{documentId}
  → read current status
```

No queue, broker, new dependency, or change to the ingestion endpoint contract
was introduced. A compare-and-set status update prevents two requests from
starting indexing for the same document. The already-existing transaction
boundary for chunk replacement is retained: new chunks, `INDEXED` status, and
successful job completion commit together.

Migration V12 was necessary because the existing database status constraint
did not admit `INDEXING` and `INDEXING_FAILED`. It only updates the allowed
status values; it does not change document or chunk structure.

## 4. Status transitions

| From | To | Trigger / behavior |
|---|---|---|
| `RECEIVED` | `EXTRACTED` | Successful extraction during upload |
| `EXTRACTED` | `INDEXING` | Index endpoint claims an eligible active document |
| `INDEXING` | `INDEXED` | Chunk replacement and job success commit |
| `INDEXING` | `INDEXING_FAILED` | Chunking, embedding, or persistence fails |
| `INDEXING_FAILED` | `INDEXING` | Explicit retry claims the document |
| `INDEXING` (stale) | `INDEXING` (new claim) | *(13.1)* Index request on a claim older than `devpilot.knowledge.indexing.stale-after` (default 15 min). The abandoned job is closed as `FAILED/INDEXING_INTERRUPTED`. |
| `INDEXED` | `INDEXED` | Repeated request returns the current chunk count without re-embedding |

Inactive documents and other states are rejected. A competing request that
observes a fresh `INDEXING` claim receives `409 INDEXING_IN_PROGRESS`.

*(13.1)* Every claim returns a fencing token: the document's `updated_at`,
which advances strictly on each claim. The `INDEXED` and `INDEXING_FAILED`
transitions only apply while the document still carries the attempt's token,
so a superseded attempt can neither commit chunks nor overwrite the outcome of
a newer attempt. There is no forced
reindex operation for `INDEXED` documents. A retry is allowed from
`INDEXING_FAILED` without another upload.

## 5. Endpoints

- `POST /api/knowledge/documents/{documentId}/index` returns the completed
  document ID, status, chunk count, idempotence flag, and indexing job ID.
  Unknown documents return 404; inactive or ineligible documents and
  in-progress duplicates return 409; indexing failures return a safe 503
  response.
- `GET /api/knowledge/documents/{documentId}` returns status, title, active
  flag, and update time, or 404. Extracted document contents are not returned.
- Both routes remain behind the existing `SecurityConfig`; no security
  configuration was changed.

## 6. Idempotence, failures, and retry

The atomic status claim admits only the first concurrent request. A request
after a successful index returns the existing chunk count without running the
embedder again. On a failed attempt, the service records `INDEXING_FAILED`
and closes the ingestion job with a safe error code/message. The HTTP response
does not expose provider details or document content.

Embedding is performed before the replacement transaction. If preparation or
replacement fails, the document is not reported as indexed. Chunk deletion,
insertion, final status update, and successful job completion share one
transaction; a persistence failure rolls back the replacement and preserves
prior chunks. Retrying creates a new indexing job and can replace the prior
index after successful preparation.

Indexing runs inside the HTTP request. This is straightforward for the MVP but
ties request duration to chunking and embedding latency and occupies a server
thread. There is no background job runner or forced reindex endpoint; provider
and HTTP timeouts should be configured consistently with the upload limits.

## 7. Tests and exact results

Executed from the repository root:

```powershell
.\backend\mvnw.cmd -f .\backend\pom.xml "-Dit.test=KnowledgeIndexingAndRetrievalIT,KnowledgeEngineEndToEndIT" verify
```

Result: **`BUILD SUCCESS`**, 1 minute 40 seconds.

| Test group | Result |
|---|---|
| Maven Surefire unit tests, including the 6 lifecycle controller/API tests | 148 run, 0 failures, 0 errors, 0 skipped |
| `KnowledgeIndexingAndRetrievalIT` (PostgreSQL/pgvector) | 6 run, 0 failures, 0 errors, 0 skipped |
| `KnowledgeEngineEndToEndIT` (PostgreSQL/pgvector) | 2 run, 0 failures, 0 errors, 0 skipped |

The indexing integration tests cover successful indexing and retrieval,
already-indexed idempotence, inactive/ineligible states, failure during
embedding, retry, failure during chunk persistence with rollback, and
concurrent requests. The end-to-end service test ingests controlled Markdown,
indexes it, confirms lexical/hybrid retrieval and a persisted citation, and
checks abstention when a metadata filter excludes the document. Controller
tests cover endpoint response fields, HTTP error mapping, status lookup, and
unauthenticated requests. Migration V12 was exercised by the Testcontainers
PostgreSQL run.

Embedding and generation are deterministic test doubles. No Azure OpenAI or
other external provider was called. The end-to-end test composes the services;
the HTTP controller tests use mocked services, so a single test does not send
an upload request through the HTTP layer and then query the real database.

### 7.1 Phase 13.1 re-validation (2026-12-05)

The complete suite was run with `./mvnw -B verify` from `backend/`, with all
Azure/OpenAI variables removed from the environment.

Result: **`BUILD SUCCESS`**, 3 min 22 s.

| Suite | Result |
|---|---|
| Surefire unit tests | 148 run, 0 failures, 0 errors, 0 skipped |
| Failsafe integration tests | 53 run, 0 failures, 0 errors, 0 skipped |
| `KnowledgeIndexingAndRetrievalIT` | 12 run (6 new in 13.1), all passed in 3 consecutive runs |
| `RetrievalEvaluationHarnessIT` | 1 run, passed without any `-D` property |
| Python (`unittest discover -s scripts/tests`) | 27 run, OK |

## 8. Unresolved issues and technical limitations

- ~~No recovery for documents left in `INDEXING` after a crash.~~ Fixed in
  13.1. Recovery happens on demand: the status endpoint keeps reporting
  `INDEXING` until the next index request after the stale-after threshold.
- Indexing is synchronous; slow embedding providers can make the request
  exceed deployment timeouts.
- Forced reindex of an `INDEXED` document is intentionally unavailable.
- A live HTTP-to-PostgreSQL upload/index/retrieval scenario is not covered by
  one test, although the service pipeline and HTTP mappings are separately
  tested.
- No live embedding-provider timeout or outage test was run.
- Retrieval evidence sufficiency and semantic citation entailment remain
  separate RAG limitations documented in the Knowledge Engine guide.

## 9. Files changed for Phase 13

- `backend/src/main/java/ma/ensias/devpilot/knowledge/internal/domain/DocumentStatus.java`
- `backend/src/main/java/ma/ensias/devpilot/knowledge/internal/embedding/DocumentChunkEmbeddingService.java`
- `backend/src/main/java/ma/ensias/devpilot/knowledge/internal/indexing/DocumentIndexingFailedException.java`
- `backend/src/main/java/ma/ensias/devpilot/knowledge/internal/indexing/DocumentIndexingResult.java`
- `backend/src/main/java/ma/ensias/devpilot/knowledge/internal/indexing/DocumentIndexingService.java`
- `backend/src/main/java/ma/ensias/devpilot/knowledge/internal/persistence/JdbcKnowledgeChunkRepository.java`
- `backend/src/main/java/ma/ensias/devpilot/knowledge/internal/persistence/JdbcKnowledgeDocumentRepository.java`
- `backend/src/main/java/ma/ensias/devpilot/knowledge/internal/persistence/KnowledgeChunkRepository.java`
- `backend/src/main/java/ma/ensias/devpilot/knowledge/internal/persistence/KnowledgeDocumentRepository.java`
- `backend/src/main/java/ma/ensias/devpilot/knowledge/api/DocumentIndexingResponse.java`
- `backend/src/main/java/ma/ensias/devpilot/knowledge/api/KnowledgeDocumentStatusResponse.java`
- `backend/src/main/java/ma/ensias/devpilot/knowledge/internal/web/KnowledgeDocumentLifecycleController.java`
- `backend/src/main/resources/db/migration/V12__document_indexing_lifecycle.sql`
- `backend/src/test/java/ma/ensias/devpilot/knowledge/internal/indexing/KnowledgeIndexingAndRetrievalIT.java`
- `backend/src/test/java/ma/ensias/devpilot/knowledge/internal/web/KnowledgeDocumentLifecycleControllerTest.java`
- `knowledge/knowledge-engine.md`
- `knowledge/evaluation/phase-13-indexing-lifecycle-report.md`

Phase 13.1 changed these additional files; the 13.1 report has the details:

- `IngestionJobRepository.java`
- `JdbcIngestionJobRepository.java`
- `backend/src/main/resources/application.yml`
- `RetrievalEvaluationHarnessIT.java`

## 10. Agents IA, MCP, and Git state

No Agents IA or MCP files were changed, and no `KnowledgeContext` integration
was started. The worktree was already dirty with unrelated RAG/evaluation and
other uncommitted files; those changes were preserved. Phase 13 changes remain
uncommitted, no files were staged, and no commit or push was made. Git is
therefore **not clean**; unrelated existing modifications and untracked files
remain in the worktree.
