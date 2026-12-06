"""Retrieval pipeline: dual recall (vector + MySQL FTS) -> RRF fusion -> rerank -> context.

混合检索 + 重排（2026-12-02，对应面试题"检索质量"）：
1. 双召回：向量（Qdrant，语义）+ MySQL ngram FULLTEXT（词面精确命中，补专名/标题短板）；
2. RRF（倒数排名融合，常数 k=60）：不比较异构分数，只融合排名，对余弦/BM25 量纲差异免疫；
3. 重排（可选）：bge-reranker ONNX INT8 交叉编码精排候选集，再截取 top_k——
   召回走宽（recall_vector_k=20），精排走严，保证召回率的同时控制噪音。
"""
from __future__ import annotations

import logging
import re
import threading
import time
import uuid
from concurrent.futures import Future, ThreadPoolExecutor
from concurrent.futures import TimeoutError as FutureTimeout

from ..common import classifier as clf_mod
from ..common import db, vector
from ..common import rerank as rerank_mod
from ..common.config import settings
from ..ingestion.service import embedder
from . import fts

log = logging.getLogger("rag.retrieval")

_WORD = re.compile(r"[a-z0-9]{2,}")
_ZH = re.compile(r"[\u4e00-\u9fff]")
_STOP = {"什么", "怎么", "多少", "哪个", "哪些", "如何", "为什么", "可以", "是否", "一个", "这个", "那个"}

# 重排是慢操作且模型常驻内存，懒加载单例：第一次 search 才 build，失败永久降级为 None
_RERANKER = None
_RERANKER_READY = False

# 重排时间预算（2026-12-04）：单线程池 + 超时放弃，慢重排不再拖垮整条检索链路。
# 超时的后台任务自然跑完（结果丢弃）；在途期间新请求直接跳过重排，不排队、不重复推理。
# 重排候选上限由配置控制（settings.rerank_candidates）：交叉编码逐条推理，候选越多延迟线性上涨。
_RERANK_POOL = ThreadPoolExecutor(max_workers=1, thread_name_prefix="rag-rerank")
_RERANK_GUARD = threading.Lock()
_RERANK_INFLIGHT: Future | None = None


def _get_reranker():
    global _RERANKER, _RERANKER_READY
    if not _RERANKER_READY:
        _RERANKER = rerank_mod.build_reranker(settings)
        _RERANKER_READY = True
    return _RERANKER


def _rerank_with_budget(rk, query: str, texts: list[str], budget_ms: int) -> list[float] | None:
    """在预算内跑重排；超时/失败返回 None，调用方保留 RRF 顺序立即返回。

    单线程池保证同时只有一个重排在跑：超时任务不会堆积，后续请求看到它还在
    跑就直接跳过重排，把响应时间让给检索主链路（bot 侧 2500ms 硬超时）。
    """
    global _RERANK_INFLIGHT
    with _RERANK_GUARD:
        if _RERANK_INFLIGHT is not None and not _RERANK_INFLIGHT.done():
            return None
        _RERANK_INFLIGHT = _RERANK_POOL.submit(rk.score, query, texts)
        future = _RERANK_INFLIGHT
    try:
        return future.result(timeout=max(1, budget_ms) / 1000.0)
    except FutureTimeout:
        log.warning("rerank exceeded %dms budget — keeping RRF order", budget_ms)
        return None
    except Exception as exc:  # noqa: BLE001 - rerank 是增益项，不是硬依赖
        log.warning("rerank failed (%s) — keeping RRF order", exc)
        return None


def _tokens(text: str) -> set[str]:
    text = text.lower()
    toks = set(_WORD.findall(text))
    zh = _ZH.findall(text)
    toks.update(zh[i] + zh[i + 1] for i in range(len(zh) - 1))
    return {t for t in toks if t not in _STOP}


def _lexical_overlap(query: str, doc: str) -> float:
    q = _tokens(query)
    if not q:
        return 0.0
    return len(q & _tokens(doc)) / len(q)


def _tenant_of(user_id: str | None, tenant: str | None) -> str:
    if tenant:
        return tenant
    if user_id:
        return f"user:{user_id}"
    return "public"


