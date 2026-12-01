"""Benchmark RSS + latency of an embedder provider (onnx / local-torch / hash).

    python rag/scripts/bench_embedder.py --provider onnx
    python rag/scripts/bench_embedder.py --provider local
"""
from __future__ import annotations

import argparse
import statistics
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

import psutil  # noqa: E402

from rag.common.config import Settings  # noqa: E402
from rag.common.embedding import build_embedder  # noqa: E402

QUERIES = [
    "生图用哪个端口？",
    "许愿内容最多多少字？",
    "回忆杀一次最多挑几条？",
    "NapCat 端口是多少？",
    "RAG 熔断怎么配？",
    "语音合成的参考音频放哪？",
    "知识库分块多大？",
    "博客弹幕怎么防重复？",
    "向量库 collection 叫什么？",
    "QQ 昵称怎么取？",
]


def rss_mb() -> float:
    return psutil.Process().memory_info().rss / (1024 * 1024)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--provider", default="onnx", choices=["onnx", "local", "hash"])
    args = ap.parse_args()

    base = rss_mb()
    t0 = time.perf_counter()
    torch_path = str(ROOT / "data" / "models" / "bge-small-zh-v1.5")
    onnx_path = str(ROOT / "data" / "models" / "bge-small-zh-v1.5-onnx")
    if args.provider == "onnx":
        emb = build_embedder(Settings(embed_provider="onnx", embed_onnx_path=onnx_path))
    elif args.provider == "local":
        emb = build_embedder(
            Settings(embed_provider="local", embed_model_path=torch_path, embed_onnx_path=onnx_path)
        )
    else:
        emb = build_embedder(Settings(embed_provider="hash"))
    load_s = time.perf_counter() - t0
    after_load = rss_mb()

    emb.embed_query("预热")  # warmup: drop first-call cost
    lat: list[float] = []
    for q in QUERIES:
        t = time.perf_counter()
        emb.embed_query(q)
        lat.append((time.perf_counter() - t) * 1000)

    lat.sort()
    print(f"provider={emb.name} dim={emb.dim}")
    print(f"load: {load_s:.2f}s  rss_load={after_load:.0f}MB  rss_total={rss_mb():.0f}MB (baseline {base:.0f}MB)")
    print(
        f"query latency ms: min={lat[0]:.1f} p50={statistics.median(lat):.1f} "
        f"p95={lat[int(len(lat) * 0.95) - 1]:.1f} max={lat[-1]:.1f}"
    )


if __name__ == "__main__":
    main()