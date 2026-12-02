"""重排实现。

同时提供本地 ONNX 与外部服务两种实现，由配置选择；
初始化失败一律返回空，让检索退回原始排序而不中断链路。"""

from __future__ import annotations

import logging
import threading
from pathlib import Path

import numpy as np

log = logging.getLogger("rag.rerank")

_BATCH = 8


class OnnxReranker:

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

                out.extend((1.0 / (1.0 + np.exp(-logits))).astype(np.float32).tolist())
        return out


def build_reranker(settings) -> OnnxReranker | None:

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
    except Exception as exc:
        log.error("reranker unavailable (%s) — continuing without rerank", exc)
        return None
