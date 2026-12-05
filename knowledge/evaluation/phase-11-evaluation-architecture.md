# Phase 11 — Retrieval evaluation architecture

## Scope and separation

The harness is evaluation-only. A Python CLI validates case JSONL against the
existing v3 schema, verifies the frozen corpus snapshot, selects/derives
queries, invokes a test-scoped Java runner, and calculates metrics. The Java
runner lives under `backend/src/test`; it starts an ephemeral pgvector
PostgreSQL database, loads the frozen documents, and calls the existing
`LexicalChunkSearch`, `VectorChunkSearch`, `CandidateFusionService`, and
`CandidateReranker` interfaces directly. It does not expose a production API
or invoke answer generation.

The four strategies are lexical only, vector only, hybrid RRF, and hybrid RRF
with the currently configured reranker. The production reranker currently
copies the fused RRF score and preserves the same order; it is a pass-through,
not an independent learned reranking model. The runner validates that reranked
IDs are exactly the underlying fused candidate IDs.

## Offline embedding and corpus representation

The test runner uses a deterministic local token-hash embedding implementation
for both index-time passages and query-time vectors. It makes no Azure/OpenAI
or other provider calls. This embedding is not `text-embedding-3-small`; vector
rankings are a local algorithm smoke test and must not be presented as the
production embedding model's semantic retrieval quality.

The frozen Markdown document bytes and hashes are checked against
`corpus-snapshot-v2.json`. The temporary index represents the exhaustive
paragraph pool from `document-candidate-pools-v3.jsonl`, deduplicated by
source path, UTF-8 byte offsets, and passage hash. This keeps stable passage
identity compatible with the candidate pool and qrels, but differs from a
production index's chunking/index state. All four strategies use this exact
same temporary corpus and the same filters, limits, and queries.

## Query and qrel policy

For records with a non-empty primary query, the query is used unchanged and
its recorded status is retained. The current v4 candidates have no generated
query. For those cases only, the harness constructs a transparent template
question from the existing v2 build-tool and source error-category metadata.
These are synthetic diagnostic queries for pipeline/latency exploration, not
human questions or ground truth.

Relevance metrics only include a case whose record and every referenced qrel
are explicitly `HUMAN_VALIDATED`, with a recorded human review identity and
time. `LLM_PROPOSED`, `NEEDS_REVIEW`, and `AUTOMATICALLY_VERIFIED` qrels are
never counted. With the present v4 file, relevance metrics must be
`NOT_AVAILABLE`.

## Outputs and execution

`scripts/retrieval-evaluation.py` writes one JSON result, a CSV summary, a
Markdown report, and the per-strategy raw JSONL in the selected output
directory. A run records dataset/version, snapshot ID, Git revision when
available, query source, strategy/configuration, result limit, filter,
embedding implementation, and per-case errors/timing/results.

The command requires the repository's Maven wrapper and a local Docker
installation for Testcontainers. It uses no persistent developer database
and does not require credentials. Invocation and flags are documented in the
evaluation README after implementation.

## Interpretation limits

The harness measures retrieval execution, result counts, empty/error/duplicate
rates, and repeated-run order stability. Relevance metrics remain unavailable
until human-validated qrels exist. The v4 sample has ten candidate cases,
synthetic queries, no validated qrels, and unqualified incident provenance.
No strategy should be called more accurate based on technical metrics alone.
