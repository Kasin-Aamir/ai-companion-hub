"""Shared configuration. Secrets are read from env or a local file and never logged."""
from __future__ import annotations

import json
import os
from dataclasses import dataclass, field
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
DATA_DIR = Path(os.getenv("RAG_DATA_DIR", str(REPO_ROOT / "data" / "rag")))
# 本地模型统一放 E 盘（2026-12-05 用户定案）；可用 RAG_MODELS_DIR 覆盖
MODELS_DIR = Path(os.getenv("RAG_MODELS_DIR", str(DATA_DIR / "models")))


def _read_api_key() -> str:
    """Embedding API Key：优先环境变量，其次从 bot-config.json 读（新键 apiKey，兼容旧键 zhipuKey）。"""
    key = (os.getenv("RAG_EMBED_API_KEY") or os.getenv("RAG_ZHIPU_KEY", "")).strip()
    if key:
        return key
    path = Path(os.getenv("RAG_EMBED_KEY_FILE") or os.getenv("RAG_ZHIPU_KEY_FILE",
                                                             str(REPO_ROOT / "bot-config.json")))
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        return str(data.get("apiKey") or data.get("zhipuKey") or "").strip()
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
    embed_api_url: str = "https://open.bigmodel.cn/api/paas/v4/embeddings"
    embed_api_key: str = field(default="", repr=False)
    token: str = field(default="", repr=False)
    default_top_k: int = 10
    min_score: float = 0.2
    lexical_min: float = 0.18
    max_context_chars: int = 1800
    chunk_size: int = 420
    chunk_overlap: int = 60
    # 混合检索（2026-12-02）：向量之外多一路 MySQL ngram FTS 召回，RRF 融合
    recall_vector_k: int = 20
    recall_fts_k: int = 10
    rrf_k: int = 60
    # 本地重排（bge-reranker ONNX INT8）：none=关闭；local=加载本地模型，加载失败自动降级
    rerank_provider: str = "none"
    rerank_model_path: str = ""
    rerank_max_length: int = 256
    rerank_threads: int = 0
    # API 重排（2026-12-03）：provider=api 时走外部推理服务，本机零内存开销。
    # 1.6G 小机器上本地 reranker（+300MB）扛不住，API 是当前唯一稳的路。
    rerank_api_url: str = ""
    rerank_api_model: str = ""
    rerank_api_key: str = field(default="", repr=False)
    rerank_api_style: str = "siliconflow"   # siliconflow / bailian
    rerank_api_timeout: int = 20
    # 重排候选数：交叉编码是逐条 pair 推理，候选越多延迟线性上涨（20 条实测 1.5~3.3s）。
    # 取 12 条在"能压掉噪音"和"不拖慢整轮检索"之间折中。
    rerank_candidates: int = 12
    # 重排时间预算（2026-12-04）：超时就放弃重排、保留 RRF 顺序立即返回。
    # 避免重排慢把整个 HTTP 请求拖过 bot 的 RAG_TIMEOUT_MS=2500 触发整条 RAG 熔断。
    rerank_timeout_ms: int = 1200
    # 决策分类器（2026-12-05）：消息进检索前先分类要不要注入上下文。
    # 零成本路线：复用 BGE embedder 质心分类；need_rag=False 仅在高置信闲聊时给出，
    # 分类器异常/超时一律降级为「默认检索」，绝不阻断检索。
    classifier_enabled: bool = True
    classifier_chat_threshold: float = 0.55  # chat 质心余弦达到此值才跳过检索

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
        embed_api_url=os.getenv("RAG_EMBED_API_URL") or os.getenv(
            "RAG_ZHIPU_URL", "https://open.bigmodel.cn/api/paas/v4/embeddings"),
        embed_api_key=_read_api_key(),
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
