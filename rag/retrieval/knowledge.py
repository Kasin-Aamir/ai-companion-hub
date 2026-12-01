"""Read-only knowledge base browsing: documents, chunks and stats.

The UI (GET /ui) calls these via HTTP; only metadata lives in MySQL, vectors in Qdrant.
"""
from __future__ import annotations

from typing import Any

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from ..common import db, models, vector
from ..common.config import settings
from ..ingestion.service import embedder


def _chunk_counts(s: Session, doc_ids: list[str]) -> dict[str, int]:
    if not doc_ids:
        return {}
    rows = s.execute(
        select(models.RagChunk.doc_id, func.count())
        .where(models.RagChunk.doc_id.in_(doc_ids))
        .group_by(models.RagChunk.doc_id)
    ).all()
    return {doc_id: int(count) for doc_id, count in rows}


def _doc_dict(doc: models.RagDocument, chunks: int) -> dict[str, Any]:
    return {
        "id": doc.id,
        "title": doc.title,
        "source": doc.source,
        "tenant": doc.tenant,
        "visibility": doc.visibility,
        "version": doc.version,
        "status": doc.status,
        "chunks": chunks,
        "created_at": doc.created_at.isoformat() if doc.created_at else "",
        "updated_at": doc.updated_at.isoformat() if doc.updated_at else "",
    }


def list_documents(tenant: str | None = None, query: str = "") -> dict[str, Any]:
    """List non-deleted documents, optionally filtered by tenant / keyword."""
    keyword = (query or "").strip()
    with db.session_scope() as s:
        stmt = select(models.RagDocument).where(models.RagDocument.deleted.is_(False))
        if tenant:
            stmt = stmt.where(models.RagDocument.tenant == tenant)
        if keyword:
            like = f"%{keyword}%"
            stmt = stmt.where(
                models.RagDocument.title.like(like)
                | models.RagDocument.source.like(like)
                | models.RagDocument.id.like(like)
            )
        docs = s.execute(stmt.order_by(models.RagDocument.id)).scalars().all()
        counts = _chunk_counts(s, [d.id for d in docs])
        tenants = [
            row[0]
            for row in s.execute(
                select(models.RagDocument.tenant)
                .where(models.RagDocument.deleted.is_(False))
                .distinct()
            ).all()
        ]
        index_version = db.get_index_version(s)
    return {
        "documents": [_doc_dict(d, counts.get(d.id, 0)) for d in docs],
        "total": len(docs),
        "tenants": sorted(t for t in tenants if t),
        "index_version": index_version,
    }


def get_document(doc_id: str) -> dict[str, Any] | None:
    """Return one document with all its chunks ordered by ordinal."""
    with db.session_scope() as s:
        doc = s.get(models.RagDocument, doc_id)
        if doc is None or doc.deleted:
            return None
        chunks = s.execute(
            select(models.RagChunk)
            .where(models.RagChunk.doc_id == doc_id)
            .order_by(models.RagChunk.ordinal, models.RagChunk.id)
        ).scalars().all()
        index_version = db.get_index_version(s)
    return {
        "document": _doc_dict(doc, len(chunks)),
        "chunks": [
            {
                "id": chunk.id,
                "ordinal": chunk.ordinal,
                "chars": len(chunk.text or ""),
                "text": chunk.text or "",
            }
            for chunk in chunks
        ],
        "index_version": index_version,
    }


def stats() -> dict[str, Any]:
    """Aggregate counters shown on the knowledge page header."""
    with db.session_scope() as s:
        documents = s.execute(
            select(func.count()).select_from(models.RagDocument).where(
                models.RagDocument.deleted.is_(False)
            )
        ).scalar_one()
        chunks = s.execute(select(func.count()).select_from(models.RagChunk)).scalar_one()
        tenants = [
            row[0]
            for row in s.execute(
                select(models.RagDocument.tenant)
                .where(models.RagDocument.deleted.is_(False))
                .distinct()
            ).all()
        ]
        index_version = db.get_index_version(s)
    try:
        points = vector.count(settings)
    except Exception:  # noqa: BLE001 - vector store may be unreachable; page must still render
        points = -1
    return {
        "documents": int(documents),
        "chunks": int(chunks),
        "tenants": sorted(t for t in tenants if t),
        "index_version": index_version,
        "vector_points": points,
        "embedder": embedder().name,
    }