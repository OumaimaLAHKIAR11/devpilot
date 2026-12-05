# DevPilot Knowledge Engine

## Scope and architecture

The Knowledge Engine is an independently callable backend module. It does not
perform incident reasoning on behalf of the AI Agents and does not integrate
with MCP.

| Layer | Main components | Responsibility |
|---|---|---|
| HTTP/API | `KnowledgeIngestionController`, `RagAskController`, API records | Multipart document import and grounded question answering |
| Ingestion | `DocumentIngestionService`, extractor router, `TextCleaner`, `SecretMasker` | Validate file and metadata, extract/clean text, mask recognized secret formats, persist an extracted document and an ingestion job |
| Indexing | `DocumentIndexingService`, `SlidingWindowDocumentChunker`, `DocumentChunkEmbeddingService` | Split extracted text, create chunk metadata, embed batches and atomically replace a document's chunk index |
| Persistence | JDBC repositories, PostgreSQL, pgvector | Store documents, ingestion jobs, chunks, offsets, metadata and embeddings |
| Retrieval | lexical/vector searches, `ReciprocalRankFusion`, `CandidateFusionService`, `CandidateReranker`, `KnowledgeContextBuilder` | Retrieve eligible chunks, fuse ranked candidates, validate reranker provenance and build a bounded context |
| Grounded generation | `RagAnswerService`, `RagPromptBuilder`, `SpringAiGroundedAnswerGenerator`, `CitationValidator` | Build an untrusted-data prompt, parse structured model output, validate citation references and abstain on invalid or insufficient output |

## Pipeline and lifecycle

1. `POST /api/knowledge/documents` accepts a file and metadata. Current
   multipart limits are 10 MB per file and 11 MB per request; the ingestion
   service independently enforces the configured file and extracted-text
   limits.
2. The extractor supports Markdown, text and PDF. Text is UTF-8 decoded;
   PDF extraction is bounded by page count and does not perform OCR. Text is
   normalized and recognized secret patterns are masked before the extracted
   text is stored. The content hash is calculated from original bytes.
3. Import uses the content hash for active duplicate detection and filename
   versioning. A successful import leaves a new document in `EXTRACTED`.
4. `POST /api/knowledge/documents/{documentId}/index` synchronously invokes
   `DocumentIndexingService.index(documentId)`. It chunks text (configured
   size 1,000 characters, 150-character overlap, minimum 100 characters),
   generates batches of up to 32 embeddings, validates dimensions and finite
   values, then atomically replaces chunks and sets `INDEXED` in a transaction.
   Upload and indexing remain separate operations; a successful upload is not
   searchable until indexing succeeds.
5. Lexical retrieval uses PostgreSQL `websearch_to_tsquery('simple', ...)`;
   vector retrieval uses pgvector cosine distance. Both constrain active and
   indexed documents and apply the same technology/language filters.
6. RRF merges candidates by chunk ID with deterministic score ties. The
   configured reranker currently preserves RRF order and candidate identity.
   The context carries the actual document/chunk IDs, source URI, metadata and
   internal citation IDs such as `S1`; its default character budget is 24,000.
7. Grounded generation uses Spring AI ChatClient with `gpt-5-mini`. The system
   prompt explicitly marks retrieved passages as untrusted data. Response JSON
   is strictly parsed, limited to 20,000 characters, and answer text to 12,000.
   Citation IDs and answer markers must resolve to the retrieved context.

### Document indexing lifecycle

The lifecycle is explicit and synchronous:

```text
upload/extraction: RECEIVED → EXTRACTED
indexing:          EXTRACTED → INDEXING → INDEXED
indexing failure:  INDEXING → INDEXING_FAILED
retry:             INDEXING_FAILED → INDEXING → INDEXED
```

Only active documents in `EXTRACTED` or `INDEXING_FAILED` can begin indexing.
An atomic status transition claims the work, so a concurrent request cannot
start a second embedding run; it receives `409 INDEXING_IN_PROGRESS`. A
request for an already `INDEXED` document returns its existing chunk count
without re-embedding or writing duplicate chunks. Forced reindexing of an
`INDEXED` document is not exposed. An unsuccessful attempt records a safe
failure status and ingestion-job result; retrying uses the same extracted
document. Existing chunks are replaced only inside the transaction that also
marks the document indexed and closes the indexing job, so a failed
replacement does not leave a partial index or discard the prior chunks.

`GET /api/knowledge/documents/{documentId}` reports the current document status
and related safe status fields. Indexing runs within the HTTP request and
therefore occupies a server request thread while chunking and embedding run.
There is no queue, background worker, or client polling protocol; deployments
must keep provider and request timeouts suitable for the document limits.
The endpoint's returned status is the completed outcome, while the GET route
can be used to inspect failures and retries.

## HTTP contracts

- `POST /api/knowledge/documents`: multipart `file` and `metadata`; returns
  job/document IDs and import outcome. A successful upload is `EXTRACTED`;
  indexing is a separate call. Invalid files are rejected; unexpected failures
  return a safe error response and job ID.
