"""Local reranker: bge-reranker family via onnxruntime (optionally INT8). No torch.

bge-reranker(-base / -v2-m3) is a sequence classifier over (query, passage) pairs:
one logit per pair, higher = more relevant; we apply sigmoid for a 0~1 relevance score.
Export once on a dev box (scripts/export_reranker.py) and load here exactly like
OnnxBgeEmbedder — same tokenizer-only transformers dependency, same INT8 preference.

Failure policy (降级铁律): build_reranker never raises — if the model is missing or
onnxruntime blows up, log and return None so retrieval continues on RRF order alone.
"""
from __future__ import annotations

import logging
import threading
from pathlib import Path

import numpy as np

log = logging.getLogger("rag.rerank")

_BATCH = 8


class OnnxReranker:
    """Cross-encoder scorer: score(query, [texts]) -> list[float] in 0~1."""

    name = "onnx-reranker"

    def __init__(self, path: str, max_length: int = 256, threads: int | None = None) -> None:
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
        self.output_name = self.session.get_outputs()[0].name
        self._lock = threading.Lock()

    @staticmethod
    def _pick_model(root: Path) -> Path:
        """Prefer the INT8 build when present (same policy as OnnxBgeEmbedder)."""
        for name in ("model.int8.onnx", "model.onnx"):
            candidate = root / name
            if candidate.is_file():
                return candidate
        raise FileNotFoundError(f"no model.int8.onnx / model.onnx under {root}")

    def score(self, query: str, texts: list[str]) -> list[float]:
        if not texts:
            return []
        out: list[float] = []
        with self._lock:
            for i in range(0, len(texts), _BATCH):
                chunk_texts = texts[i:i + _BATCH]
                batch = self.tokenizer(
                    [query] * len(chunk_texts),
                    chunk_texts,
                    padding=True,
                    truncation=True,
                    max_length=self.max_length,
                    return_tensors="np",
                )
                feeds = {
                    key: np.asarray(value, dtype=np.int64)
                    for key, value in batch.items()
                    if key in self.input_names
                }
                logits = self.session.run([self.output_name], feeds)[0].reshape(-1)
                # sigmoid → 0~1 相关度（bge-reranker 输出原始 logit）
                out.extend((1.0 / (1.0 + np.exp(-logits))).astype(np.float32).tolist())
        return out


def build_reranker(settings) -> OnnxReranker | None:
    """provider != local → None；加载失败 → None + error 日志（检索退回 RRF 排序，不炸）。"""
    if settings.rerank_provider != "local":
        return None
    try:
        rk = OnnxReranker(
            settings.rerank_model_path,
            max_length=settings.rerank_max_length,
            threads=settings.rerank_threads,
        )
        log.info("reranker=%s path=%s max_length=%d", rk.name, settings.rerank_model_path, settings.rerank_max_length)
        return rk
    except Exception as exc:  # noqa: BLE001 - rerank 是增益项，不是硬依赖
        log.error("reranker unavailable (%s) — continuing without rerank", exc)
        return None
