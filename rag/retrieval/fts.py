"""第二路召回：MySQL ngram FULLTEXT（BOOLEAN MODE）。

混合检索的另一半：向量召回专治语义、但对专名/代码名/书名号标题这类"词面就是语义"的
内容容易漏；FULLTEXT 精确命中恰恰补这个短板。两路结果在 service.fuse_rrf 里融合。

降级策略（铁律②）：MATCH...AGAINST 是 MySQL 专有语法，sqlite（本地开发/单测库）直接
报错——捕获后按空结果处理，混合检索整体退化回向量单路，功能不炸。
"""
from __future__ import annotations

import logging
import re

from sqlalchemy import text as sql_text

from ..common import db

log = logging.getLogger("rag.fts")

# BOOLEAN MODE 的 +-"><()~*@" 是操作符，用户 query 里出现会改变语义甚至报语法错，全部剔除；
# OR/AND/NOT 三个词在 BOOLEAN MODE 里有特殊语义，同样整词剔除（大小写不敏感）
_BOOLEAN_JUNK = re.compile(r'[+\-><()~*@"\\]')
_BOOLEAN_WORDS = re.compile(r"\b(?:OR|AND|NOT)\b", re.IGNORECASE)


def clean_boolean_query(query: str) -> str:
    """剔除布尔操作符与布尔词后压缩空白；剔完为空（纯符号 query）则不查 FTS。"""
    cleaned = _BOOLEAN_JUNK.sub(" ", query or "")
    cleaned = _BOOLEAN_WORDS.sub(" ", cleaned)
    return re.sub(r"\s+", " ", cleaned).strip()


def search(settings, query: str, requester_tenant: str, limit: int) -> list[dict]:
    """FULLTEXT 召回。返回按相关度排序的行（chunk_id/doc_id/version/title/text/tenant）。

    与向量通道同口径：只放行 public + 请求者租户、未删除、status=ready 的文档。
    """
    q = clean_boolean_query(query)
    if not q or limit <= 0:
        return []
    tenants = ["public"]
    if requester_tenant and requester_tenant != "public":
        tenants.append(requester_tenant)
    in_list = ", ".join(f":t{i}" for i in range(len(tenants)))
    stmt = sql_text(
        "SELECT c.id AS chunk_id, c.doc_id AS doc_id, d.version AS version, "
        "       d.title AS title, d.tenant AS tenant, c.text AS text "
        "FROM rag_chunk c JOIN rag_document d ON d.id = c.doc_id "
        f"WHERE d.deleted = 0 AND d.status = 'ready' AND d.tenant IN ({in_list}) "
        "  AND MATCH(c.text) AGAINST (:q IN BOOLEAN MODE) "
        "ORDER BY MATCH(c.text) AGAINST (:q) DESC, c.id "
        "LIMIT :limit"
    )
    params: dict = {f"t{i}": t for i, t in enumerate(tenants)}
    params["q"] = q
    params["limit"] = int(limit)
    try:
        with db.session_scope() as s:
            rows = s.execute(stmt, params).mappings().all()
    except Exception as exc:  # noqa: BLE001 - sqlite/缺索引/连接抖动都退化为无 FTS
        log.warning("fts channel unavailable (%s) — falling back to vector-only", exc)
        return []
    return [dict(r) for r in rows]
