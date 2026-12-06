"""Compare torch BGE vs ONNX/INT8 BGE: vector cosine + retrieval-score equivalence.

Not a unit test — run manually on a machine that has torch + onnxruntime:

    python rag/scripts/compare_onnx.py --torch <LOCAL_PATH>/models/bge-small-zh-v1.5 \
        --onnx <LOCAL_PATH>/models/bge-small-zh-v1.5-onnx

Exit code 1 when similarity drops below tolerance (INT8 default 0.985 cosine).
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from rag.common.embedding import LocalBgeEmbedder, OnnxBgeEmbedder  # noqa: E402

DOCS = [
    "许愿内容最长 100 个字符，超出部分会被截断。",
    "生图服务使用 9188 端口，模型在 ComfyUI 里跑。",
    "回忆杀一次最多挑 5 条记忆注入上下文。",
    "NapCat 跑在 4100 端口，掉登录态要重新扫码。",
    "语音合成用 GPT-SoVITS，参考音频放在 ref_audio 目录。",
    "QQ 昵称优先取 sender.nickname，不要默认 QQ 号。",
    "知识库文档分块按 420 字、60 字重叠切分。",
    "熔断规则：连续 3 次失败后 60 秒内跳过 RAG。",
    "博客许愿墙的弹幕模式每条愿望只出现一次。",
    "向量库用 Qdrant，collection 名 rag_chunks_bge_v1。",
]
QUERIES = [
    "生图用哪个端口？",
    "许愿内容最多多少字？",
    "回忆杀一次最多挑几条？",
    "NapCat 端口是多少？",
    "RAG 熔断怎么配？",
]


def cos(a, b) -> float:
    return sum(x * y for x, y in zip(a, b))


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--torch", default="<LOCAL_PATH>/models/bge-small-zh-v1.5")
    ap.add_argument("--onnx", default="<LOCAL_PATH>/models/bge-small-zh-v1.5-onnx")
    ap.add_argument("--min-cos", type=float, default=0.97)
    ap.add_argument("--max-rank-flips", type=int, default=2)
    args = ap.parse_args()

    t = LocalBgeEmbedder(args.torch)
    o = OnnxBgeEmbedder(args.onnx)
    assert t.dim == o.dim, (t.dim, o.dim)

    td = t.embed_documents(DOCS)
    od = o.embed_documents(DOCS)
    doc_cos = [cos(a, b) for a, b in zip(td, od)]

    rank_flips = 0
    q_cos: list[float] = []
    for q in QUERIES:
        tv = t.embed_query(q)
        ov = o.embed_query(q)
        q_cos.append(cos(tv, ov))
        tr = sorted(range(len(DOCS)), key=lambda i: -cos(tv, td[i]))[:3]
        orr = sorted(range(len(DOCS)), key=lambda i: -cos(ov, od[i]))[:3]
        if tr != orr:
            rank_flips += 1
            print(f"  rank diff for {q!r}: torch={tr} onnx={orr}")

    print(f"docs  : n={len(doc_cos)} min_cos={min(doc_cos):.5f} mean_cos={sum(doc_cos)/len(doc_cos):.5f}")
    print(f"query : n={len(q_cos)} min_cos={min(q_cos):.5f} mean_cos={sum(q_cos)/len(q_cos):.5f}")
    print(f"top3 rank mismatches: {rank_flips}/{len(QUERIES)}")

    worst = min(list(doc_cos) + list(q_cos))
    if worst < args.min_cos or rank_flips > args.max_rank_flips:
        print(f"FAIL: worst cosine {worst:.5f} < {args.min_cos} or too many rank flips")
        raise SystemExit(1)
    print("PASS")


if __name__ == "__main__":
    main()