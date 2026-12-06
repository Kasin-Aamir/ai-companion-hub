"""Hybrid retrieval + rerank unit tests (sqlite-backed, no real models needed)."""
from __future__ import annotations

import sys
import time
import unittest
from concurrent.futures import wait
from contextlib import contextmanager
from dataclasses import replace
from pathlib import Path
from types import SimpleNamespace
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from sqlalchemy import create_engine  # noqa: E402
from sqlalchemy.orm import sessionmaker  # noqa: E402

from rag.common import models  # noqa: E402
from rag.common import rerank as rerank_mod  # noqa: E402
from rag.common.config import Settings  # noqa: E402
from rag.common.rerank import build_reranker  # noqa: E402
from rag.retrieval import fts, service  # noqa: E402


def _vec_hit(chunk_id: str, score: float, text: str) -> SimpleNamespace:
    return SimpleNamespace(payload={
        "chunk_id": chunk_id, "doc_id": "doc-001", "doc_version": 1,
        "title": "文档", "text": text, "tenant": "public",
    }, score=score)


def _fts_row(chunk_id: str, text: str = "片段") -> dict:
    return {"chunk_id": chunk_id, "doc_id": "doc-001", "version": 1,
            "title": "文档", "tenant": "public", "text": text}


class FuseRrfTest(unittest.TestCase):
    def test_dual_hit_floats_to_top(self):
        vector_items = [{"chunk_id": "a", "score": 0.9}, {"chunk_id": "b", "score": 0.8}]
        fused = service.fuse_rrf(vector_items, [_fts_row("b"), _fts_row("c")], rrf_k=60)
        self.assertEqual([it["chunk_id"] for it in fused], ["b", "a", "c"])
        paths = {it["chunk_id"]: it["retrieval_path"] for it in fused}
        self.assertEqual(paths["a"], "vector")
        self.assertEqual(paths["b"], "hybrid-rrf")
        self.assertEqual(paths["c"], "fts")
        # 双命中 b = 向量第2名 1/62 + FTS 第1名 1/61，压过向量第一名 a = 1/61
        self.assertAlmostEqual(fused[0]["rrf"], 1 / 61 + 1 / 62, places=6)
        self.assertAlmostEqual(fused[1]["rrf"], 1 / 61, places=6)
        self.assertAlmostEqual(fused[2]["rrf"], 1 / 62, places=6)

    def test_vector_rank_beats_fts_rank_on_tie(self):
        fused = service.fuse_rrf([{"chunk_id": "a", "score": 0.9}], [_fts_row("x")])
        self.assertEqual([it["chunk_id"] for it in fused], ["a", "x"])

    def test_fts_only_item_carries_row_fields(self):
        fused = service.fuse_rrf([], [_fts_row("c3", "正文内容")])
        self.assertEqual(fused[0]["text"], "正文内容")
        self.assertEqual(fused[0]["doc_version"], 1)
        self.assertIsNone(fused[0]["vector_score"])


class CleanBooleanQueryTest(unittest.TestCase):
    def test_strips_operators(self):
        self.assertEqual(fts.clean_boolean_query('c++ OR "大模型" -排除'), "c 大模型 排除")
        self.assertEqual(fts.clean_boolean_query("   "), "")
        self.assertEqual(fts.clean_boolean_query("+-*"), "")

    def test_plain_query_untouched(self):
        self.assertEqual(fts.clean_boolean_query("许愿墙 字数限制"), "许愿墙 字数限制")


