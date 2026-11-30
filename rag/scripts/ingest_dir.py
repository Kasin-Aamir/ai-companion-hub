"""Bulk-ingest a directory through the ingestion HTTP API."""
from __future__ import annotations

import argparse
import hashlib
import sys
from pathlib import Path

import httpx

SUPPORTED = {".md", ".markdown", ".txt", ".pdf", ".docx"}


def doc_id_for(rel: Path) -> str:
    digest = hashlib.sha1(rel.as_posix().encode("utf-8")).hexdigest()[:10]
    return f"doc-{digest}"


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--dir", required=True)
    parser.add_argument("--tenant", default="public")
    parser.add_argument("--base-url", default="http://127.0.0.1:8101")
    parser.add_argument("--token", default="")
    args = parser.parse_args()

    root = Path(args.dir)
    if not root.is_dir():
        raise SystemExit(f"not a directory: {root}")
    headers = {"X-RAG-Token": args.token} if args.token else {}
    ok = failed = 0
    with httpx.Client(base_url=args.base_url, headers=headers, timeout=180, trust_env=False) as client:
        for path in sorted(root.rglob("*")):
            if not path.is_file() or path.suffix.lower() not in SUPPORTED:
                continue
            rel = path.relative_to(root)
            with path.open("rb") as f:
                resp = client.post(
                    "/api/v1/documents/upload",
                    files={"file": (path.name, f, "application/octet-stream")},
                    data={"doc_id": doc_id_for(rel), "title": path.stem, "tenant": args.tenant,
                          "source": rel.as_posix()},
                )
            if resp.status_code < 300:
                ok += 1
                print(f"ok   {rel} -> {resp.json().get('doc_id')}")
            else:
                failed += 1
                print(f"FAIL {rel}: {resp.status_code} {resp.text[:200]}")
        status = client.get("/api/v1/index/status").json()
    print(f"done ok={ok} failed={failed} index_version={status.get('index_version')}")
    if failed:
        sys.exit(1)


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
