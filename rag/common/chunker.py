"""Paragraph-aware chunking with overlap, stable ordinal per document version."""
from __future__ import annotations

import hashlib
import re
from dataclasses import dataclass

from .parser import normalize


@dataclass(frozen=True)
class Chunk:
    ordinal: int
    text: str
    content_hash: str


def _hard_split(text: str, size: int, overlap: int) -> list[str]:
    out: list[str] = []
    start = 0
    while start < len(text):
        end = min(start + size, len(text))
        out.append(text[start:end])
        if end >= len(text):
            break
        start = max(end - overlap, start + 1)
    return out


def split_text(text: str, size: int = 420, overlap: int = 60) -> list[str]:
    text = normalize(text)
    if not text:
        return []
    paragraphs = [p.strip() for p in re.split(r"\n\s*\n", text) if p.strip()]
    pieces: list[str] = []
    buf = ""
    for para in paragraphs:
        if len(para) > size:
            if buf:
                pieces.append(buf)
                buf = ""
            pieces.extend(_hard_split(para, size, overlap))
            continue
        candidate = f"{buf}\n\n{para}".strip() if buf else para
        if len(candidate) <= size:
            buf = candidate
        else:
            pieces.append(buf)
            buf = para
    if buf:
        pieces.append(buf)
    return [p.strip() for p in pieces if p.strip()]


def make_chunks(text: str, size: int = 420, overlap: int = 60) -> list[Chunk]:
    return [
        Chunk(ordinal=i, text=t, content_hash=hashlib.sha256(t.encode("utf-8")).hexdigest())
        for i, t in enumerate(split_text(text, size, overlap), start=1)
    ]
