"""Ingestion pipeline: parse -> chunk -> embed -> index, with MySQL as the source of truth."""
from __future__ import annotations

import hashlib
import logging
import uuid
from datetime import datetime, timezone

from sqlalchemy import delete, func, select

from ..common import db, vector
from ..common.chunker import make_chunks
from ..common.config import settings
from ..common.embedding import build_embedder
from ..common.models import RagCandidate, RagChunk, RagDocument, RagTask
from ..common.parser import normalize

log = logging.getLogger("rag.ingestion")
_embedder = None


def embedder():
    global _embedder
    if _embedder is None:
        _embedder = build_embedder(settings)
        log.info("embedder=%s dim=%s", _embedder.name, _embedder.dim)
    return _embedder


def _new_task(s, doc_id: str) -> RagTask:
    task = RagTask(id=str(uuid.uuid4()), type="ingest", doc_id=doc_id, status="pending")
    s.add(task)
    s.commit()
    return task


def _finish(s, task_id: str, status: str, detail: str = "", error: str = "") -> None:
    task = s.get(RagTask, task_id)
    if task is None:
        return
    task.status = status
    task.detail = detail[:512]
    task.error = error[:4000]
    task.finished_at = datetime.now(timezone.utc)
    s.commit()


def ingest(
    doc_id: str,
    title: str,
    content: str,
    tenant: str = "public",
    visibility: str | None = None,
    source: str = "",
    version: int | None = None,
) -> dict:
    content = normalize(content)
    if not content:
        raise ValueError("empty content")
    if not doc_id:
        doc_id = "doc-" + hashlib.sha256(content.encode("utf-8")).hexdigest()[:12]
    tenant = tenant or "public"
    visibility = visibility or ("public" if tenant == "public" else "private")
    content_hash = hashlib.sha256(content.encode("utf-8")).hexdigest()

    with db.session_scope() as s:
        task = _new_task(s, doc_id)
        task.started_at = datetime.now(timezone.utc)
        s.commit()

        doc = s.get(RagDocument, doc_id)
        if doc and not doc.deleted and doc.status == "ready" and doc.content_hash == content_hash:
            _finish(s, task.id, "completed", detail="deduped: content unchanged")
            return {"doc_id": doc_id, "task_id": task.id, "deduped": True, "version": doc.version}

        target_version = version if version is not None else ((doc.version + 1) if doc else 1)
        if doc is None:
            doc = RagDocument(id=doc_id)
            s.add(doc)
        doc.title = title or doc_id
        doc.source = source
        doc.tenant = tenant
        doc.visibility = visibility
        doc.version = target_version
        doc.content_hash = content_hash
        doc.status = "indexing"
        doc.deleted = False
        s.commit()

        try:
            chunks = make_chunks(content, settings.chunk_size, settings.chunk_overlap)
            if not chunks:
                raise ValueError("chunking produced no chunks")
            vectors = embedder().embed_documents([f"{doc.title}\n{c.text}" for c in chunks])
            if not vectors:
                raise ValueError("embedding produced no vectors")
            vector.ensure_collection(settings, len(vectors[0]))
            vector.delete_document(settings, doc_id)
            s.execute(delete(RagChunk).where(RagChunk.doc_id == doc_id))
            points = []
            for chunk, vec in zip(chunks, vectors):
                chunk_id = f"{doc_id}:v{target_version}:c{chunk.ordinal}"
                s.add(RagChunk(id=chunk_id, doc_id=doc_id, ordinal=chunk.ordinal,
                               text=chunk.text, content_hash=chunk.content_hash))
                points.append({
                    "chunk_id": chunk_id,
                    "doc_id": doc_id,
                    "doc_version": target_version,
                    "ordinal": chunk.ordinal,
                    "tenant": tenant,
                    "visibility": visibility,
                    "title": doc.title,
                    "text": chunk.text,
                })
            vector.upsert_chunks(settings, points, vectors)
            doc.status = "ready"
            idx = db.bump_index_version(s)
            s.commit()
            _finish(s, task.id, "completed", detail=f"indexed {len(chunks)} chunks")
            return {"doc_id": doc_id, "task_id": task.id, "chunks": len(chunks),
                    "version": target_version, "index_version": idx, "deduped": False}
        except Exception as exc:  # noqa: BLE001
            log.exception("ingest failed doc=%s", doc_id)
            doc.status = "failed"
            s.commit()
            _finish(s, task.id, "failed", error=str(exc))
            raise


def delete_document(doc_id: str) -> dict:
    with db.session_scope() as s:
        doc = s.get(RagDocument, doc_id)
        if doc is None or doc.deleted:
            raise KeyError(doc_id)
        doc.deleted = True
        doc.status = "deleted"
        s.execute(delete(RagChunk).where(RagChunk.doc_id == doc_id))
        vector.delete_document(settings, doc_id)
        idx = db.bump_index_version(s)
        s.commit()
        return {"doc_id": doc_id, "deleted": True, "index_version": idx}


def get_document(doc_id: str) -> dict:
    with db.session_scope() as s:
        doc = s.get(RagDocument, doc_id)
        if doc is None or doc.deleted:
            raise KeyError(doc_id)
        chunk_count = s.scalar(select(func.count()).select_from(RagChunk).where(RagChunk.doc_id == doc_id))
        return {
            "doc_id": doc.id, "title": doc.title, "tenant": doc.tenant,
            "version": doc.version, "status": doc.status, "chunks": chunk_count,
            "source": doc.source,
        }


def get_task(task_id: str) -> dict:
    with db.session_scope() as s:
        task = s.get(RagTask, task_id)
        if task is None:
            raise KeyError(task_id)
        return {
            "task_id": task.id, "type": task.type, "doc_id": task.doc_id,
            "status": task.status, "detail": task.detail, "error": task.error,
        }


def add_candidate(content: str, source: str = "", note: str = "") -> dict:
    content = normalize(content)
    if not content:
        raise ValueError("empty candidate")
    with db.session_scope() as s:
        item = RagCandidate(id=str(uuid.uuid4()), content=content, source=source, note=note)
        s.add(item)
        s.commit()
        return {"candidate_id": item.id, "status": item.status}


def status() -> dict:
    with db.session_scope() as s:
        docs = s.scalar(select(func.count()).select_from(RagDocument).where(RagDocument.deleted.is_(False)))
        chunks = s.scalar(select(func.count()).select_from(RagChunk))
        return {
            "index_version": db.get_index_version(s),
            "pending_tasks": db.pending_task_count(s),
            "documents": int(docs or 0),
            "chunks": int(chunks or 0),
            "vector_points": vector.count(settings),
            "embedder": embedder().name,
        }
