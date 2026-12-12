"""检索服务的 HTTP 入口。

除检索接口外还提供只读浏览页，便于人工核对入库内容。"""

from __future__ import annotations

import logging
from contextlib import asynccontextmanager
from pathlib import Path

from fastapi import Depends, FastAPI, HTTPException
from fastapi.responses import HTMLResponse
from pydantic import BaseModel, Field

from ..common import db
from ..common.auth import require_token
from ..ingestion.service import embedder
from . import knowledge, service

STATIC_DIR = Path(__file__).resolve().parent / "static"

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")


@asynccontextmanager
async def lifespan(app: FastAPI):
    db.init_db()
    try:

        embedder().embed_query("预热")
    except Exception as exc:
        logging.getLogger("rag.retrieval").warning("embedder warmup failed: %s", exc)
    yield

app = FastAPI(title="rag-retrieval", version="0.1.0", lifespan=lifespan)


class SearchIn(BaseModel):
    query: str
    top_k: int = Field(default=10, ge=1, le=50)
    user_id: str | None = None
    tenant: str | None = None
    session_id: str = ""

    recall_mode: str = Field(default="both", pattern="^(both|vector|fts)$")

    rerank: str = Field(default="default", pattern="^(on|off|default)$")


class ContextIn(BaseModel):
    query: str
    top_k: int = Field(default=5, ge=1, le=20)
    user_id: str | None = None
    tenant: str | None = None
    max_chars: int = Field(default=1800, ge=200, le=8000)
    session_id: str = ""
    recall_mode: str = Field(default="both", pattern="^(both|vector|fts)$")
    rerank: str = Field(default="default", pattern="^(on|off|default)$")


@app.get("/health")


def health() -> dict:
    return {"ok": True, "service": "rag-retrieval"}


@app.post("/api/v1/retrieval/search", dependencies=[Depends(require_token)])


def search(body: SearchIn) -> dict:
    try:
        return service.search(body.query, body.top_k, body.user_id, body.tenant,
                              body.session_id, body.recall_mode, body.rerank)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except RuntimeError as exc:
        # 向量化失败这类「依赖不可用」按 503 返回：调用方据此降级为纯聊天，
        # 而不是当成自己请求写错了去改参数。
        raise HTTPException(status_code=503, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"search failed: {exc}") from exc


@app.post("/api/v1/retrieval/context", dependencies=[Depends(require_token)])


def context(body: ContextIn) -> dict:
    try:
        return service.context(body.query, body.top_k, body.user_id, body.tenant,
                               body.max_chars, body.session_id, body.recall_mode, body.rerank)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except RuntimeError as exc:
        raise HTTPException(status_code=503, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"context failed: {exc}") from exc


@app.get("/api/v1/index/status", dependencies=[Depends(require_token)])


def index_status() -> dict:
    return service.status()


@app.get("/api/v1/knowledge/stats", dependencies=[Depends(require_token)])


def knowledge_stats() -> dict:
    return knowledge.stats()


@app.get("/api/v1/knowledge/documents", dependencies=[Depends(require_token)])


def knowledge_documents(tenant: str | None = None, q: str = "") -> dict:
    return knowledge.list_documents(tenant=tenant, query=q)


@app.get("/api/v1/knowledge/documents/{doc_id}", dependencies=[Depends(require_token)])


def knowledge_document(doc_id: str) -> dict:
    found = knowledge.get_document(doc_id)
    if found is None:
        raise HTTPException(status_code=404, detail=f"document {doc_id} not found")
    return found


@app.get("/ui", response_class=HTMLResponse)


def knowledge_ui() -> HTMLResponse:
    page = STATIC_DIR / "knowledge.html"
    if not page.is_file():
        raise HTTPException(status_code=404, detail="knowledge page missing")
    return HTMLResponse(page.read_text(encoding="utf-8"))
