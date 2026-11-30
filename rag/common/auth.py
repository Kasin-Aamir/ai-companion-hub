"""Shared token guard. Identity is passed by the trusted caller in this phase."""
from __future__ import annotations

from fastapi import Header, HTTPException

from .config import settings


def require_token(x_rag_token: str = Header(default="")) -> None:
    if settings.token and x_rag_token != settings.token:
        raise HTTPException(status_code=401, detail="invalid rag token")
