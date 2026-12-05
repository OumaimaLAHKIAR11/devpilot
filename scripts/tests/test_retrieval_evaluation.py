import copy
import importlib.util
import json
import tempfile
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
MODULE_PATH = ROOT / "scripts" / "retrieval-evaluation.py"
SPEC = importlib.util.spec_from_file_location("retrieval_evaluation", MODULE_PATH)
EVALUATION = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(EVALUATION)

# Fabricated records (see fixtures/README.md). Unit tests must not depend on the
# local research data, whose third-party log excerpts are not redistributable.
FIXTURES = Path(__file__).resolve().parent / "fixtures"
SYNTHETIC_V3 = FIXTURES / "golden-set-v3-synthetic.jsonl"
SYNTHETIC_V2 = FIXTURES / "golden-set-v2-synthetic.jsonl"
REAL_V4 = ROOT / "knowledge" / "evaluation" / "golden-set-v4-exploratory.jsonl"


class RetrievalEvaluationTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.sample = EVALUATION.read_jsonl(SYNTHETIC_V3)[0]
        cls.snapshot_id = EVALUATION.read_json(EVALUATION.DEFAULT_SNAPSHOT)["snapshot_id"]

    def test_jsonl_loader_and_schema_validation(self):
        rows = EVALUATION.read_jsonl(SYNTHETIC_V3)
        valid, skipped = EVALUATION.validate_case_rows(
            rows, expected_snapshot_id=self.snapshot_id
        )
        self.assertEqual(len(valid), 3)
        self.assertEqual(skipped, [])

    def test_case_from_another_corpus_snapshot_is_skipped(self):
        valid, skipped = EVALUATION.validate_case_rows(
            [self.sample], expected_snapshot_id="sha256:" + "0" * 64
        )
        self.assertEqual(valid, [])
        self.assertEqual(skipped[0]["reason"], "CORPUS_SNAPSHOT_MISMATCH")

    @unittest.skipUnless(
        REAL_V4.is_file() and EVALUATION.DEFAULT_V2.is_file(),
        "local research data (not in Git) is unavailable",
    )
    def test_local_exploratory_golden_set_is_valid_when_present(self):
        rows = EVALUATION.read_jsonl(REAL_V4)
        valid, skipped = EVALUATION.validate_case_rows(
            rows, expected_snapshot_id=self.snapshot_id
        )
        self.assertEqual(len(valid), 10)
        self.assertEqual(skipped, [])
        v2_by_id = {
            row["case_id"]: row
            for row in EVALUATION.read_jsonl(EVALUATION.DEFAULT_V2)
        }
        for record in valid:
            query, source = EVALUATION.resolve_query(record, v2_by_id)
            self.assertTrue(query.startswith("How can I diagnose "))
            self.assertEqual(source, "SYNTHETIC_FROM_V2_ERROR_CATEGORY")

    def test_invalid_and_duplicate_cases_are_explicitly_skipped(self):
        duplicate = copy.deepcopy(self.sample)
        valid, skipped = EVALUATION.validate_case_rows([
            self.sample,
            {"case_id": "broken"},
            duplicate,
        ])
        self.assertEqual(len(valid), 1)
        self.assertEqual(len(skipped), 2)
        self.assertIn("SCHEMA_INVALID", skipped[0]["reason"])
        self.assertEqual(skipped[1]["reason"], "DUPLICATE_CASE_ID")

    def test_malformed_jsonl_fails_with_line_number(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "malformed.jsonl"
            path.write_text('{"case_id": "ok"}\n{bad json}\n', encoding="utf-8")
            with self.assertRaisesRegex(EVALUATION.EvaluationError, r":2: invalid JSON"):
                EVALUATION.read_jsonl(path)

    def test_missing_query_uses_marked_synthetic_v2_category(self):
        v2_rows = EVALUATION.read_jsonl(SYNTHETIC_V2)
        v2_by_id = {row["case_id"]: row for row in v2_rows}
        query, source = EVALUATION.resolve_query(self.sample, v2_by_id)
        self.assertTrue(query.startswith("How can I diagnose "))
        self.assertIn("build?", query)
        self.assertEqual(source, "SYNTHETIC_FROM_V2_ERROR_CATEGORY")
        self.assertEqual(
            query,
            "How can I diagnose synthetic dependency resolution failure "
            "in a Maven build?",
        )

    def test_synthetic_query_names_the_build_tool_or_falls_back(self):
        records = EVALUATION.read_jsonl(SYNTHETIC_V3)
        v2_by_id = {
            row["case_id"]: row for row in EVALUATION.read_jsonl(SYNTHETIC_V2)
        }
        queries = [
            EVALUATION.resolve_query(record, v2_by_id)[0] for record in records
        ]
        self.assertTrue(queries[0].endswith("in a Maven build?"))
        self.assertTrue(queries[1].endswith("in a Gradle build?"))
        self.assertTrue(queries[2].endswith("in a Java build?"))
        self.assertEqual(
            EVALUATION.resolve_query(self.sample, {}),
            (None, "MISSING_QUERY_AND_SOURCE_CATEGORY"),
        )

    def test_frozen_corpus_snapshot_verifies_all_documents(self):
        snapshot, documents = EVALUATION.corpus_snapshot()
        self.assertEqual(snapshot["document_count"], 10)
        self.assertEqual(len(documents), 10)

    def test_graded_relevance_metrics(self):
        metrics = EVALUATION.per_query_relevance(
            ["direct", "zero", "indirect", "irrelevant"],
            {"direct": 2, "zero": 0, "indirect": 1, "outside": 0},
        )
        self.assertEqual(metrics["hit_at_5"], 1)
        self.assertEqual(metrics["precision_at_5"], 0.4)
        self.assertEqual(metrics["recall_at_5"], 1.0)
        self.assertEqual(metrics["mrr"], 1.0)
        self.assertAlmostEqual(metrics["ndcg_at_5"], 3.5 / (3 + 1 / 1.584962500721156))

    def test_unjudged_cases_have_not_available_relevance_not_zero(self):
        summary = EVALUATION.relevance_summary(
            [{
                "case_id": "case-1",
                "status": "SUCCESS",
                "repetition": 0,
                "candidates": [],
            }],
            {},
        )
        self.assertEqual(summary["status"], "NOT_AVAILABLE")
        self.assertIsNone(summary["metrics"]["hit_at_5"])
        self.assertEqual(summary["eligible_cases"], 0)
        self.assertEqual(summary["excluded_evaluated_cases"], 1)

    def test_top_five_metrics_are_unavailable_when_result_cap_is_smaller(self):
        summary = EVALUATION.relevance_summary(
            [{
                "case_id": "case-1",
                "status": "SUCCESS",
                "repetition": 0,
                "result_limit": 3,
                "candidates": [],
            }],
            {"case-1": {"p-relevant": 2}},
        )
        self.assertEqual(summary["status"], "NOT_AVAILABLE")
        self.assertIsNone(summary["metrics"]["hit_at_5"])
        self.assertIn("below", summary["reason"])
        self.assertEqual(summary["eligible_cases_without_successful_results"], 0)

    def test_qrels_require_human_validation_not_automatic_status(self):
        record = copy.deepcopy(self.sample)
        record["annotation_status"] = "AUTOMATICALLY_VERIFIED"
        record["human_review"]["status"] = "NOT_REVIEWED"
        record["relevant_passages"] = [{
            "passage_id": "p-example",
            "relevance": 2,
            "annotation_status": "AUTOMATICALLY_VERIFIED",
            "human_validation": "NOT_REVIEWED",
        }]
        self.assertIsNone(EVALUATION.validated_qrels(record))

    def test_human_qrels_require_case_and_each_passage_review_evidence(self):
        record = copy.deepcopy(self.sample)
        record["annotation_status"] = "HUMAN_VALIDATED"
        record["human_review"] = {
            "status": "HUMAN_VALIDATED",
            "reviewer_id": "reviewer-real",
            "reviewed_at_utc": "2026-01-01T00:00:00Z",
        }
        record["query"] = {
            "primary": "How do I diagnose this case?",
            "alternative": None,
            "status": "HUMAN_VALIDATED",
            "review_status": "HUMAN_VALIDATED",
        }
        passage_reference = {
            "document_path": "knowledge/corpus/example.md",
            "document_sha256": "a" * 64,
            "start_offset": 0,
            "end_offset": 10,
            "passage_sha256": "b" * 64,
            "text": "valid text",
        }
        record["relevant_passages"] = [{
            "passage_id": "p-example",
            "relevance": 2,
            "annotation_status": "HUMAN_VALIDATED",
            "human_validation": "HUMAN_VALIDATED",
            **passage_reference,
        }]
        self.assertEqual(
            EVALUATION.validated_qrels(
                record, {"p-example": passage_reference}
            ),
            {"p-example": 2},
        )
        record["relevant_passages"][0]["human_validation"] = "NOT_REVIEWED"
        self.assertIsNone(EVALUATION.validated_qrels(
            record, {"p-example": passage_reference}
        ))

    def test_human_qrel_with_unknown_source_reference_is_excluded(self):
        record = copy.deepcopy(self.sample)
        record["annotation_status"] = "HUMAN_VALIDATED"
        record["human_review"] = {
            "status": "HUMAN_VALIDATED",
            "reviewer_id": "reviewer-real",
            "reviewed_at_utc": "2026-01-01T00:00:00Z",
        }
        record["query"] = {
            "primary": "How do I diagnose this case?",
            "alternative": None,
            "status": "HUMAN_VALIDATED",
            "review_status": "HUMAN_VALIDATED",
        }
        record["relevant_passages"] = [{
            "passage_id": "invented",
            "relevance": 2,
            "annotation_status": "HUMAN_VALIDATED",
            "human_validation": "HUMAN_VALIDATED",
        }]
        self.assertIsNone(EVALUATION.validated_qrels(record, {}))

    def test_technical_metrics_cover_empty_errors_duplicates_and_stability(self):
        rows = []
        for strategy in EVALUATION.STRATEGIES:
            rows.extend([
                {
                    "case_id": "case-1",
                    "strategy": strategy,
                    "repetition": 0,
                    "query": "same query",
                    "query_source": "recorded",
                    "result_limit": 5,
                    "status": "SUCCESS",
                    "latency_ms": 4.0,
                    "result_count": 2,
                    "duplicate_count": 1,
                    "candidates": [
                        {"passage_id": "same"},
                        {"passage_id": "same"},
                    ],
                    "reranker_candidate_provenance_valid": True,
                },
                {
                    "case_id": "case-1",
                    "strategy": strategy,
                    "repetition": 1,
                    "query": "same query",
                    "query_source": "recorded",
                    "result_limit": 5,
                    "status": "SUCCESS",
                    "latency_ms": 6.0,
                    "result_count": 0,
                    "duplicate_count": 0,
                    "candidates": [],
                    "reranker_candidate_provenance_valid": True,
                },
                {
                    "case_id": "case-2",
                    "strategy": strategy,
                    "repetition": 0,
                    "query": "other query",
                    "query_source": "recorded",
                    "result_limit": 5,
                    "status": "ERROR",
                    "latency_ms": 1.0,
                    "result_count": 0,
                    "duplicate_count": 0,
                    "candidates": [],
                    "error_type": "SearchError",
                    "error_message": "retriever unavailable",
                },
            ])
        summary = EVALUATION.summarize_strategy(
            "lexical", rows, {}
        )
        self.assertEqual(summary["evaluated_cases"], 2)
        self.assertEqual(summary["error_runs"], 1)
        self.assertEqual(summary["empty_result_rate"], 0.0)
        self.assertEqual(summary["duplicate_passages"], 1)
        self.assertEqual(summary["stable_case_rate"], 0.0)
        self.assertEqual(summary["relevance"]["status"], "NOT_AVAILABLE")

    def test_fairness_requires_same_queries_and_complete_strategy_results(self):
        rows = [
            {
                "case_id": "case-1",
                "strategy": strategy,
                "repetition": 0,
                "query": "same query",
                "query_source": "recorded",
                "result_limit": 5,
                "status": "SUCCESS",
                "reranker_candidate_provenance_valid": True,
            }
            for strategy in EVALUATION.STRATEGIES
        ]
        EVALUATION.validate_result_fairness(rows, EVALUATION.STRATEGIES)
        rows[-1]["query"] = "different query"
        with self.assertRaises(EVALUATION.EvaluationError):
            EVALUATION.validate_result_fairness(rows, EVALUATION.STRATEGIES)

    def test_reranker_provenance_failure_is_rejected(self):
        rows = [{
            "case_id": "case-1",
            "strategy": "hybrid-reranker",
            "repetition": 0,
            "query": "same query",
            "query_source": "recorded",
            "result_limit": 5,
            "status": "SUCCESS",
            "reranker_candidate_provenance_valid": False,
        }]
        with self.assertRaises(EVALUATION.EvaluationError):
            EVALUATION.validate_result_fairness(
                rows, ["hybrid-reranker"]
            )

    def test_output_generation_is_repeatable_for_same_run_object(self):
        run = {
            "run_id": "fixed-run",
            "started_at_utc": "2026-01-01T00:00:00+00:00",
            "dataset": {
                "name": "sample",
                "version": "3.0",
                "record_count": 0,
                "evaluated_case_count": 0,
                "skipped_cases": [],
                "query_sources": {},
                "sha256": "a" * 64,
                "eligible_human_qrel_cases": 0,
                "cases_excluded_no_validated_qrels": 0,
            },
            "corpus": {
                "snapshot_id": "sha256:" + "b" * 64,
                "documents": [],
            },
            "configuration": {
                "strategies": ["lexical"],
                "result_limit": 5,
                "repeats": 2,
                "technology_filter": [],
                "embedding_model": "local-token-hash-v1",
                "candidate_limit": 200,
                "filters": {
                    "active_only": True,
                    "indexed_only": True,
                    "technologies": [],
                    "languages": [],
                },
                "reranker": "pass-through",
                "context_budget": "not applicable",
                "external_provider_calls": 0,
            },
            "environment": {
                "git_revision": None,
                "python": "3.x",
                "platform": "test",
            },
            "results": [],
            "strategy_summaries": [
                EVALUATION.summarize_strategy("lexical", [], {})
            ],
        }
        with tempfile.TemporaryDirectory() as temporary:
            output = Path(temporary)
            EVALUATION.write_artifacts(output, run)
            first = {
                path.name: path.read_bytes()
                for path in output.iterdir()
            }
            EVALUATION.write_artifacts(output, run)
            second = {
                path.name: path.read_bytes()
                for path in output.iterdir()
            }
        self.assertEqual(first, second)
        self.assertIn("NOT_AVAILABLE", first["retrieval-evaluation-report.md"].decode())


if __name__ == "__main__":
    unittest.main()
