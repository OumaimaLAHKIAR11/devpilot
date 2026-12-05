import importlib.util
import json
import hashlib
import os
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest import mock


ROOT = Path(__file__).resolve().parents[2]
MODULE_PATH = ROOT / "scripts" / "golden-set-llm-assist.py"
SPEC = importlib.util.spec_from_file_location("golden_set_llm_assist", MODULE_PATH)
WORKFLOW = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(WORKFLOW)
MAPPER_PATH = ROOT / "scripts" / "map-retrieval-results-to-pool.py"
MAPPER_SPEC = importlib.util.spec_from_file_location("retrieval_pool_mapper", MAPPER_PATH)
MAPPER = importlib.util.module_from_spec(MAPPER_SPEC)
MAPPER_SPEC.loader.exec_module(MAPPER)
MINI_PATH = ROOT / "scripts" / "prepare-mini-golden-set-v4.py"
MINI_SPEC = importlib.util.spec_from_file_location("prepare_mini_golden_set_v4", MINI_PATH)
MINI = importlib.util.module_from_spec(MINI_SPEC)
MINI_SPEC.loader.exec_module(MINI)


class FakeProvider:
    def __init__(self, response):
        self.response = response
        self.calls = []

    def complete_json(self, system_prompt, user_payload, max_tokens=2000):
        self.calls.append((system_prompt, user_payload, max_tokens))
        return self.response


