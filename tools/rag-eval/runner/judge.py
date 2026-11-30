"""Answer/judge layer. Rule mode is an offline proxy; openai mode calls GLM via Qianfan."""
from __future__ import annotations

import json
import os
import re

import httpx

SYSTEM = (
    "你是严格的 RAG 评测员。只依据给定上下文回答；上下文不足时必须回答「不知道」，"
    "禁止使用上下文之外的知识。先给出简短答案，再输出一行 JSON："
    '{"answer":"...","abstained":true|false,"faithfulness":0-5,"relevance":0-5,"reason":"..."}'
)


def _extract_json(text: str) -> dict | None:
    match = re.search(r"\{.*\}", text, re.S)
    if not match:
        return None
    try:
        return json.loads(match.group(0))
    except Exception:
        return None


class RuleJudge:
    name = "rule"

    def evaluate(self, case: dict, context_text: str, has_context: bool) -> dict:
        expect_abstain = bool(case.get("expect_abstain"))
        abstained = not has_context or len(context_text.strip()) < 20
        if expect_abstain:
            return {
                "answer": "" if abstained else context_text[:200],
                "abstained": abstained,
                "abstain_ok": abstained,
                "must_include": 1.0 if abstained else 0.0,
                "faithfulness": None,
                "relevance": None,
                "reason": "rule: abstain expected",
            }
        if abstained:
            return {
                "answer": "", "abstained": True, "abstain_ok": False,
                "must_include": 0.0, "faithfulness": None, "relevance": None,
                "reason": "rule: no context",
            }
        answer = context_text[:400]
        needed = case.get("must_include") or []
        hit = sum(1 for token in needed if token in answer) / len(needed) if needed else 1.0
        return {
            "answer": answer,
            "abstained": False,
            "abstain_ok": True,
            "must_include": round(hit, 4),
            "faithfulness": None,
            "relevance": None,
            "reason": "rule: extractive proxy",
        }


class OpenAiJudge:
    name = "openai"

    def __init__(self, cfg: dict) -> None:
        self.url = cfg["base_url"].rstrip("/") + "/chat/completions"
        self.model = cfg["model"]
        self.key = os.environ.get(cfg.get("api_key_env", "QIANFAN_API_KEY"), "")
        if not self.key:
            raise RuntimeError("judge api key missing")
        self.client = httpx.Client(timeout=cfg.get("timeout_s", 60), trust_env=False)
        self.calls = 0
        self.max_cases = int(cfg.get("max_cases", 50))

    def evaluate(self, case: dict, context_text: str, has_context: bool) -> dict:
        if self.calls >= self.max_cases:
            raise RuntimeError(f"judge budget exhausted ({self.max_cases} calls)")
        self.calls += 1
        user = (
            f"问题：{case['question']}\n\n"
            f"上下文：\n{context_text or '（无检索结果）'}\n\n"
            "请按系统要求回答并输出 JSON。"
        )
        resp = self.client.post(self.url, headers={
            "Authorization": f"Bearer {self.key}", "Content-Type": "application/json",
        }, json={
            "model": self.model,
            "temperature": 0,
            "messages": [{"role": "system", "content": SYSTEM}, {"role": "user", "content": user}],
        })
        resp.raise_for_status()
        content = resp.json()["choices"][0]["message"]["content"]
        data = _extract_json(content) or {}
        answer = str(data.get("answer", content))[:500]
        abstained = bool(data.get("abstained", not has_context))
        needed = case.get("must_include") or []
        hit = sum(1 for token in needed if token in answer) / len(needed) if needed else 1.0
        return {
            "answer": answer,
            "abstained": abstained,
            "abstain_ok": abstained == bool(case.get("expect_abstain")),
            "must_include": round(hit, 4),
            "faithfulness": data.get("faithfulness"),
            "relevance": data.get("relevance"),
            "reason": str(data.get("reason", ""))[:300],
        }


def build_judge(cfg: dict):
    if cfg.get("mode") == "openai":
        return OpenAiJudge(cfg)
    return RuleJudge()
