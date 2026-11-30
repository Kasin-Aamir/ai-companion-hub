"""Dev harness: serve both services in one process so the embedded Qdrant is shared.

Production runs the two ASGI apps in separate containers against a Qdrant server.
"""
from __future__ import annotations

import argparse
import socket
import threading
import time

import uvicorn

from .ingestion import app as ingestion_app
from .retrieval import app as retrieval_app


def _wait_port(port: int, timeout: float = 20.0) -> None:
    deadline = time.time() + timeout
    while time.time() < deadline:
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
            if s.connect_ex(("127.0.0.1", port)) == 0:
                return
        time.sleep(0.2)
    raise RuntimeError(f"port {port} did not open")


def _serve(app, port: int, name: str) -> threading.Thread:
    config = uvicorn.Config(app, host="127.0.0.1", port=port, log_level="warning")
    server = uvicorn.Server(config)
    thread = threading.Thread(target=server.run, name=name, daemon=True)
    thread.start()
    return thread


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--ingestion-port", type=int, default=8101)
    parser.add_argument("--retrieval-port", type=int, default=8100)
    args = parser.parse_args()

    _serve(ingestion_app.app, args.ingestion_port, "ingestion")
    _serve(retrieval_app.app, args.retrieval_port, "retrieval")
    _wait_port(args.ingestion_port)
    _wait_port(args.retrieval_port)
    print(f"rag dev server ready: ingestion={args.ingestion_port} retrieval={args.retrieval_port}", flush=True)
    try:
        while True:
            time.sleep(3600)
    except KeyboardInterrupt:
        print("stopping", flush=True)


if __name__ == "__main__":
    main()
