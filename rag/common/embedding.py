"""向量化实现。

提供本地模型与远程接口两种实现，按配置选择；
分词与分块在此统一，保证入库与检索使用同一套向量口径。"""

from __future__ import annotations

import hashlib
import logging
import math
import re
import time
from abc import ABC, abstractmethod
from pathlib import Path

import httpx
import numpy as np

from .config import Settings

log = logging.getLogger("rag.embedding")

_WORD = re.compile(r"[a-z0-9]+")
_ZH = re.compile(r"[\u4e00-\u9fff]")


def _tokens(text: str) -> list[str]:
    text = text.lower()
    out = _WORD.findall(text)
    zh = _ZH.findall(text)
    out.extend(zh[i] + zh[i + 1] for i in range(len(zh) - 1))
    out.extend(zh)
    return out


class Embedder(ABC):
    name: str
    dim: int | None = None

    @abstractmethod
    def embed(self, texts: list[str]) -> list[list[float]]:
        raise NotImplementedError

    def embed_documents(self, texts: list[str]) -> list[list[float]]:
        return self.embed(texts)

    def embed_query(self, text: str) -> list[float]:
        return self.embed([text])[0]


class HashEmbedder(Embedder):

    name = "hash"

    def __init__(self, dim: int = 512) -> None:
        self.dim = dim

    def embed(self, texts: list[str]) -> list[list[float]]:
        # 零依赖兜底实现：哈希到固定维度再归一化，只保证「同一个词落在同一维」，
        # 不保证语义。用在没装模型、也没配 key 的机器上，让链路能跑而不是报错。
        vectors: list[list[float]] = []
        for text in texts:
            vec = [0.0] * self.dim
            for tok in _tokens(text):
                h = hashlib.blake2b(tok.encode("utf-8"), digest_size=8).digest()
                idx = int.from_bytes(h[:4], "big") % self.dim
                sign = 1.0 if h[4] % 2 == 0 else -1.0
                vec[idx] += sign
            norm = math.sqrt(sum(v * v for v in vec)) or 1.0
            vectors.append([v / norm for v in vec])
        return vectors


class LocalBgeEmbedder(Embedder):

    name = "local-bge"
    QUERY_PREFIX = "为这个句子生成表示以用于检索相关文章："

    def __init__(self, path: str, device: str = "cpu", max_length: int = 512) -> None:
        import threading

        import torch
        from transformers import AutoModel, AutoTokenizer

        self.torch = torch
        self.tokenizer = AutoTokenizer.from_pretrained(path, local_files_only=True)
        self.model = AutoModel.from_pretrained(path, local_files_only=True)
        self.model.eval()
        self.model.to(device)
        self.device = device
        self.max_length = max_length
        self.dim = int(self.model.config.hidden_size)
        self._lock = threading.Lock()

    def _encode(self, texts: list[str]) -> list[list[float]]:
        if not texts:
            return []
        out: list[list[float]] = []
        batch_size = 16
        # 单锁串行 + 16 条一批：推理会话不是线程安全的，批再大又容易把内存打满。
        with self._lock:
            for i in range(0, len(texts), batch_size):
                batch = self.tokenizer(
                    texts[i:i + batch_size],
                    padding=True,
                    truncation=True,
                    max_length=self.max_length,
                    return_tensors="pt",
                )
                batch = {k: v.to(self.device) for k, v in batch.items()}
                with self.torch.no_grad():
                    hidden = self.model(**batch).last_hidden_state[:, 0]
                hidden = self.torch.nn.functional.normalize(hidden, p=2, dim=1)
                out.extend(hidden.cpu().tolist())
        return out

    def embed(self, texts: list[str]) -> list[list[float]]:
        return self._encode(texts)

    def embed_documents(self, texts: list[str]) -> list[list[float]]:
        return self._encode(texts)

    def embed_query(self, text: str) -> list[float]:
        # 查询侧必须带前缀：bge 系列按 query/passage 不对称编码训练，
        # 漏了前缀会让查询向量和库里的向量对不齐，召回整体变差。
        return self._encode([self.QUERY_PREFIX + text])[0]