class HybridSearchTest(unittest.TestCase):
    """端到端（除模型外）：mock 向量路 + FTS 路 + 重排，锁 fusion/rerank/gate 语义。"""

    def setUp(self) -> None:
        self.engine = create_engine(
            "sqlite:///:memory:", future=True, connect_args={"check_same_thread": False}
        )
        models.Base.metadata.create_all(self.engine)
        self.Session = sessionmaker(bind=self.engine, expire_on_commit=False, future=True)

        @contextmanager
        def scope():
            s = self.Session()
            try:
                yield s
                s.commit()
            except Exception:
                s.rollback()
                raise
            finally:
                s.close()

        self.settings = Settings(
            db_url="sqlite://", min_score=0.1, lexical_min=0.0, default_top_k=10,
            recall_vector_k=5, recall_fts_k=3, rrf_k=60, rerank_provider="none",
        )
        embedder_stub = SimpleNamespace(embed_query=lambda text: [0.1, 0.2, 0.3])
        vector_hits = [_vec_hit("a", 0.9, "许愿内容"), _vec_hit("b", 0.8, "另一段"),
                       _vec_hit("weak", 0.05, "太弱")]  # score < min_score → gate 掉
        fts_rows = [_fts_row("b", "另一段"), _fts_row("c", "词面命中的片段")]

        p_settings = mock.patch.object(service, "settings", self.settings)
        p_embedder = mock.patch.object(service, "embedder", lambda: embedder_stub)
        p_ensure = mock.patch.object(service.vector, "ensure_collection", lambda *a: None)
        p_vsearch = mock.patch.object(
            service.vector, "search",
            lambda settings, vec, top_k, tenant: vector_hits if top_k >= 3 else vector_hits[:top_k])
        p_fts = mock.patch.object(fts, "search", lambda settings, q, tenant, limit: fts_rows[:limit])
        p_scope = mock.patch("rag.common.db.session_scope", scope)
        for p in (p_settings, p_embedder, p_ensure, p_vsearch, p_fts, p_scope):
            p.start()
        self._patches = (p_settings, p_embedder, p_ensure, p_vsearch, p_fts, p_scope)

    def tearDown(self) -> None:
        for p in self._patches:
            p.stop()
        service._RERANKER = None
        service._RERANKER_READY = False
        # 超时用例会在后台留下未取结果的 future，等它跑完再清掉，避免污染后续用例
        if service._RERANK_INFLIGHT is not None:
            wait([service._RERANK_INFLIGHT], timeout=3)  # 不用 result()，失败的 future 会把异常再抛一次
            service._RERANK_INFLIGHT = None
        self.engine.dispose()

    def test_hybrid_order_and_paths_without_rerank(self):
        data = service.search("许愿")
        self.assertEqual([it["chunk_id"] for it in data["results"]], ["b", "a", "c"])
        self.assertEqual(data["results"][0]["retrieval_path"], "hybrid-rrf")
        # gate 生效：weak（score 0.05 < min_score 0.1）不进任何一路
        self.assertNotIn("weak", [it["chunk_id"] for it in data["results"]])
        # FTS-only 的对外 score 退化为 RRF 分
        self.assertEqual(data["results"][2]["score"], round(1 / 62, 6))

    def test_rerank_reorders_and_annotates(self):
        class FakeReranker:
            name = "fake"
            # 按内容给分（与位置无关）：把 RRF 的第三名 c 顶到第一
            WANT = {"词面命中的片段": 0.99, "另一段": 0.5, "许愿内容": 0.1}

            @classmethod
            def score(cls, query, texts):
                return [cls.WANT.get(t, 0.0) for t in texts]

        local_settings = replace(self.settings, rerank_provider="local")
        with mock.patch.object(service, "_RERANKER", FakeReranker()), \
             mock.patch.object(service, "_RERANKER_READY", True), \
             mock.patch.object(service, "settings", local_settings):
            data = service.search("许愿")
        self.assertEqual([it["chunk_id"] for it in data["results"]], ["c", "b", "a"])
        for it in data["results"]:
            self.assertIn("rerank_score", it)
            self.assertTrue(it["retrieval_path"].endswith("+rerank"))

    def test_rerank_failure_keeps_rrf_order(self):
        class BoomReranker:
            name = "boom"

            @staticmethod
            def score(query, texts):
                raise RuntimeError("model exploded")

        local_settings = replace(self.settings, rerank_provider="local")
        with mock.patch.object(service, "_RERANKER", BoomReranker()), \
             mock.patch.object(service, "_RERANKER_READY", True), \
             mock.patch.object(service, "settings", local_settings):
            data = service.search("许愿")
        self.assertEqual([it["chunk_id"] for it in data["results"]], ["b", "a", "c"])
        self.assertNotIn("rerank_score", data["results"][0])

    def test_rerank_timeout_keeps_rrf_order_and_returns_fast(self):
        """重排超时只能拖到预算，不能拖过 bot 的 2500ms 硬超时。"""
        class SlowReranker:
            name = "slow"

            @staticmethod
            def score(query, texts):
                time.sleep(0.5)
                return [0.99] * len(texts)

        budget = replace(self.settings, rerank_provider="local", rerank_timeout_ms=20)
        with mock.patch.object(service, "_RERANKER", SlowReranker()), \
             mock.patch.object(service, "_RERANKER_READY", True), \
             mock.patch.object(service, "settings", budget):
            started = time.perf_counter()
            data = service.search("许愿")
            elapsed = time.perf_counter() - started
        self.assertLess(elapsed, 0.3)          # 预算 20ms，远小于重排实际的 500ms
        self.assertEqual([it["chunk_id"] for it in data["results"]], ["b", "a", "c"])
        self.assertNotIn("rerank_score", data["results"][0])

    def test_rerank_inflight_is_skipped_not_queued(self):
        """超时的重排还在后台跑时，后续请求直接跳过重排，不排队堆积。"""
        calls: list[int] = []

        class SlowReranker:
            name = "slow"

            @staticmethod
            def score(query, texts):
                calls.append(1)
                time.sleep(0.4)
                return [0.5] * len(texts)

        budget = replace(self.settings, rerank_provider="local", rerank_timeout_ms=20)
        with mock.patch.object(service, "_RERANKER", SlowReranker()), \
             mock.patch.object(service, "_RERANKER_READY", True), \
             mock.patch.object(service, "settings", budget):
            service.search("许愿")
            service.search("再问一次")
        self.assertEqual(len(calls), 1)

    def test_recall_mode_vector_skips_fts(self):
        with mock.patch.object(fts, "search") as spy_fts:
            data = service.search("许愿", recall_mode="vector")
        spy_fts.assert_not_called()
        self.assertEqual(data["recall_mode"], "vector")
        self.assertTrue(all(it["retrieval_path"].startswith("vector")
                            for it in data["results"]))

    def test_recall_mode_fts_skips_vector(self):
        with mock.patch.object(service.vector, "search") as spy_vec:
            data = service.search("许愿", recall_mode="fts")
        spy_vec.assert_not_called()
        self.assertEqual(data["recall_mode"], "fts")
        self.assertTrue(all(it["retrieval_path"].startswith("fts")
                            for it in data["results"]))

    def test_recall_mode_both_keeps_hybrid(self):
        data = service.search("许愿")
        self.assertEqual(data["recall_mode"], "both")
        self.assertTrue(any(it["retrieval_path"].startswith("hybrid")
                            for it in data["results"]))

    def test_recall_mode_rejects_bad_value(self):
        with self.assertRaises(ValueError):
            service.search("许愿", recall_mode="bogus")

    def test_recall_is_wider_than_top_k(self):
        seen: list[int] = []

        def spy_search(settings, vec, top_k, tenant):
            seen.append(top_k)
            return [_vec_hit("a", 0.9, "许愿内容")]

        with mock.patch.object(service.vector, "search", spy_search):
            service.search("许愿", top_k=2)
        # recall 至少 recall_vector_k(5)，不是 top_k(2)——候选集加大的意义所在
        self.assertEqual(seen, [5])


