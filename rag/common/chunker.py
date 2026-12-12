"""文本分块。

按标点与长度切分并保留重叠，是为了让跨段落的语义在检索时不被切断；
每块附带内容哈希，用于入库阶段的去重。"""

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
        # 回退 overlap 个字再切：切口落在句子中间时，两侧各自都还能读到完整句意。
        start = max(end - overlap, start + 1)
    return out


def split_text(text: str, size: int = 420, overlap: int = 60) -> list[str]:
    """按段落优先、超长再硬切的方式分块。

    段落是天然的语义边界，能在段落放下时就不切，可保留上下文完整；
    只有单段超过上限才退回按长度硬切，并用 overlap 让切口两侧共享上下文。
    """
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
