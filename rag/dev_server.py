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


def _wait_port(port: int, host: str = "127.0.0.1", timeout: float = 120.0) -> None:
    deadline = time.time() + timeout
    while time.time() < deadline:
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
            if s.connect_ex((host, port)) == 0:
                return
        time.sleep(0.2)
    raise RuntimeError(f"port {port} did not open")


def _serve(app, host: str, port: int, name: str) -> threading.Thread:
    config = uvicorn.Config(app, host=host, port=port, log_level="warning")
    server = uvicorn.Server(config)
    thread = threading.Thread(target=server.run, name=name, daemon=True)
    thread.start()
    return thread


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--ingestion-port", type=int, default=8101)
    parser.add_argument("--retrieval-port", type=int, default=8100)
    parser.add_argument("--ingestion-host", default="127.0.0.1")
    parser.add_argument("--retrieval-host", default="127.0.0.1")
    args = parser.parse_args()

    _serve(ingestion_app.app, args.ingestion_host, args.ingestion_port, "ingestion")
    _serve(retrieval_app.app, args.retrieval_host, args.retrieval_port, "retrieval")

    def _probe_host(host: str) -> str:
        # 0.0.0.0 / :: 是绑定地址而不是可连接地址，探活统一走回环
        return "127.0.0.1" if host in ("0.0.0.0", "::", "") else host

    _wait_port(args.ingestion_port, _probe_host(args.ingestion_host))
    _wait_port(args.retrieval_port, _probe_host(args.retrieval_host))
    print(f"rag dev server ready: ingestion={args.ingestion_port} retrieval={args.retrieval_port}", flush=True)
    try:
        while True:
            time.sleep(3600)
    except KeyboardInterrupt:
        print("stopping", flush=True)


if __name__ == "__main__":
    main()
