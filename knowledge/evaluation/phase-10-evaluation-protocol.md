# Phase 10 — Evaluation and reproducibility protocol

## Frozen comparison

Compare four configurations on identical case queries, corpus/index snapshot, filters, top-k, token/context budget, chunker, embedding model, and execution environment:

1. Lexical search only.
2. Vector search only.
3. Hybrid retrieval with RRF.
4. Hybrid retrieval with RRF and reranking.

Record all configuration differences. Freeze the test split before tuning. Development may be used for implementation/debugging; validation selects settings; test is run once for final reporting and must not feed parameter selection. Report per-case results as well as aggregates.

## Harness construction

Implement an evaluation-only runner with four adapters that call the existing lexical, vector, hybrid-RRF and hybrid-RRF-plus-reranker paths without changing production behavior. Feed each adapter the same frozen query, filters, corpus snapshot, top-k and context budget. Save one JSONL result per case/configuration with returned document/passage hashes, ranks, scores, selected context, citations and stage timings; keep model-generated answers in a separate result field so retrieval-only runs do not depend on an LLM.

The metric pass joins result ranks to adjudicated qrels by stable document/passage hash and offsets, not by ephemeral chunk ID alone. Add deterministic unit tests for empty results, duplicate results, missing qrels, fewer-than-k results, tied ranks, unknown citations, and a document whose content hash no longer matches the frozen manifest. Refuse test scoring when the set contains candidate/unassessed records, a repository-group split leak, or a stale corpus snapshot. Keep the runner and outputs under `knowledge/evaluation/`; do not alter production services for benchmark-specific behavior.

## Retrieval metrics

Use the adjudicated qrel grade `0/1/2` and document the unit (unique passage/chunk) consistently:

- **Hit@5:** fraction of queries with at least one grade-1-or-2 result in the first five.
- **Precision@5:** grade-1-or-2 results in the first five divided by five (also report returned-count precision if fewer than five are possible).
- **Recall@5:** grade-1-or-2 relevant passages in the first five divided by all grade-1-or-2 qrels for that query.
- **MRR:** mean reciprocal rank of the first grade-1-or-2 result.
- **nDCG@5:** DCG with gain `2^grade - 1`, normalized by ideal DCG from all adjudicated qrels.
- **Recall under context budget:** qrel recall among passages actually packed into final context, using the same fixed token budget. Report grade-1-or-2 recall and grade-2 direct-evidence recall separately.

Report undefined denominators explicitly; do not silently count queries with no relevant qrels as perfect recall. Keep `CONTRADICTS` and `CONTEXT` labels visible in breakdowns instead of collapsing their meaning.

## Grounded-answer metrics

- **Structural citation validity:** citations refer to IDs actually present in retrieved context.
- **Citation documentary precision:** fraction of cited passages judged relevant to the cited claim/case by human qrels.
- **Claim support:** independently split answers into atomic factual claims and label whether evidence entails/supports each claim. Report supported-claim precision and unsupported-claim rate separately. ID validation alone does not establish entailment.
- **Answer relevance:** human score against the diagnostic question and evidence-bounded expected answer.
- **Abstention exactness:** report precision/recall/F1 for abstaining on adjudicated unanswerable cases; report answerable false abstentions separately. Keep ambiguous cases in a separate table unless a pre-registered policy specifies their treatment.
- **Unsupported answer rate:** answered cases containing at least one material unsupported claim divided by answered cases, with human-reviewed claim labels.

## Performance and reporting

Record end-to-end and per-stage latency, number of candidates, context passage count and size/tokens, context build time, generated token count if exposed by the provider, and estimated inference cost with the price source/date. Report median and p95 latency; state hardware, concurrency, cache state, provider/model, and timeout policy. Do not infer a provider timeout or token cap unless configured and recorded.

For retrieval comparisons, report paired per-query differences and a repository/project-grouped bootstrap confidence interval. With a small number of independent repository groups, label inferential uncertainty and avoid broad population claims. Include counts by family/source/answerability, qrel grades/relations, excluded cases, duplicates, unresolved annotations, and split.

## Experiment manifest

Every run records: Golden Set version and SHA-256; corpus snapshot ID and document hashes; Git SHA; query/case IDs; embedding model and version; chunker/version; database/index settings; filters; lexical/vector/hybrid settings; RRF parameters; reranker/model/version; context budget; LLM/provider/model; prompt version; generation/token/timeout configuration; run date; environment; per-case outputs, ranks, citations, timings and cost.

## Current limitation

The current v2 file is a candidate inventory with no queries, qrels, adjudications, or assigned partitions. This protocol is ready to apply, but no retrieval score produced from those candidates would be a valid benchmark result.