def fuse_rrf(vector_items: list[dict], fts_rows: list[dict], rrf_k: int = 60) -> list[dict]:
    """RRF 融合两路召回：score = Σ 1/(k + rank)，纯函数（test_hybrid 锁定语义）。

    向量路结果已带 gate 后的余弦分（vector_score）；FTS 路只贡献排名——
    它能进来就说明词面精确命中了，不需要再过语义闸。
    """
    fused: dict[str, dict] = {}
    for rank, item in enumerate(vector_items, 1):
        item["vector_score"] = item.get("score")
        item["rrf"] = 1.0 / (rrf_k + rank)
        item["retrieval_path"] = "vector"
        fused[item["chunk_id"]] = item
    for rank, row in enumerate(fts_rows, 1):
        cid = row.get("chunk_id", "")
        contrib = 1.0 / (rrf_k + rank)
        if cid in fused:
            fused[cid]["rrf"] += contrib
            fused[cid]["retrieval_path"] = "hybrid-rrf"
        else:
            fused[cid] = {
                "chunk_id": cid,
                "doc_id": row.get("doc_id", ""),
                "doc_version": int(row.get("version") or 0),
                "score": 0.0,
                "vector_score": None,
                "lexical_overlap": None,
                "retrieval_path": "fts",
                "title": row.get("title", ""),
                "text": row.get("text", ""),
                "tenant": row.get("tenant", ""),
                "rrf": contrib,
            }
    return sorted(fused.values(), key=lambda it: it["rrf"], reverse=True)


def search(
    query: str,
    top_k: int | None = None,
    user_id: str | None = None,
    tenant: str | None = None,
    session_id: str = "",
    recall_mode: str = "both",
    rerank: str = "default",
) -> dict:
    """recall_mode（2026-12-05，评测消融用）：both=双路（默认，线上行为不变）/
    vector=只向量路 / fts=只 FTS 路。仅影响召回路，gate/RRF/重排口径不变，
    保证三组消融除召回外完全一致。生产调用不传该参数。
    rerank（2026-12-06）：on=强制开重排 / off=强制关 / default=用服务端配置。"""
    recall_mode = (recall_mode or "both").strip().lower()
    if recall_mode not in ("both", "vector", "fts"):
        raise ValueError("recall_mode must be both/vector/fts")
    rerank = (rerank or "default").strip().lower()
    if rerank not in ("on", "off", "default"):
        raise ValueError("rerank must be on/off/default")
    query = (query or "").strip()
    if not query:
        raise ValueError("empty query")
    top_k = max(1, min(int(top_k or settings.default_top_k), 50))
    requester = _tenant_of(user_id, tenant)
    started = time.perf_counter()
    trace_id = uuid.uuid4().hex[:16]

    vector_items: list[dict] = []
    fts_rows: list[dict] = []
    if recall_mode in ("both", "vector"):
        query_vector = embedder().embed_query(query)
        if not query_vector:
            raise RuntimeError("query embedding failed")
        vector.ensure_collection(settings, len(query_vector))
        # 召回走宽：向量路取 recall_vector_k（至少覆盖 top_k）
        recall_k = max(settings.recall_vector_k, top_k)
        raw = vector.search(settings, query_vector, recall_k, requester)
        for hit in raw:
            payload = hit.payload or {}
            score = float(hit.score)
            if score < settings.min_score:
                continue
            overlap = _lexical_overlap(query, payload.get("text", ""))
            if overlap < settings.lexical_min and score < 0.62:
                continue
            vector_items.append({
                "chunk_id": payload.get("chunk_id", ""),
                "doc_id": payload.get("doc_id", ""),
                "doc_version": payload.get("doc_version", 0),
                "score": round(score, 6),
                "lexical_overlap": round(overlap, 4),
                "retrieval_path": "vector+lexical-gate",
                "title": payload.get("title", ""),
                "text": payload.get("text", ""),
                "tenant": payload.get("tenant", ""),
            })
    if recall_mode in ("both", "fts"):
        fts_rows = fts.search(settings, query, requester, settings.recall_fts_k)

    fused = fuse_rrf(vector_items, fts_rows, settings.rrf_k)
    candidates = fused[:max(top_k, settings.rerank_candidates)]

    # 精排：rerank 参数覆盖服务端配置。on=强制开（模型不可用仍降级）/ off=强制关 / default=用配置
    reranked = False
    rerank_enabled = rerank != "off" and (rerank == "on" or settings.rerank_provider != "none")
    if len(candidates) > 1 and rerank_enabled:
        rk = _get_reranker()
        if rk is not None:
            scores = _rerank_with_budget(rk, query, [c["text"] for c in candidates],
                                         settings.rerank_timeout_ms)
            if scores is not None:
                for c, s in zip(candidates, scores):
                    c["rerank_score"] = round(float(s), 6)
                    c["retrieval_path"] += "+rerank"
                candidates.sort(key=lambda c: c["rerank_score"], reverse=True)
                reranked = True

    results = candidates[:top_k]
    for item in results:
        # score 对外口径 = 最终排序依据：有重排分用重排分，其次向量分，都没有则退 RRF 分
        if "rerank_score" in item:
            item["score"] = item["rerank_score"]
        elif item.get("vector_score") is not None:
            item["score"] = item["vector_score"]
        else:
            item["score"] = round(item.get("rrf", 0.0), 6)

    with db.session_scope() as s:
        index_version = db.get_index_version(s)
    took_ms = int((time.perf_counter() - started) * 1000)
    dual = sum(1 for it in results if it["retrieval_path"].startswith("hybrid"))
    log.info("search trace=%s tenant=%s recall=%s top_k=%d vector=%d fts=%d dual=%d rerank=%s hits=%d took=%dms",
             trace_id, requester, recall_mode, top_k, len(vector_items), len(fts_rows), dual,
             "on" if reranked else "off", len(results), took_ms)
    return {
        "query": query,
        "results": results,
        "index_version": index_version,
        "trace_id": trace_id,
        "took_ms": took_ms,
        "session_id": session_id,
        "recall_mode": recall_mode,
        "rerank": rerank,
    }