class FtsSqliteDegradeTest(unittest.TestCase):
    """sqlite 没有 MATCH...AGAINST → 捕获后按空结果处理，混合检索退化回向量单路。"""

    def test_degrades_to_empty_on_sqlite(self):
        engine = create_engine("sqlite:///:memory:", future=True)
        models.Base.metadata.create_all(engine)
        Session = sessionmaker(bind=engine, expire_on_commit=False, future=True)

        @contextmanager
        def scope():
            s = Session()
            try:
                yield s
                s.commit()
            finally:
                s.close()

        with mock.patch("rag.common.db.session_scope", scope):
            rows = fts.search(Settings(db_url="sqlite://"), "许愿墙", "public", 5)
        self.assertEqual(rows, [])
        engine.dispose()


class BuildRerankerTest(unittest.TestCase):
    def test_none_provider_returns_none(self):
        self.assertIsNone(build_reranker(Settings(rerank_provider="none")))

    def test_local_provider_missing_model_degrades(self):
        # 模型目录不存在 → 降级 None + error 日志，绝不 raise
        self.assertIsNone(build_reranker(Settings(
            rerank_provider="local", rerank_model_path="data/models/__no_such_model__")))

    def test_api_provider_builds_client(self):
        rk = build_reranker(Settings(
            rerank_provider="api", rerank_api_url="https://api.siliconflow.cn/v1/rerank",
            rerank_api_model="BAAI/bge-reranker-v2-m3", rerank_api_key="sk-test"))
        self.assertIsInstance(rk, rerank_mod.ApiReranker)

    def test_api_provider_missing_key_degrades(self):
        self.assertIsNone(build_reranker(Settings(
            rerank_provider="api", rerank_api_url="https://x/v1/rerank",
            rerank_api_model="m", rerank_api_key="")))


