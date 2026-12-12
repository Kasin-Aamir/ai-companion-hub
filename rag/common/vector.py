"""向量库访问。

集合按维度惰性创建，是因为换模型会改变向量维度，
维度不符时需要新建集合而不是写入失败。"""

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
        existing = info.config.params.vectors.size
        # 维度不一致就直接报错：向量库不会替你换空间，继续写只会把检索结果变成噪声，
        # 报错时把「换集合名或重建索引」写进消息里，省掉排查。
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
    # chunk_id 是「doc:版本:序号」这种长字符串，Qdrant 的主键只收 UUID/整数，
    # 用 uuid5 做确定性映射：同一个 chunk 每次写都是同一个点，天然幂等。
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
