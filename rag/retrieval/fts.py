"""词面召回的查询清洗。

把用户输入里的布尔符号与保留字剔除，是因为全文索引会把它们当语法解析，
不清理会导致查询报错或命中异常。"""

from __future__ import annotations

import logging
import re

from sqlalchemy import text as sql_text

from ..common import db

log = logging.getLogger("rag.fts")

_BOOLEAN_JUNK = re.compile(r'[+\-><()~*@"\\]')
_BOOLEAN_WORDS = re.compile(r"\b(?:OR|AND|NOT)\b", re.IGNORECASE)


def clean_boolean_query(query: str) -> str:
    cleaned = _BOOLEAN_JUNK.sub(" ", query or "")
    cleaned = _BOOLEAN_WORDS.sub(" ", cleaned)
    return re.sub(r"\s+", " ", cleaned).strip()


def search(settings, query: str, requester_tenant: str, limit: int) -> list[dict]:
    q = clean_boolean_query(query)
    if not q or limit <= 0:
        return []
    tenants = ["public"]
    if requester_tenant and requester_tenant != "public":
        # 只放 public 和「自己这一租户」：多一个人进来，全文检索就会跨库泄内容。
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
    except Exception as exc:
        # 全文通道挂了不算检索失败：返回空表让融合层只看向量结果，
        # 整条链路仍然可用，只是少一路召回。
        log.warning("fts channel unavailable (%s) — falling back to vector-only", exc)
        return []
    return [dict(r) for r in rows]