class GoldenSetWorkflowTest(unittest.TestCase):
    def setUp(self):
        self.document = b"# Example\n\nThe compiler cannot find symbol Widget.\n"
        self.start = self.document.index(b"The compiler")
        self.end = len(self.document) - 1
        self.entry = {
            "path": "knowledge/corpus/example.md",
            "title": "Example",
            "version": "1",
            "sha256": WORKFLOW.sha256_bytes(self.document),
        }

    def test_mini_sample_balances_maven_and_gradle_with_distinct_categories_per_tool(self):
        records = []
        categories = {}
        for tool in ("Maven", "Gradle"):
            for index in range(6):
                case_id = f"{tool.lower()}-{index}"
                categories[case_id] = f"category-{index}"
                records.append({
                    "case_id": case_id,
                    "technical_context": {
                        "tools": [{"name": tool}],
                    },
                })
        selected = MINI.select_cases(records, categories)
        self.assertEqual(len(selected), 10)
        selected_tools = [MINI.build_tool(record) for record in selected]
        self.assertEqual(selected_tools.count("Maven"), 5)
        self.assertEqual(selected_tools.count("Gradle"), 5)
        for tool in ("Maven", "Gradle"):
            tool_categories = [
                categories[record["case_id"]]
                for record in selected
                if MINI.build_tool(record) == tool
            ]
            self.assertEqual(len(tool_categories), len(set(tool_categories)))

    def test_mini_sample_refuses_more_than_ten_candidates(self):
        with self.assertRaises(ValueError):
            MINI.select_cases([], {}, limit=11)

    def test_passage_hash_uses_exact_utf8_source_offsets(self):
        passage = WORKFLOW.make_passage(
            "case-01",
            self.entry["path"],
            self.entry,
            self.document,
            self.start,
            self.end,
            "The compiler cannot find symbol Widget.",
            "independent_corpus_scan",
        )
        self.assertEqual(
            passage["passage_sha256"],
            WORKFLOW.sha256_bytes(self.document[self.start:self.end]),
        )
        self.assertEqual(passage["start_offset"], self.start)

    def test_incident_llm_cannot_promote_log_only_cause_to_confirmed(self):
        answer = {
            "observed_symptom": "Missing symbol",
            "error_type": "Compilation",
            "technical_explanation": "A type is unresolved",
            "probable_root_cause": "Dependency may be missing",
            "alternative_root_causes": ["Source may not be on the classpath"],
            "relevant_technologies": ["Java"],
            "required_diagnostic_evidence": ["Inspect the build classpath"],
            "suggested_query": "Why can the Java compiler not resolve Widget?",
            "alternative_query": None,
            "confidence": 0.5,
            "answerability_hypothesis": "UNKNOWN",
            "root_cause_certainty": "CONFIRMED",
            "evidence_quotes": ["cannot find symbol Widget"],
        }
        normalized = WORKFLOW.validate_incident_analysis(
            answer,
            "error: cannot find symbol Widget",
        )
        self.assertEqual(normalized["root_cause_certainty"], "NEEDS_INDEPENDENT_EVIDENCE")

    def test_rejects_model_invented_log_quote(self):
        answer = {
            "observed_symptom": None,
            "error_type": None,
            "technical_explanation": None,
            "probable_root_cause": None,
            "alternative_root_causes": [],
            "relevant_technologies": [],
            "required_diagnostic_evidence": [],
            "suggested_query": None,
            "alternative_query": None,
            "confidence": 0.0,
            "answerability_hypothesis": "UNKNOWN",
            "root_cause_certainty": "UNKNOWN",
            "evidence_quotes": ["not in supplied excerpt"],
        }
        with self.assertRaises(WORKFLOW.WorkflowError):
            WORKFLOW.validate_incident_analysis(answer, "build failed")

    def test_qrel_unknown_passage_is_rejected_and_marked_for_review(self):
        passage = WORKFLOW.make_passage(
            "case-01",
            self.entry["path"],
            self.entry,
            self.document,
            self.start,
            self.end,
            "The compiler cannot find symbol Widget.",
            "independent_corpus_scan",
        )
        pool = {
            "case_id": "case-01",
            "passages": [passage],
            "uncovered_methods": ["lexical", "vector", "hybrid"],
        }
        records = [{"case_id": "case-01"}]
        analyses = [{
            "case_id": "case-01",
            "analysis": {
                "suggested_query": "Why cannot Java resolve Widget?",
                "answerability_hypothesis": "UNKNOWN",
            },
        }]
        provider = FakeProvider({
            "annotations": [{
                "passage_id": "invented",
                "relevance": 2,
                "relation": "SUPPORTS",
                "justification": "It supports an unknown passage.",
                "confidence": 0.7,
            }],
        })

        proposals = WORKFLOW.annotate_qrels(
            records, [pool], analyses, provider, "test-model"
        )
        self.assertEqual(proposals[0]["proposal_status"], "NEEDS_REVIEW")
        self.assertEqual(proposals[0]["invalid_annotations"], ["unknown_passage_id", "incomplete_passage_coverage"])
        self.assertEqual(proposals[0]["passages"], [])

    def test_known_secrets_are_screened(self):
        self.assertTrue(WORKFLOW.scan_known_secrets("ghp_" + "A" * 24))
        self.assertEqual(WORKFLOW.scan_known_secrets("ordinary Java build error"), [])

    def test_external_provider_is_opt_in(self):
        args = SimpleNamespace(allow_external_provider=False)
        with self.assertRaises(WORKFLOW.WorkflowError):
            WORKFLOW.build_provider(args)

    def test_no_provider_endpoint_is_hardcoded(self):
        self.assertEqual(WORKFLOW.DEFAULT_BASE_URL, "")
        args = SimpleNamespace(
            allow_external_provider=True, base_url="  ", model="test-model"
        )
        with mock.patch.dict(os.environ, {"AZURE_OPENAI_API_KEY": "test-key"}):
            with self.assertRaisesRegex(WORKFLOW.WorkflowError, "AZURE_OPENAI_BASE_URL"):
                WORKFLOW.build_provider(args)

    def test_configured_provider_endpoint_is_used_without_network_call(self):
        args = SimpleNamespace(
            allow_external_provider=True,
            base_url="https://provider.example.invalid/openai/v1/",
            model="test-model",
        )
        with mock.patch.dict(os.environ, {"AZURE_OPENAI_API_KEY": "test-key"}):
            provider = WORKFLOW.build_provider(args)
        self.assertEqual(provider.base_url, "https://provider.example.invalid/openai/v1")
        self.assertEqual(provider.model, "test-model")

    def test_llm_qrel_stays_proposed_after_structural_checks(self):
        passage = WORKFLOW.make_passage(
            "case-01",
            self.entry["path"],
            self.entry,
            self.document,
            self.start,
            self.end,
            "The compiler cannot find symbol Widget.",
            "independent_corpus_scan",
        )
        pool = {
            "case_id": "case-01",
            "passages": [passage],
            "uncovered_methods": ["lexical", "vector", "hybrid"],
        }
        analysis = {
            "case_id": "case-01",
            "analysis": {
                "suggested_query": "Why cannot Java resolve Widget?",
                "answerability_hypothesis": "UNKNOWN",
            },
        }
        provider = FakeProvider({
            "annotations": [{
                "passage_id": passage["passage_id"],
                "relevance": 1,
                "relation": "CONTEXT",
                "justification": "It gives context about unresolved Java symbols.",
                "confidence": 0.6,
            }],
        })
        proposal = WORKFLOW.annotate_qrels(
            [{"case_id": "case-01"}], [pool], [analysis], provider, "test-model"
        )[0]
        self.assertEqual(proposal["proposal_status"], "LLM_PROPOSED")
        self.assertEqual(proposal["passages"][0]["annotation_status"], "LLM_PROPOSED")
        self.assertEqual(proposal["passages"][0]["human_validation"], "NOT_REVIEWED")

    def test_passage_references_fail_after_document_changes(self):
        passage = WORKFLOW.make_passage(
            "case-01",
            self.entry["path"],
            self.entry,
            self.document,
            self.start,
            self.end,
            "The compiler cannot find symbol Widget.",
            "independent_corpus_scan",
        )
        snapshot = {
            "snapshot_id": "sha256:" + "0" * 64,
            "document_count": 1,
            "documents": [self.entry],
        }
        original_documents = WORKFLOW.corpus_documents
        try:
            WORKFLOW.corpus_documents = lambda _: {
                self.entry["path"]: (
                    self.entry,
                    self.document.replace(b"Widget", b"WidgetX"),
                )
            }
            errors = WORKFLOW.verify_passages(
                [{"case_id": "case-01", "passages": [passage]}],
                snapshot,
            )
        finally:
            WORKFLOW.corpus_documents = original_documents
        self.assertTrue(any("hash mismatch" in error or "text mismatch" in error for error in errors))

    def test_mapper_derives_exact_corpus_offsets(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            path = root / "knowledge" / "corpus" / "example.md"
            path.parent.mkdir(parents=True)
            path.write_bytes(self.document)
            relative = "knowledge/corpus/example.md"
            snapshot = {
                "documents": [{
                    "path": relative,
                    "sha256": hashlib.sha256(self.document).hexdigest(),
                }],
            }
            rows = [{
                "case_id": "case-01",
                "method": "hybrid",
                "document_path": relative,
                "text": "The compiler cannot find symbol Widget.",
                "rank": 1,
                "score": 0.9,
            }]
            mapped = MAPPER.map_results(rows, snapshot, root)
            self.assertEqual(mapped[0]["start_offset"], self.start)
            self.assertEqual(mapped[0]["end_offset"], self.end)

    def test_mapper_rejects_retrieved_text_not_in_frozen_corpus(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            path = root / "knowledge" / "corpus" / "example.md"
            path.parent.mkdir(parents=True)
            path.write_bytes(self.document)
            relative = "knowledge/corpus/example.md"
            snapshot = {
                "documents": [{
                    "path": relative,
                    "sha256": hashlib.sha256(self.document).hexdigest(),
                }],
            }
            rows = [{
                "case_id": "case-01",
                "method": "hybrid",
                "document_path": relative,
                "text": "Invented passage",
                "rank": 1,
                "score": 0.9,
            }]
            with self.assertRaises(ValueError):
                MAPPER.map_results(rows, snapshot, root)


if __name__ == "__main__":
    unittest.main()
