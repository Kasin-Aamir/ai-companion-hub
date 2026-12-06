"""Export bge-small-zh-v1.5 (or compatible BERT-family) to ONNX, optionally INT8-quantized.

Produces a directory layout the OnnxBgeEmbedder can load without torch:

    <out>/model.onnx (+ model.onnx_data if >2GB, never for this model)
    <out>/tokenizer.json, tokenizer_config.json, vocab.txt, special_tokens_map.json
    <out>/export.json  {"dim": 512, "quantized": "int8", "max_length": 512}

Usage (run once on a dev machine that has torch installed):
    python rag/scripts/export_onnx.py \
        --model <LOCAL_PATH>/models/bge-small-zh-v1.5 \
        --out <LOCAL_PATH>/models/bge-small-zh-v1.5-onnx
    python rag/scripts/export_onnx.py --model ... --out ... --batch 8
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
    "sentence_bert_config.json",
)


def export(src: Path, out: Path, opset: int, batch: int, no_quantize: bool) -> None:
    import torch
    from transformers import AutoConfig, AutoModel, AutoTokenizer

    out.mkdir(parents=True, exist_ok=True)

    tok = AutoTokenizer.from_pretrained(str(src), local_files_only=True)
    model = AutoModel.from_pretrained(str(src), local_files_only=True).eval()
    cfg = AutoConfig.from_pretrained(str(src), local_files_only=True)
    hidden = int(cfg.hidden_size)

    dummy = tok(
        ["为这个句子生成表示以用于检索相关文章：" + "。".join(["示例文本"] * 16)],
        padding="max_length",
        truncation=True,
        max_length=128,
        return_tensors="pt",
    )
    onnx_path = out / "model.onnx"
    # Newer torch exporters spill >2GB tensors into model.onnx.data next to the graph;
    # merge it back into a single self-contained file before quantizing.
    buf = onnx_path.parent
    for stale in (onnx_path, buf / "model.onnx.data"):
        if stale.exists():
            stale.unlink()
    with torch.no_grad():
        torch.onnx.export(
            model,
            (dummy["input_ids"], dummy["attention_mask"], dummy["token_type_ids"]),
            str(onnx_path),
            input_names=["input_ids", "attention_mask", "token_type_ids"],
            output_names=["last_hidden_state"],
            dynamic_axes={
                "input_ids": {0: "batch", 1: "seq"},
                "attention_mask": {0: "batch", 1: "seq"},
                "token_type_ids": {0: "batch", 1: "seq"},
                "last_hidden_state": {0: "batch", 1: "seq"},
            },
            opset_version=opset,
            do_constant_folding=True,
            external_data=False,
        )
    data_file = buf / "model.onnx.data"
    if data_file.exists():
        raise RuntimeError(
            "exporter still spilled weights to model.onnx.data; rerun with --no-quantize "
            "and pass the pair to onnxruntime.quantization.load_model_input"
        )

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

    meta = {"dim": hidden, "quantized": quantized, "max_length": 512, "batch": batch}
    (out / "export.json").write_text(json.dumps(meta, indent=2), encoding="utf-8")
    size_mb = onnx_path.stat().st_size / (1024 * 1024)
    print(f"exported {onnx_path} {size_mb:.1f}MB quantized={quantized} dim={hidden}")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", default="<LOCAL_PATH>/models/bge-small-zh-v1.5")
    ap.add_argument("--out", default="<LOCAL_PATH>/models/bge-small-zh-v1.5-onnx")
    ap.add_argument("--opset", type=int, default=17)
    ap.add_argument("--batch", type=int, default=8)
    ap.add_argument("--no-quantize", action="store_true")
    args = ap.parse_args()
    export(Path(args.model), Path(args.out), args.opset, args.batch, args.no_quantize)


if __name__ == "__main__":
    main()