class ApiRerankerTest(unittest.TestCase):
    """两种协议的请求体与返回解析（不触网）。"""

    @staticmethod
    def _fake_post(store, payload):
        class FakeResp:
            def raise_for_status(self):
                return None

            def json(self):
                return payload

        def post(url, json=None, headers=None, timeout=None):
            store["url"] = url
            store["json"] = json
            store["headers"] = headers
            store["timeout"] = timeout
            return FakeResp()

        return post

    def test_siliconflow_style(self):
        store = {}
        payload = {"results": [{"index": 1, "relevance_score": 0.9}, {"index": 0, "relevance_score": 0.2}]}
        with mock.patch("httpx.post", self._fake_post(store, payload)):
            rk = rerank_mod.ApiReranker("https://api.siliconflow.cn/v1/rerank", "BAAI/bge-reranker-v2-m3", "sk-x")
            scores = rk.score("端口", ["甲", "乙"])
        self.assertEqual(scores, [0.2, 0.9])          # 按 index 回填到输入顺序
        self.assertEqual(store["json"]["query"], "端口")
        self.assertEqual(store["json"]["documents"], ["甲", "乙"])
        self.assertIn("Bearer sk-x", store["headers"]["Authorization"])

    def test_bailian_style(self):
        store = {}
        payload = {"output": {"results": [{"index": 0, "relevance_score": 0.75},
                                          {"index": 1, "relevance_score": 0.11}]}}
        with mock.patch("httpx.post", self._fake_post(store, payload)):
            rk = rerank_mod.ApiReranker("https://dashscope.aliyuncs.com/api/v1/services/rerank/text-rerank/text-rerank",
                                        "qwen3-rerank", "sk-y", style="bailian")
            scores = rk.score("端口", ["甲", "乙"])
        self.assertEqual(scores, [0.75, 0.11])
        self.assertEqual(store["json"]["input"]["query"], "端口")
        self.assertEqual(store["json"]["parameters"]["top_n"], 2)

    def test_missing_index_defaults_to_zero(self):
        store = {}
        payload = {"results": [{"index": 5, "relevance_score": 0.5}]}
        with mock.patch("httpx.post", self._fake_post(store, payload)):
            rk = rerank_mod.ApiReranker("https://x/v1/rerank", "m", "sk")
            scores = rk.score("q", ["甲", "乙"])
        self.assertEqual(scores, [0.0, 0.0])


if __name__ == "__main__":
    unittest.main()
