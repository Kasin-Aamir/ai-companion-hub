"""运行配置。

所有项都可由环境变量覆盖，便于容器化部署；密钥只从环境或本地配置读取，
不参与日志输出与版本提交。"""

from __future__ import annotations

import json
import os
from dataclasses import dataclass, field
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
DATA_DIR = Path(os.getenv("RAG_DATA_DIR", str(REPO_ROOT / "data" / "rag")))

MODELS_DIR = Path(os.getenv("RAG_MODELS_DIR", "<LOCAL_PATH>/models"))


def _read_zhipu_key() -> str:
    key = os.getenv("RAG_ZHIPU_KEY", "").strip()
    if key:
        return key
    path = Path(os.getenv("RAG_ZHIPU_KEY_FILE", str(REPO_ROOT / "bot-config.json")))
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        return str(data.get("zhipuKey") or "").strip()
    except Exception:
        return ""


@dataclass(frozen=True)
class Settings:
    db_url: str = ""
    qdrant_url: str = ""
    qdrant_path: str = ""
    collection: str = "rag_chunks"
    embed_provider: str = "auto"
    embed_model: str = "embedding-3"
    embed_model_path: str = ""
    embed_onnx_path: str = ""
    embed_max_length: int = 512
    embed_threads: int = 0
    embed_device: str = "cpu"
    zhipu_url: str = "https://open.bigmodel.cn/api/paas/v4/embeddings"
    zhipu_key: str = field(default="", repr=False)
    token: str = field(default="", repr=False)
    default_top_k: int = 10
    min_score: float = 0.2
    lexical_min: float = 0.18
    max_context_chars: int = 1800
    chunk_size: int = 420
    chunk_overlap: int = 60

    recall_vector_k: int = 20
    recall_fts_k: int = 10
    rrf_k: int = 60

    rerank_provider: str = "none"
    rerank_model_path: str = ""
    rerank_max_length: int = 256
    rerank_threads: int = 0

    rerank_api_url: str = ""
    rerank_api_model: str = ""
    rerank_api_key: str = field(default="", repr=False)
    rerank_api_style: str = "siliconflow"
    rerank_api_timeout: int = 20

    rerank_candidates: int = 12

    rerank_timeout_ms: int = 1200

    classifier_enabled: bool = True
    classifier_chat_threshold: float = 0.55

    @property
    def embed_provider_effective(self) -> str:
        from pathlib import Path as _Path

        if self.embed_provider not in ("auto", ""):
            return self.embed_provider
        if _Path(self.embed_model_path).is_dir():
            return "local"
        return "hash"


def load_settings() -> Settings:
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    db_url = os.getenv("RAG_DB_URL", "").strip()
    if not db_url:
        db_url = f"sqlite:///{(DATA_DIR / 'rag.db').as_posix()}"
    return Settings(
        db_url=db_url,
        qdrant_url=os.getenv("RAG_QDRANT_URL", "").strip(),
        qdrant_path=os.getenv("RAG_QDRANT_PATH", str(DATA_DIR / "qdrant")),
        collection=os.getenv("RAG_QDRANT_COLLECTION", "rag_chunks"),
        embed_provider=os.getenv("RAG_EMBED_PROVIDER", "auto").strip().lower(),
        embed_model=os.getenv("RAG_EMBED_MODEL", "embedding-3"),
        embed_model_path=os.getenv(
            "RAG_EMBED_MODEL_PATH", str(MODELS_DIR / "bge-small-zh-v1.5")
        ),
        embed_device=os.getenv("RAG_EMBED_DEVICE", "cpu"),
        embed_onnx_path=os.getenv(
            "RAG_EMBED_ONNX_PATH", str(MODELS_DIR / "bge-small-zh-v1.5-onnx")
        ),
        embed_max_length=int(os.getenv("RAG_EMBED_MAX_LENGTH", "512")),
        embed_threads=int(os.getenv("RAG_EMBED_THREADS", "0")),
        zhipu_url=os.getenv("RAG_ZHIPU_URL", "https://open.bigmodel.cn/api/paas/v4/embeddings"),
        zhipu_key=_read_zhipu_key(),
        token=os.getenv("RAG_TOKEN", "").strip(),
        default_top_k=int(os.getenv("RAG_TOP_K", "10")),
        min_score=float(os.getenv("RAG_MIN_SCORE", "0.38")),
        lexical_min=float(os.getenv("RAG_LEXICAL_MIN", "0.18")),
        max_context_chars=int(os.getenv("RAG_MAX_CONTEXT_CHARS", "1800")),
        chunk_size=int(os.getenv("RAG_CHUNK_SIZE", "420")),
        chunk_overlap=int(os.getenv("RAG_CHUNK_OVERLAP", "60")),
        recall_vector_k=int(os.getenv("RAG_RECALL_VECTOR_K", "20")),
        recall_fts_k=int(os.getenv("RAG_RECALL_FTS_K", "10")),
        rrf_k=int(os.getenv("RAG_RRF_K", "60")),
        rerank_provider=os.getenv("RAG_RERANK_PROVIDER", "none").strip().lower(),
        rerank_model_path=os.getenv(
            "RAG_RERANK_MODEL_PATH", str(MODELS_DIR / "bge-reranker-base-onnx")
        ),
        rerank_max_length=int(os.getenv("RAG_RERANK_MAX_LENGTH", "256")),
        rerank_threads=int(os.getenv("RAG_RERANK_THREADS", "0")),
        rerank_api_url=os.getenv("RAG_RERANK_API_URL", "").strip(),
        rerank_api_model=os.getenv("RAG_RERANK_API_MODEL", "").strip(),
        rerank_api_key=os.getenv("RAG_RERANK_API_KEY", "").strip(),
        rerank_api_style=os.getenv("RAG_RERANK_API_STYLE", "siliconflow").strip().lower(),
        rerank_api_timeout=int(os.getenv("RAG_RERANK_API_TIMEOUT", "20")),
        rerank_candidates=int(os.getenv("RAG_RERANK_CANDIDATES", "12")),
        rerank_timeout_ms=int(os.getenv("RAG_RERANK_TIMEOUT_MS", "1200")),
        classifier_enabled=os.getenv("RAG_CLASSIFIER_ENABLED", "1").strip() not in ("0", "false", "no"),
        classifier_chat_threshold=float(os.getenv("RAG_CLASSIFIER_CHAT_THRESHOLD", "0.55")),
    )

settings = load_settings()
