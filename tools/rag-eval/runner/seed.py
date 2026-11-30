"""Seed the RAG knowledge base from datasets/seed/manifest.json."""
from __future__ import annotations

import argparse
import json
import sys
import time
from pathlib import Path

import httpx

ROOT = Path(__file__).resolve().parent.parent
sys.stdout.reconfigure(encoding="utf-8")


def load_manifest() -> dict:
    return json.loads((ROOT / "datasets" / "seed" / "manifest.json").read_text(encoding="utf-8"))


def seed(base_url: str, token: str, timeout: float = 60.0) -> dict:
    manifest = load_manifest()
    headers = {"X-RAG-Token": token} if token else {}
    results = []
    with httpx.Client(base_url=base_url, headers=headers, timeout=timeout, trust_env=False) as client:
        for doc in manifest["docs"]:
            content = (ROOT / "datasets" / "seed" / doc["path"]).read_text(encoding="utf-8")
            resp = client.post("/api/v1/documents", json={
                "doc_id": doc["doc_id"],
                "title": doc["title"],
                "content": content,
                "tenant": doc["tenant"],
                "version": doc["version"],
                "source": doc["path"],
            })
            if resp.status_code >= 300:
                raise RuntimeError(f"{doc['doc_id']}: {resp.status_code} {resp.text}")
            results.append(resp.json())
        deadline = time.time() + 60
        status = {}
        while time.time() < deadline:
            status = client.get("/api/v1/index/status").json()
            if status.get("pending_tasks", 0) == 0:
                break
            time.sleep(0.5)
    return {"docs": len(results), "deduped": sum(1 for r in results if r.get("deduped")), "status": status}


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--base-url", default="http://127.0.0.1:8101")
    parser.add_argument("--token", default="")
    args = parser.parse_args()
    print(json.dumps(seed(args.base_url, args.token), ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
