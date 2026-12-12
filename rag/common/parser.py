"""文档解析。

按扩展名分发到对应解析器，并统一做编码回退，
避免中文文档因编码识别失败被解析成乱码。"""

from __future__ import annotations

import io
import re

SUPPORTED = {".md", ".markdown", ".txt", ".pdf", ".docx"}


def _decode(data: bytes) -> str:
    # 依次试 UTF-8、带 BOM 的 UTF-8、GB18030：中文文档常见这三种，
    # 全都失败才用 replace 兜底，宁可留几个乱码字也不整篇丢掉。
    for enc in ("utf-8", "utf-8-sig", "gb18030"):
        try:
            return data.decode(enc)
        except UnicodeDecodeError:
            continue
    return data.decode("utf-8", errors="replace")


def parse_bytes(filename: str, data: bytes) -> str:
    lower = filename.lower()
    if lower.endswith(".pdf"):
        # 重依赖只在真用到时导入：跑 Markdown 的机器不必装 pypdf 和 python-docx。
        from pypdf import PdfReader

        reader = PdfReader(io.BytesIO(data))
        return "\n\n".join((page.extract_text() or "") for page in reader.pages)
    if lower.endswith(".docx"):
        import docx

        doc = docx.Document(io.BytesIO(data))
        return "\n\n".join(p.text for p in doc.paragraphs if p.text.strip())
    if lower.endswith((".md", ".markdown", ".txt")):
        return _decode(data)
    raise ValueError(f"unsupported file type: {filename}")


def normalize(text: str) -> str:
    text = text.replace("\r\n", "\n").replace("\r", "\n").replace("\x00", "")
    text = re.sub(r"[ \t]+\n", "\n", text)
    text = re.sub(r"\n{3,}", "\n\n", text)
    return text.strip()
