"""入库服务的 HTTP 入口。

上传、任务查询与删除都在这里暴露，鉴权统一走令牌依赖。"""

from __future__ import annotations

import logging
from contextlib import asynccontextmanager
from pathlib import Path

from fastapi import Depends, FastAPI, File, Form, HTTPException, UploadFile
from pydantic import BaseModel, Field

from ..common import db
from ..common.auth import require_token
from ..common.config import REPO_ROOT
from ..common.parser import parse_bytes
from ..common import models
from . import service

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")


@asynccontextmanager
async def lifespan(app: FastAPI):
    db.init_db()
    yield

app = FastAPI(title="rag-ingestion", version="0.1.0", lifespan=lifespan)


class DocumentIn(BaseModel):
    doc_id: str | None = None
    title: str = ""
    content: str = ""
    path: str | None = None
    tenant: str = "public"
    visibility: str | None = None
    source: str = ""
    version: int | None = Field(default=None, ge=1)


class CandidateIn(BaseModel):
    content: str
    source: str = ""
    note: str = ""


def _read_path(raw: str) -> tuple[str, str]:
    path = Path(raw)
    if not path.is_absolute():
        path = REPO_ROOT / path
    root = Path(REPO_ROOT / "data").resolve()
    resolved = path.resolve()
    if root not in resolved.parents and resolved != root:
        # 只允许读 data 目录内的文件：接口是给本机脚本用的，但不该成为任意文件读取器。
        raise HTTPException(status_code=400, detail="path outside data directory")
    if not resolved.is_file():
        raise HTTPException(status_code=404, detail="file not found")
    return resolved.name, parse_bytes(resolved.name, resolved.read_bytes())


@app.get("/health")


def health() -> dict:
    return {"ok": True, "service": "rag-ingestion"}


@app.post("/api/v1/documents", dependencies=[Depends(require_token)])


def create_document(body: DocumentIn) -> dict:
    try:
        content = body.content
        title = body.title
        source = body.source
        if body.path:
            name, parsed = _read_path(body.path)
            content = content or parsed
            title = title or name
            source = source or body.path
        if not content.strip():
            raise HTTPException(status_code=400, detail="content or path required")
        return service.ingest(
            doc_id=body.doc_id or "",
            title=title,
            content=content,
            tenant=body.tenant,
            visibility=body.visibility,
            source=source,
            version=body.version,
        )
    except HTTPException:
        raise
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"ingest failed: {exc}") from exc


@app.post("/api/v1/documents/upload", dependencies=[Depends(require_token)])
async def upload_document(
    file: UploadFile = File(...),
    doc_id: str = Form(""),
    title: str = Form(""),
    tenant: str = Form("public"),
    source: str = Form(""),
) -> dict:
    data = await file.read()
    try:
        content = parse_bytes(file.filename or "upload.txt", data)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    try:
        return service.ingest(doc_id=doc_id, title=title or (file.filename or ""),
                              content=content, tenant=tenant, source=source or (file.filename or ""))
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"ingest failed: {exc}") from exc


@app.put("/api/v1/documents/{doc_id}", dependencies=[Depends(require_token)])


def update_document(doc_id: str, body: DocumentIn) -> dict:
    if not body.content.strip():
        raise HTTPException(status_code=400, detail="content required for update")
    try:
        return service.ingest(doc_id=doc_id, title=body.title, content=body.content,
                              tenant=body.tenant, visibility=body.visibility,
                              source=body.source, version=body.version)
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"update failed: {exc}") from exc


@app.delete("/api/v1/documents/{doc_id}", dependencies=[Depends(require_token)])


def delete_document(doc_id: str) -> dict:
    try:
        return service.delete_document(doc_id)
    except KeyError as exc:
        raise HTTPException(status_code=404, detail="document not found") from exc


@app.get("/api/v1/documents/{doc_id}", dependencies=[Depends(require_token)])


def get_document(doc_id: str) -> dict:
    try:
        return service.get_document(doc_id)
    except KeyError as exc:
        raise HTTPException(status_code=404, detail="document not found") from exc


@app.post("/api/v1/knowledge/candidates", dependencies=[Depends(require_token)])


def add_candidate(body: CandidateIn) -> dict:
    try:
        return service.add_candidate(body.content, body.source, body.note)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@app.get("/api/v1/tasks/{task_id}", dependencies=[Depends(require_token)])


def get_task(task_id: str) -> dict:
    try:
        return service.get_task(task_id)
    except KeyError as exc:
        raise HTTPException(status_code=404, detail="task not found") from exc


@app.get("/api/v1/index/status", dependencies=[Depends(require_token)])


def index_status() -> dict:
    return service.status()