- `POST /api/knowledge/documents/{documentId}/index`: synchronously indexes an
  eligible document and returns `documentId`, final status, `chunkCount`,
  `alreadyIndexed`, and the indexing `jobId`. Missing documents return 404;
  inactive/ineligible documents and duplicate in-progress requests return 409;
  indexing failures return a safe 503 error with document/job IDs when known.
- `GET /api/knowledge/documents/{documentId}`: returns the document's current
  lifecycle status and safe metadata, or 404 when it does not exist.
- `POST /api/knowledge/ask`: JSON containing nonblank `question` (maximum
  8,000 characters), optional `technology` (30 characters) and `language`
  (10 characters). Returns `answerId`, answer text, backend-resolved citations,
  `abstained`, and an abstention reason. Model and prompt internals are not
  returned.
- `SecurityConfig` requires HTTP Basic authentication for Knowledge API paths.
  The existing controller test verifies unauthenticated ask requests are
  rejected. The security configuration was not changed in Phase 12.

## Configuration and local execution

The production configuration selects Azure OpenAI/OpenAI-compatible Spring AI
with chat model `gpt-5-mini`, embedding model ID `text-embedding-3-small`, and
1536 dimensions. Credentials are environment-variable references; they were
not read or used during Phase 12. The RAG candidate/result limits default to
40/8, prompt character budget to 40,000, context budget to 24,000, and RRF `k`
to 60. Ingestion allows `md`, `markdown`, `txt` and `pdf`, up to 10 MB input,
2,000,000 extracted characters and 200 PDF pages.

Run unit tests:

```powershell
.\backend\mvnw.cmd -f .\backend\pom.xml test
```

Run the deterministic PostgreSQL/pgvector end-to-end integration test:

```powershell
.\backend\mvnw.cmd -f .\backend\pom.xml "-Dtest=__phase12_no_unit_tests__" "-DfailIfNoTests=false" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dit.test=KnowledgeEngineEndToEndIT" "-DskipTests=false" verify
```

This requires Docker for Testcontainers. Embedding and answer generation are
deterministic test doubles; no external provider is contacted. The Phase 11
retrieval harness has its own documented command and supplies the evaluation
properties required by `RetrievalEvaluationHarnessIT`; run it through
`scripts\retrieval-evaluation.py` rather than invoking that IT without its
dataset/snapshot arguments.

Run the indexing lifecycle and service-pipeline integration tests:

```powershell
.\backend\mvnw.cmd -f .\backend\pom.xml "-Dit.test=KnowledgeIndexingAndRetrievalIT,KnowledgeEngineEndToEndIT" verify
```

This also runs the unit-test suite. Testcontainers requires Docker; the tests
use deterministic embedding/answer doubles and do not call an external
provider.

## Known limitations

- The Phase 11 sample has 10 cases and synthetic queries, no validated human
  qrels, and uses `local-token-hash-v1` plus a temporary paragraph index.
  Relevance scores are therefore `NOT_AVAILABLE`, not zero or ground truth.
- The Phase 11 lexical empty-result rate was 1.0. Its queries were generated
  as full natural-language templates (for example, “How can I diagnose
  dependencies in a Maven build?”). With PostgreSQL `simple` text search,
  ordinary query terms are conjunctive and stop words are not removed, so this
  query shape demands all template words from a passage. Direct integration
  tests demonstrate that lexical search does return exact error codes,
  technical identifiers and matching technical phrases. This is a query
  construction/evaluation limitation, not evidence that lexical retrieval
  always returns no results. Search quality still needs validated queries and
  qrels.
- V10 creates an HNSW vector index; no dedicated GIN full-text index exists in
  V10/V11. Lexical search constructs `to_tsvector` at query time and may scan
  chunks as the corpus grows. No schema change was made.
- Vector retrieval returns nearest candidates without an independent minimum
  similarity/evidence threshold. A nonempty context does not prove that the
  passages answer the question.
- Citation validation proves source-ID membership and marker consistency only.
  It does not prove that each generated claim is entailed by a cited passage.
  Contradiction detection and semantic sufficiency remain model instructions,
  not independent validators.
- The configured reranker is a pass-through, not a learned or independently
  evaluated reranker. The local Phase 11 embedding is not the production
  embedding model.
- Secret masking is pattern-based and cannot guarantee removal of all
  credential formats. Extracted source text may be sent to the configured
  external generation/embedding provider in production; assess authorization
  and data handling before using those providers.
- Phase 12 did not exercise a live external provider or establish provider
  timeout behavior. The deterministic end-to-end test covers service
  composition and citation provenance, not semantic answer correctness or the
  live HTTP-to-provider path.

## Proposed future `KnowledgeContext` integration contract

This is a proposal only; it is not implemented and does not call or depend on
AI Agents or MCP. The Knowledge Engine should return evidence and retrieval
state, while diagnostic reasoning remains with the Agents:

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

Before any future agent integration, decide how indexing job/status results
should be exposed to callers, whether an independently calibrated evidence
threshold is required, how provider timeouts/retries are configured, and which
caller-visible retrieval statuses are stable API guarantees. Do not have
Agents treat `evidenceSufficiency` as a semantic truth until an independent
method exists.
