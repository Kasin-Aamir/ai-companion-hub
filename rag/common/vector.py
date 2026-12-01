"""Qdrant adapter. Server mode in production, embedded local mode for dev/tests."""
from __future__ import annotations

import logging
import uuid
from typing import Any

from qdrant_client import QdrantClient
from qdrant_client.http import models as qm

from .config import Settings

log = logging.getLogger("rag.vector")

_client: QdrantClient | None = None
_known_dim: int | None = None
_NAMESPACE = uuid.UUID("6f9619ff-8b86-d011-b42d-00c04fc964ff")


def get_client(settings: Settings) -> QdrantClient:
    global _client
    if _client is None:
        if settings.qdrant_url:
            _client = QdrantClient(url=settings.qdrant_url, timeout=30, trust_env=False)
            log.info("qdrant server mode: %s", settings.qdrant_url)
        else:
            _client = QdrantClient(path=settings.qdrant_path, timeout=30)
            log.info("qdrant local mode: %s", settings.qdrant_path)
    return _client


def ensure_collection(settings: Settings, dim: int) -> None:
    global _known_dim
    client = get_client(settings)
    if client.collection_exists(settings.collection):
        info = client.get_collection(settings.collection)
        existing = info.config.params.vectors.size  # type: ignore[union-attr]
        if existing != dim:
            raise RuntimeError(
                f"collection {settings.collection} dim={existing} but embedder dim={dim}; "
                "change RAG_QDRANT_COLLECTION or reindex"
            )
        _known_dim = dim
        return
    client.create_collection(
        collection_name=settings.collection,
        vectors_config=qm.VectorParams(size=dim, distance=qm.Distance.COSINE),
    )
    _known_dim = dim


def point_id(chunk_id: str) -> str:
    return str(uuid.uuid5(_NAMESPACE, chunk_id))


def upsert_chunks(settings: Settings, items: list[dict[str, Any]], vectors: list[list[float]]) -> None:
    client = get_client(settings)
    points = [
        qm.PointStruct(id=point_id(item["chunk_id"]), vector=vec, payload=item)
        for item, vec in zip(items, vectors)
    ]
    client.upsert(collection_name=settings.collection, points=points, wait=True)


def delete_document(settings: Settings, doc_id: str) -> None:
    client = get_client(settings)
    if not client.collection_exists(settings.collection):
        return
    client.delete(
        collection_name=settings.collection,
        points_selector=qm.FilterSelector(
            filter=qm.Filter(must=[qm.FieldCondition(key="doc_id", match=qm.MatchValue(value=doc_id))])
        ),
        wait=True,
    )


def search(
    settings: Settings,
    vector: list[float],
    top_k: int,
    requester_tenant: str,
) -> list[Any]:
    client = get_client(settings)
    if not client.collection_exists(settings.collection):
        return []
    tenants = ["public"]
    if requester_tenant and requester_tenant != "public":
        tenants.append(requester_tenant)
    flt = qm.Filter(must=[qm.FieldCondition(key="tenant", match=qm.MatchAny(any=tenants))])
    response = client.query_points(
        collection_name=settings.collection,
        query=vector,
        query_filter=flt,
        limit=top_k,
        with_payload=True,
    )
    return list(response.points)


def count(settings: Settings) -> int:
    client = get_client(settings)
    if not client.collection_exists(settings.collection):
        return 0
    return client.count(settings.collection, exact=True).count