class OnnxBgeEmbedder(Embedder):

    name = "onnx-bge"
    QUERY_PREFIX = "为这个句子生成表示以用于检索相关文章："

    def __init__(self, path: str, max_length: int = 512, threads: int | None = None) -> None:
        import threading

        import onnxruntime as ort
        from transformers import AutoTokenizer

        self.tokenizer = AutoTokenizer.from_pretrained(path, local_files_only=True)
        self.max_length = max_length
        opts = ort.SessionOptions()
        opts.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
        if threads and threads > 0:
            opts.intra_op_num_threads = threads
        self.session = ort.InferenceSession(
            str(self._pick_model(Path(path))), sess_options=opts, providers=["CPUExecutionProvider"]
        )
        self.input_names = {i.name for i in self.session.get_inputs()}
        self.dim = int(self.session.get_outputs()[0].shape[-1])
        self._lock = threading.Lock()

    @staticmethod
    def _pick_model(root: Path) -> Path:
        for name in ("model.int8.onnx", "model.onnx"):
            candidate = root / name
            if candidate.is_file():
                return candidate
        raise FileNotFoundError(f"no model.int8.onnx / model.onnx under {root}")

    def _encode(self, texts: list[str]) -> list[list[float]]:
        if not texts:
            return []
        out: list[list[float]] = []
        batch_size = 16
        # 单锁串行 + 16 条一批：推理会话不是线程安全的，批再大又容易把内存打满。
        with self._lock:
            for i in range(0, len(texts), batch_size):
                batch = self.tokenizer(
                    texts[i:i + batch_size],
                    padding=True,
                    truncation=True,
                    max_length=self.max_length,
                )
                feeds: dict[str, np.ndarray] = {}
                for key in ("input_ids", "attention_mask", "token_type_ids"):
                    if key in self.input_names:
                        feeds[key] = np.asarray(batch.get(key, batch["input_ids"]), dtype=np.int64)
                hidden = self.session.run(["last_hidden_state"], feeds)[0][:, 0]
                norms = np.linalg.norm(hidden, axis=1, keepdims=True)
                hidden = hidden / np.where(norms == 0, 1.0, norms)
                out.extend(hidden.astype(np.float32).tolist())
        return out

    def embed(self, texts: list[str]) -> list[list[float]]:
        return self._encode(texts)

    def embed_documents(self, texts: list[str]) -> list[list[float]]:
        return self._encode(texts)

    def embed_query(self, text: str) -> list[float]:
        # 查询侧必须带前缀：bge 系列按 query/passage 不对称编码训练，
        # 漏了前缀会让查询向量和库里的向量对不齐，召回整体变差。
        return self._encode([self.QUERY_PREFIX + text])[0]


class ZhipuEmbedder(Embedder):
    name = "zhipu"

    def __init__(self, settings: Settings, batch_size: int = 16) -> None:
        if not settings.zhipu_key:
            raise RuntimeError("zhipu embedding selected but no key available")
        self.url = settings.zhipu_url
        self.model = settings.embed_model
        self.key = settings.zhipu_key
        self.batch_size = batch_size
        self.dim = None

    def _request(self, batch: list[str]) -> list[list[float]]:
        payload = {"model": self.model, "input": batch}
        headers = {"Authorization": f"Bearer {self.key}", "Content-Type": "application/json"}
        last: Exception | None = None
        for attempt in range(3):
            try:
                with httpx.Client(timeout=60) as client:
                    resp = client.post(self.url, json=payload, headers=headers)
                if resp.status_code == 429 or resp.status_code >= 500:
                    raise RuntimeError(f"embedding http {resp.status_code}")
                resp.raise_for_status()
                data = resp.json().get("data") or []
                if len(data) != len(batch):
                    raise RuntimeError(f"embedding returned {len(data)} vectors for {len(batch)} inputs")
                data.sort(key=lambda d: d.get("index", 0))
                return [d["embedding"] for d in data]
            except Exception as exc:
                # 429/5xx 按次数退避重试：云端限流是常态，一次失败就整批入库中断代价太大。
                last = exc
                time.sleep(1.5 * (attempt + 1))
        raise RuntimeError(f"embedding failed after retries: {last}")

    def embed(self, texts: list[str]) -> list[list[float]]:
        out: list[list[float]] = []
        for i in range(0, len(texts), self.batch_size):
            batch = texts[i:i + self.batch_size]
            out.extend(self._request(batch))
        if out:
            self.dim = len(out[0])
        return out


def build_embedder(settings: Settings) -> Embedder:
    provider = settings.embed_provider_effective
    if provider == "onnx":
        path = settings.embed_onnx_path or settings.embed_model_path
        try:
            emb = OnnxBgeEmbedder(path, max_length=settings.embed_max_length, threads=settings.embed_threads)
            log.info("embedder=%s dim=%s path=%s", emb.name, emb.dim, path)
            return emb
        except Exception as exc:
            log.error("onnx embedder unavailable (%s) — refusing to fall back to hash", exc)
            raise
    if provider == "local":
        try:
            return LocalBgeEmbedder(settings.embed_model_path, settings.embed_device)
        except Exception as exc:
            log.warning("local embedder unavailable (%s), falling back to hash", exc)
            return HashEmbedder()
    if provider == "zhipu":
        try:
            return ZhipuEmbedder(settings)
        except Exception as exc:
            log.warning("zhipu embedder unavailable (%s), falling back to hash", exc)
            return HashEmbedder()
    return HashEmbedder()
