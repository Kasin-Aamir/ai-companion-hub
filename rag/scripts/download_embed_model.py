"""Download BGE-small-zh-v1.5 from ModelScope into <repo>/data/models (no cloud inference at runtime)."""
from __future__ import annotations

import os
import sys
from pathlib import Path

import httpx

REPO = "BAAI/bge-small-zh-v1.5"
FILES = [
    "config.json",
    "config_sentence_transformers.json",
    "modules.json",
    "sentence_bert_config.json",
    "special_tokens_map.json",
    "tokenizer.json",
    "tokenizer_config.json",
    "vocab.txt",
    "model.safetensors",
    "1_Pooling/config.json",
]

ROOT = Path(__file__).resolve().parents[3]
ROOT = Path(__file__).resolve().parents[2]
TARGET = Path(os.getenv("RAG_MODELS_DIR", str(ROOT / "data" / "models"))) / "bge-small-zh-v1.5"
BASE = "https://modelscope.cn/api/v1/models/{repo}/repo?Revision=master&FilePath={path}"


def main() -> None:
    TARGET.mkdir(parents=True, exist_ok=True)
    with httpx.Client(trust_env=False, timeout=180, follow_redirects=True) as client:
        for name in FILES:
            dest = TARGET / name
            if dest.exists() and dest.stat().st_size > 0:
                print(f"skip {name}")
                continue
            url = BASE.format(repo=REPO, path=name)
            resp = client.get(url)
            if resp.status_code != 200:
                raise SystemExit(f"{name}: http {resp.status_code}")
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(resp.content)
            print(f"saved {name} {len(resp.content)} bytes")
    print(f"model ready at {TARGET}")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
