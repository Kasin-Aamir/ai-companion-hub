"""检索流程编排。

向量召回、词面召回与融合重排按阶段执行，任一路径超时都降级为其余路径的结果，
保证检索整体可用而不是全有或全无。"""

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

_RERANKER = None
_RERANKER_READY = False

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
    """重排是增益项：超时或异常时保留原排序，避免拖垮检索链路。"""
    global _RERANK_INFLIGHT
    # 单飞：同一时刻只允许一个重排任务在跑，后来的请求直接放弃重排。
    # 排队会把上一个请求的耗时叠到每个后续请求上，还不如按原顺序返回。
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
    except Exception as exc:
        log.warning("rerank failed (%s) — keeping RRF order", exc)
        return None


def _tokens(text: str) -> set[str]:
    text = text.lower()
    toks = set(_WORD.findall(text))
    zh = _ZH.findall(text)
    # 中文没有空格，用相邻汉字组成二元组近似分词：够区分话题，又不会碎成单字噪音。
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
    """用倒数排名融合两路召回结果。

    按排名而非原始分加权，是因为向量相似度与全文检索分数量纲不同，
    直接相加会让其中一路主导排序；RRF 只依赖名次，两路权重天然可比。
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

        recall_k = max(settings.recall_vector_k, top_k)
        raw = vector.search(settings, query_vector, recall_k, requester)
        for hit in raw:
            payload = hit.payload or {}
            score = float(hit.score)
            if score < settings.min_score:
                continue
            overlap = _lexical_overlap(query, payload.get("text", ""))
            # 双门槛：向量分不高、词面又几乎没有重合，多半是「语义相近但内容无关」，
            # 这种命中塞进上下文只会误导回答。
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
    # 多取一些候选再重排：重排只能调整顺序，候选没进来就再也救不回来。
    candidates = fused[:max(top_k, settings.rerank_candidates)]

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
        # 对外只暴露一个 score：重排分 > 向量分 > RRF 名次分。
        # 调用方不必知道这条走了哪条检索路径，也就不会按错误的口径设阈值。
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

    decision = clf_mod.classify_query(query)
    if not decision.need_rag:
        # 分类器判定不用查时直接返回空上下文：省掉一次向量化 + 检索 + 重排，
        # 这类请求占多数，省下来的是实打实的延迟。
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
        # 同一 chunk 只拼一次：混合召回时两路可能命中同一条，重复拼进去等于浪费预算。
        if item["chunk_id"] in seen_docs:
            continue
        header = f"[{len(sources) + 1}] 《{item['title']}》 {item['chunk_id']}"
        body = item["text"].strip()
        remain = max_chars - used - len(header) - 2
        # 剩余不足 80 字就不再强行塞：塞个半句残文，模型反而会拿它当完整事实。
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
