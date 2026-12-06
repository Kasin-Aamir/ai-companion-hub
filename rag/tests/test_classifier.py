"""Decision classifier unit tests (no real models needed).

覆盖：质心分类正确性 / need_rag 门（高置信闲聊才跳过）/ 故障降级 /
分类器关闭 / context() 短路不触发检索。
"""
from __future__ import annotations

import sys
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from rag.common import classifier as clf  # noqa: E402
from rag.common.classifier import CentroidClassifier, Decision  # noqa: E402
from rag.retrieval import service  # noqa: E402

DIM = 8


class FakeEmbedder:
    """按桶给确定性向量：chat/knowledge/command 各自聚成一团，其余散点。"""

    def __init__(self) -> None:
        self.calls = 0

    def embed_query(self, text: str) -> list[float]:
        self.calls += 1
        base = [0.0] * DIM
        if any(k in text for k in ("在吗", "你好", "天气", "吃了吗", "晚安", "早安", "开心", "无聊", "干嘛")):
            base[0] = 1.0
        elif any(k in text for k in ("部署", "端口", "知识库", "延迟", "训练", "向量", "报错")):
            base[1] = 1.0
        elif any(k in text for k in ("许愿", "戳", "回忆杀", "运势", "吃什么")):
            base[2] = 1.0
        else:
            # 散点：每个字哈希到不同维度，与三个质心都不接近
            for i, ch in enumerate(text[:DIM]):
                base[i % DIM] += (ord(ch) % 7) / 10.0
        norm = sum(x * x for x in base) ** 0.5 or 1.0
        return [x / norm for x in base]


class FakeBrokenEmbedder:
    def embed_query(self, text: str) -> list[float]:
        raise RuntimeError("embedder boom")


class ClassifierTest(unittest.TestCase):
    def setUp(self) -> None:
        self.fake = FakeEmbedder()
        self.clf = CentroidClassifier(self.fake, clf.TOPIC_EXAMPLES, chat_threshold=0.55)

    def test_centroid_init_and_chat_gate(self) -> None:
        d = self.clf.classify("在吗")
        self.assertEqual(d.topic, "chat")
        self.assertGreaterEqual(d.confidence, 0.55)
        self.assertFalse(d.need_rag)  # 高置信闲聊 → 跳过检索
        self.assertEqual(d.source, "centroid")

    def test_knowledge_keeps_rag(self) -> None:
        d = self.clf.classify("生图用哪个端口？")
        self.assertEqual(d.topic, "knowledge")
        self.assertTrue(d.need_rag)

    def test_command_keeps_rag(self) -> None:
        d = self.clf.classify("许愿今天发财")
        self.assertEqual(d.topic, "command")
        self.assertTrue(d.need_rag)  # 指令类绝不跳过检索（bot 路由另说）

    def test_threshold_gates_chat_skip(self) -> None:
        # 阈值调高到 0.99：同样一句「在吗」（余弦 1.0）仍过 → 跳过检索
        strict = CentroidClassifier(self.fake, clf.TOPIC_EXAMPLES, chat_threshold=0.99)
        self.assertFalse(strict.classify("在吗").need_rag)
        # 阈值 1.0-ε 都过不了时（散点文本）→ 按 other 处理 → 需要检索
        borderline = CentroidClassifier(self.fake, clf.TOPIC_EXAMPLES, chat_threshold=1.01)
        d = borderline.classify("在吗")
        self.assertTrue(d.need_rag)  # 余弦 1.0 < 1.01 → 保守起见不跳过

    def test_failure_degrades_to_default_retrieval(self) -> None:
        broken = CentroidClassifier(FakeBrokenEmbedder(), clf.TOPIC_EXAMPLES, chat_threshold=0.55)
        d = broken.classify("在吗")
        self.assertTrue(d.need_rag)  # 死命令：分类器挂了永远按需要检索
        self.assertEqual(d.source, "degraded")

    def test_disabled_returns_default(self) -> None:
        from types import SimpleNamespace
        with mock.patch.object(clf, "settings", SimpleNamespace(classifier_enabled=False)):
            d = clf.classify_query("在吗")
        self.assertTrue(d.need_rag)
        self.assertEqual(d.source, "disabled")


class ContextGateTest(unittest.TestCase):
    def test_chat_query_skips_search(self) -> None:
        decision = Decision(need_rag=False, topic="chat", confidence=0.9, source="centroid")
        with mock.patch.object(service.clf_mod, "classify_query", return_value=decision), \
             mock.patch.object(service, "search", side_effect=AssertionError("search must not run")):
            out = service.context("在吗")
        self.assertEqual(out["context"], "")
        self.assertEqual(out["chars"], 0)
        self.assertFalse(out["decision"]["need_rag"])
        self.assertEqual(out["decision"]["topic"], "chat")

    def test_knowledge_query_runs_search(self) -> None:
        decision = Decision(need_rag=True, topic="knowledge", confidence=0.7, source="centroid")
        fake_found = {"results": [], "index_version": 1, "trace_id": "t", "took_ms": 5, "recall_mode": "both"}
        with mock.patch.object(service.clf_mod, "classify_query", return_value=decision), \
             mock.patch.object(service, "search", return_value=fake_found):
            out = service.context("生图用哪个端口？")
        self.assertEqual(out["context"], "")
        self.assertTrue(out["decision"]["need_rag"])


if __name__ == "__main__":
    unittest.main()
