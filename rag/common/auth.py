"""请求鉴权。

令牌未配置时直接放行，便于本地调试；一旦配置则所有接口都要求携带同名请求头。"""

from __future__ import annotations

from fastapi import Header, HTTPException

from .config import settings


def require_token(x_rag_token: str = Header(default="")) -> None:
    if settings.token and x_rag_token != settings.token:
        raise HTTPException(status_code=401, detail="invalid rag token")
