"""Offline self-test: metric math + full mock pipeline over the 50-case golden set."""
from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path

from . import metrics
from .config import target_config
from .judge import RuleJudge
from .report import write_report
from .run import evaluate, load_cases
from .targets import build_target


class MetricTest(unittest.TestCase):
    def test_recall(self) -> None:
        self.assertEqual(metrics.recall_at_k(["a", "b"], ["b"], 2), 1.0)
        self.assertEqual(metrics.recall_at_k(["a", "b"], ["b"], 1), 0.0)

    def test_mrr(self) -> None:
        self.assertAlmostEqual(metrics.mrr(["a", "b"], ["b"]), 0.5)

    def test_ndcg(self) -> None:
        self.assertAlmostEqual(metrics.ndcg_at_k(["a", "b"], ["b"], 10), 0.6309, places=3)

    def test_percentile(self) -> None:
        self.assertEqual(metrics.percentile([10, 20, 30], 50), 20)


class PipelineTest(unittest.TestCase):
    def test_mock_end_to_end(self) -> None:
        cases = load_cases("all")
        self.assertGreaterEqual(len(cases), 50)
        target = build_target(target_config("mock"))
        result = evaluate(target, RuleJudge(), cases, 10, True)
        self.assertEqual(result["summary"]["total"], len(cases))
        self.assertEqual(result["summary"]["permission_leaks"], 0)
        self.assertGreaterEqual(result["summary"]["recall@5"], 0.6)
        self.assertIn("abstain", result["by_category"])
        result["meta"] = {
            "target": "mock", "base_url": "", "index_version": "mock-lexical",
            "embedder": "lexical-mock", "judge": "rule",
            "finished_at": "selftest",
        }
        with tempfile.TemporaryDirectory() as tmp:
            write_report(Path(tmp), result, None)
            self.assertTrue((Path(tmp) / "report.md").exists())
            payload = json.loads((Path(tmp) / "summary.json").read_text(encoding="utf-8"))
            self.assertEqual(payload["summary"]["permission_cases"], 10)


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    unittest.main(verbosity=2)
