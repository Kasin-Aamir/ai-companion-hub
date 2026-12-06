"""Targets under evaluation: real HTTP services and an offline lexical mock."""
from __future__ import annotations

import json
import re
import time
from pathlib import Path

import httpx

from .config import ROOT

_WORD = re.compile(r"[a-z0-9]+")
_ZH = re.compile(r"[\u4e00-\u9fff]")


def _tokens(text: str) -> set[str]:
    text = text.lower()
    toks = set(_WORD.findall(text))
    zh = _ZH.findall(text)
    toks.update(zh[i] + zh[i + 1] for i in range(len(zh) - 1))
    return toks


class HttpTarget:
    def __init__(self, cfg: dict) -> None:
        self.cfg = cfg
        self.recall_mode = cfg.get("recall_mode", "both")
        headers = {}
        if cfg.get("token"):
            headers["X-RAG-Token"] = cfg["token"]
        self.client = httpx.Client(base_url=cfg["base_url"], headers=headers,
                                   timeout=cfg.get("timeout_s", 30), trust_env=False)

    def _user(self, tenant: str) -> str | None:
        return tenant.split(":", 1)[1] if tenant.startswith("user:") else None

    def _payload(self, question: str, top_k: int, tenant: str) -> dict:
        body = {"query": question, "top_k": top_k, "session_id": "rag-eval"}
        user_id = self._user(tenant)
        if user_id:
            body["user_id"] = user_id
        mode = getattr(self, "recall_mode", "both")
        if mode and mode != "both":
            body["recall_mode"] = mode
        return body

    def search(self, question: str, top_k: int, tenant: str) -> dict:
        started = time.perf_counter()
        resp = self.client.post(self.cfg["search_path"], json=self._payload(question, top_k, tenant))
        took = (time.perf_counter() - started) * 1000
        resp.raise_for_status()
        data = resp.json()
        results = data.get("results") or data.get("data") or []
        return {
            "results": results,
            "index_version": data.get("index_version", ""),
            "trace_id": data.get("trace_id", ""),
            "took_ms": data.get("took_ms", took),
            "raw": data,
        }

    def context(self, question: str, top_k: int, tenant: str, max_chars: int = 1800) -> dict:
        body = self._payload(question, top_k, tenant)
        body["max_chars"] = max_chars
        resp = self.client.post(self.cfg["context_path"], json=body)
        resp.raise_for_status()
        return resp.json()

    def status(self) -> dict:
        resp = self.client.get(self.cfg["status_path"])
        resp.raise_for_status()
        return resp.json()


class MockTarget:
    """Offline lexical reference target; validates the harness, not retrieval quality."""

    def __init__(self, cfg: dict) -> None:
        seed = ROOT / "datasets" / "seed"
        manifest = json.loads((seed / "manifest.json").read_text(encoding="utf-8"))
        self.docs = []
        for item in manifest["docs"]:
            text = (seed / item["path"]).read_text(encoding="utf-8")
            self.docs.append({
                "doc_id": item["doc_id"],
                "tenant": item["tenant"],
                "version": item["version"],
                "title": item["title"],
                "text": text,
                "tokens": _tokens(text),
            })
        self.min_score = float(cfg.get("min_overlap", 0.08))

    def search(self, question: str, top_k: int, tenant: str) -> dict:
        started = time.perf_counter()
        qt = _tokens(question)
        hits = []
        for doc in self.docs:
            if doc["tenant"] not in ("public", tenant):
                continue
            overlap = len(qt & doc["tokens"])
            score = overlap / max(1, len(qt))
            if score >= self.min_score:
                hits.append((score, doc))
        hits.sort(key=lambda x: x[0], reverse=True)
        results = [{
            "chunk_id": f"{doc['doc_id']}#c1",
            "doc_id": doc["doc_id"],
            "doc_version": doc["version"],
            "score": round(score, 6),
            "title": doc["title"],
            "text": doc["text"],
            "tenant": doc["tenant"],
            "retrieval_path": "lexical-mock",
        } for score, doc in hits[:top_k]]
        return {"results": results, "index_version": "mock-lexical",
                "trace_id": "mock", "took_ms": (time.perf_counter() - started) * 1000, "raw": {}}

    def context(self, question: str, top_k: int, tenant: str, max_chars: int = 1800) -> dict:
        found = self.search(question, top_k, tenant)
        blocks, sources, used = [], [], 0
        for item in found["results"]:
            header = f"[{len(sources) + 1}] 《{item['title']}》 {item['chunk_id']}"
            body = item["text"].strip()
            remain = max_chars - used - len(header) - 2
            if remain <= 80:
                break
            body = body[:remain]
            blocks.append(f"{header}\n{body}")
            sources.append({"chunk_id": item["chunk_id"], "doc_id": item["doc_id"],
                            "doc_version": item["doc_version"], "title": item["title"],
                            "score": item["score"]})
            used += len(header) + len(body) + 2
        return {"context": "\n\n".join(blocks), "sources": sources, "chars": used,
                "index_version": found["index_version"], "trace_id": "mock"}

    def status(self) -> dict:
        return {"index_version": "mock-lexical", "documents": len(self.docs)}


def build_target(cfg: dict):
    if cfg.get("type") == "mock":
        return MockTarget(cfg)
    return HttpTarget(cfg)