def _decision_payload(decision) -> dict:
    """决策结果进 /context 响应：need_rag 门 + topic 标签（供 bot 侧未来接线）。"""
    return {
        "need_rag": decision.need_rag,
        "topic": decision.topic,
        "confidence": round(float(decision.confidence), 4),
        "source": decision.source,
    }


def context(
    query: str,
    top_k: int | None = None,
    user_id: str | None = None,
    tenant: str | None = None,
    max_chars: int | None = None,
    session_id: str = "",
    recall_mode: str = "both",
    rerank: str = "default",
) -> dict:
    max_chars = int(max_chars or settings.max_context_chars)
    # 决策门（2026-12-05）：高置信闲聊直接跳过检索（省整段召回+重排）；
    # 分类器任何故障一律降级为「默认检索」，绝不阻断。
    decision = clf_mod.classify_query(query)
    if not decision.need_rag:
        log.info("classifier gate: skip retrieval topic=%s conf=%.3f source=%s",
                 decision.topic, decision.confidence, decision.source)
        return {
            "query": query,
            "context": "",
            "sources": [],
            "chars": 0,
            "index_version": 0,
            "trace_id": "",
            "took_ms": 0,
            "recall_mode": recall_mode,
            "rerank": rerank,
            "decision": _decision_payload(decision),
        }
    found = search(query, top_k=top_k, user_id=user_id, tenant=tenant,
                   session_id=session_id, recall_mode=recall_mode, rerank=rerank)
    blocks: list[str] = []
    sources: list[dict] = []
    used = 0
    seen_docs: set[str] = set()
    for item in found["results"]:
        if item["chunk_id"] in seen_docs:
            continue
        header = f"[{len(sources) + 1}] 《{item['title']}》 {item['chunk_id']}"
        body = item["text"].strip()
        remain = max_chars - used - len(header) - 2
        if remain <= 80:
            break
        if len(body) > remain:
            body = body[:remain].rstrip() + "…"
        blocks.append(f"{header}\n{body}")
        sources.append({
            "chunk_id": item["chunk_id"],
            "doc_id": item["doc_id"],
            "doc_version": item["doc_version"],
            "title": item["title"],
            "score": item["score"],
        })
        used += len(header) + len(body) + 2
        if used >= max_chars:
            break
    return {
        "query": query,
        "context": "\n\n".join(blocks),
        "sources": sources,
        "chars": used,
        "index_version": found["index_version"],
        "trace_id": found["trace_id"],
        "took_ms": found["took_ms"],
        "recall_mode": found["recall_mode"],
        "rerank": found.get("rerank", "default"),
        "decision": _decision_payload(decision),
    }


def status() -> dict:
    with db.session_scope() as s:
        return {
            "index_version": db.get_index_version(s),
            "pending_tasks": db.pending_task_count(s),
            "vector_points": vector.count(settings),
            "embedder": embedder().name,
            "reranker": (_get_reranker().name if _get_reranker() else None),
        }
