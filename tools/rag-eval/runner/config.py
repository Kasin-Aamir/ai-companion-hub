"""评测配置加载。

数据集、目标服务与阈值都从配置文件读取，便于换环境时只改配置不改脚本。"""

from __future__ import annotations

import json
import os
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def load_json(rel: str) -> dict:
    path = Path(rel)
    if not path.is_absolute():
        path = ROOT / path
    with path.open("r", encoding="utf-8") as f:
        return json.load(f)


def target_config(name: str) -> dict:
    targets = load_json("config/targets.json")["targets"]
    if name not in targets:
        raise SystemExit(f"unknown target {name}; available: {', '.join(targets)}")
    cfg = dict(targets[name])
    cfg["name"] = name
    if cfg.get("type") == "http":
        cfg["base_url"] = os.getenv("RAG_EVAL_BASE_URL", cfg["base_url"]).rstrip("/")
        env_name = cfg.get("token_env", "RAG_EVAL_TOKEN")
        cfg["token"] = os.getenv(env_name, "")
    return cfg


def judge_config(mode_override: str | None = None) -> dict:
    cfg = load_json("config/judge.json")
    if mode_override:
        cfg["mode"] = mode_override
    if cfg.get("mode") == "auto":
        cfg["mode"] = "openai" if os.getenv(cfg.get("api_key_env", "QIANFAN_API_KEY")) else "rule"
    return cfg


def dataset_paths(which: str = "all") -> list[Path]:
    base = ROOT / "datasets" / "golden"
    if which == "qa":
        return [base / "qa_v1.jsonl"]
    if which == "permissions":
        return [base / "permissions_v1.jsonl"]
    return [base / "qa_v1.jsonl", base / "permissions_v1.jsonl"]
