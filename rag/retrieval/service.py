"""Retrieval pipeline: embed query -> vector search with tenant filter -> rank/context."""
from __future__ import annotations

import logging
import re
import time
import uuid

from ..common import db, vector
from ..common.config import settings
from ..ingestion.service import embedder

log = logging.getLogger("rag.retrieval")

_WORD = re.compile(r"[a-z0-9]{2,}")
_ZH = re.compile(r"[\u4e00-\u9fff]")
_STOP = {"什么", "怎么", "多少", "哪个", "哪些", "如何", "为什么", "可以", "是否", "一个", "这个", "那个"}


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


def search(
    query: str,
    top_k: int | None = None,
    user_id: str | None = None,
    tenant: str | None = None,
    session_id: str = "",
) -> dict:
    query = (query or "").strip()
    if not query:
        raise ValueError("empty query")
    top_k = max(1, min(int(top_k or settings.default_top_k), 50))
    requester = _tenant_of(user_id, tenant)
    started = time.perf_counter()
    trace_id = uuid.uuid4().hex[:16]

    query_vector = embedder().embed_query(query)
    if not query_vector:
        raise RuntimeError("query embedding failed")
    vector.ensure_collection(settings, len(query_vector))
    raw = vector.search(settings, query_vector, top_k, requester)

    results = []
    for hit in raw:
        payload = hit.payload or {}
        score = float(hit.score)
        if score < settings.min_score:
            continue
        overlap = _lexical_overlap(query, payload.get("text", ""))
        if overlap < settings.lexical_min and score < 0.62:
            continue
        results.append({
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
    with db.session_scope() as s:
        index_version = db.get_index_version(s)
    took_ms = int((time.perf_counter() - started) * 1000)
    log.info("search trace=%s tenant=%s top_k=%d hits=%d took=%dms",
             trace_id, requester, top_k, len(results), took_ms)
    return {
        "query": query,
        "results": results,
        "index_version": index_version,
        "trace_id": trace_id,
        "took_ms": took_ms,
        "session_id": session_id,
    }


def context(
    query: str,
    top_k: int | None = None,
    user_id: str | None = None,
    tenant: str | None = None,
    max_chars: int | None = None,
    session_id: str = "",
) -> dict:
    max_chars = int(max_chars or settings.max_context_chars)
    found = search(query, top_k=top_k, user_id=user_id, tenant=tenant, session_id=session_id)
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
    }


def status() -> dict:
    with db.session_scope() as s:
        return {
            "index_version": db.get_index_version(s),
            "pending_tasks": db.pending_task_count(s),
            "vector_points": vector.count(settings),
            "embedder": embedder().name,
        }
