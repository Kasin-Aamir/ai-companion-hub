"""Export bge-reranker-base (XLM-R sequence classifier) to ONNX, optionally INT8-quantized.

Produces a directory layout OnnxReranker can load without torch:

    <out>/model.onnx          (INT8 dynamic-quantized, single file)
    <out>/tokenizer.json, tokenizer_config.json, special_tokens_map.json, sentencepiece.bpe.model ...
    <out>/export.json         {"outputs": "logits", "quantized": "int8", "max_length": 256}

Usage (run once on a dev machine that has torch installed):
    python rag/scripts/export_reranker.py \
        --model data/models/bge-reranker-base \
        --out data/models/bge-reranker-base-onnx
"""
from __future__ import annotations

import argparse
import json
import shutil
from pathlib import Path

TOKENIZER_FILES = (
    "tokenizer.json",
    "tokenizer_config.json",
    "vocab.txt",
    "special_tokens_map.json",
    "sentencepiece.bpe.model",
    "spm.model",
    "added_tokens.json",
)


class _LogitsWrapper:
    """包一层让 forward 只返回 logits 张量（SequenceClassification 默认返回对象）。"""

    def __init__(self, model) -> None:
        import torch

        self.torch = torch
        self.model = model
        self.eval()

    def eval(self):
        self.model.eval()
        return self

    def __call__(self, input_ids, attention_mask):
        return self.model(input_ids=input_ids, attention_mask=attention_mask).logits

    # torch.onnx.export 会探查 modules，透传给内层
    def __getattr__(self, name):
        return getattr(self.model, name)


def export(src: Path, out: Path, opset: int, no_quantize: bool) -> None:
    import torch
    from transformers import AutoModelForSequenceClassification, AutoTokenizer

    out.mkdir(parents=True, exist_ok=True)

    tok = AutoTokenizer.from_pretrained(str(src), local_files_only=True)
    model = _LogitsWrapper(AutoModelForSequenceClassification.from_pretrained(str(src), local_files_only=True))

    dummy = tok(
        ["示例问题", "示例问题"],
        ["示例片段一，内容足够长以便导出。", "示例片段二。"],
        padding=True,
        truncation=True,
        max_length=256,
        return_tensors="pt",
    )
    # XLM-R 没有 token_type_ids，BERT 系有——按 tokenizer 实际产出透传
    keys = [k for k in ("input_ids", "attention_mask", "token_type_ids") if k in dummy]
    onnx_path = out / "model.onnx"
    for stale in (onnx_path, out / "model.onnx.data"):
        if stale.exists():
            stale.unlink()
    with torch.no_grad():
        torch.onnx.export(
            model,
            tuple(dummy[k] for k in keys),
            str(onnx_path),
            input_names=keys,
            output_names=["logits"],
            dynamic_axes={k: {0: "batch", 1: "seq"} for k in keys} | {"logits": {0: "batch"}},
            opset_version=opset,
            do_constant_folding=True,
            external_data=False,
        )
    if (out / "model.onnx.data").exists():
        raise RuntimeError("exporter spilled weights to model.onnx.data; rerun with --no-quantize")

    quantized = "none"
    if not no_quantize:
        from onnxruntime.quantization import QuantType, quantize_dynamic

        q_path = out / "model.int8.onnx"
        quantize_dynamic(str(onnx_path), str(q_path), weight_type=QuantType.QUInt8)
        onnx_path.unlink()
        q_path.rename(onnx_path)
        quantized = "int8-u8"

    for name in TOKENIZER_FILES:
        f = src / name
        if f.is_file():
            shutil.copy2(f, out / name)

    meta = {"outputs": "logits", "quantized": quantized, "max_length": 256}
    (out / "export.json").write_text(json.dumps(meta, indent=2), encoding="utf-8")
    size_mb = onnx_path.stat().st_size / (1024 * 1024)
    print(f"exported {onnx_path} {size_mb:.1f}MB quantized={quantized}")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", default="data/models/bge-reranker-base")
    ap.add_argument("--out", default="data/models/bge-reranker-base-onnx")
    ap.add_argument("--opset", type=int, default=17)
    ap.add_argument("--no-quantize", action="store_true")
    args = ap.parse_args()
    export(Path(args.model), Path(args.out), args.opset, args.no_quantize)


if __name__ == "__main__":
    main()
