"""Hidden autostart supervisor for the local RAG dev_server (pythonw, no console).

Why this exists:
  The logon entry used to be
    powershell -WindowStyle Hidden -Command "Start-Process 'rag\\start-home-b.bat' -WindowStyle Hidden"
  but cmd.exe ignores -WindowStyle Hidden for .bat files, so every logon popped a
  console window that also showed the crash-restart chatter.
  pythonw.exe has no console at all, so we supervise from here instead.

What it does (same contract as start-home-b.bat):
  * reads rag/.env.b (ASCII key=value, '#' comments, quotes stripped)
  * runs `python -m rag.dev_server` with stdout/stderr appended to rag/start-home-b.log
  * restarts 10s after any exit
  * single instance: if 127.0.0.1:8100 already accepts connections, exit immediately

ASCII-only file on purpose: it lives next to .env.b and is launched by path with a
non-ASCII user folder (%LOCALAPPDATA%), keep it free of CJK.
"""
from __future__ import annotations

import os
import socket
import subprocess
import sys
import time
from pathlib import Path

CREATE_NO_WINDOW = 0x08000000
RESTART_DELAY = 10


def repo_root() -> Path:
    # rag/scripts/rag-autostart.pyw -> repo root
    return Path(__file__).resolve().parents[2]


def load_env(path: Path) -> dict[str, str]:
    env: dict[str, str] = {}
    if not path.exists():
        return env
    for raw in path.read_text(encoding="ascii", errors="replace").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, _, value = line.partition("=")
        key = key.strip()
        value = value.strip().strip('"')
        if key:
            env[key] = value
    return env


def port_open(port: int) -> bool:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.settimeout(0.5)
        return sock.connect_ex(("127.0.0.1", port)) == 0


def main() -> int:
    root = repo_root()
    env_file = root / "rag" / ".env.b"
    if not env_file.exists():
        return 1

    cfg = load_env(env_file)
    retrieval_port = int(cfg.get("RAG_RETRIEVAL_PORT") or 8100)
    ingestion_port = cfg.get("RAG_INGESTION_PORT") or "8101"
    host = cfg.get("RAG_RETRIEVAL_HOST") or "127.0.0.1"

    if port_open(retrieval_port):
        return 0  # another instance already serves it

    child_env = os.environ.copy()
    child_env.update(cfg)
    python = Path(sys.executable).with_name("python.exe")  # pythonw -> python
    log_path = root / "rag" / "start-home-b.log"

    while True:
        with log_path.open("a", encoding="utf-8", errors="replace") as log:
            log.write(time.strftime("[%Y-%m-%d %H:%M:%S] [rag] supervisor: starting dev_server\n"))
            log.flush()
            proc = subprocess.Popen(
                [str(python), "-m", "rag.dev_server",
                 "--ingestion-port", str(ingestion_port),
                 "--retrieval-port", str(retrieval_port),
                 "--retrieval-host", str(host)],
                cwd=str(root),
                env=child_env,
                stdout=log,
                stderr=subprocess.STDOUT,
                creationflags=CREATE_NO_WINDOW,
            )
            proc.wait()
        with log_path.open("a", encoding="utf-8", errors="replace") as log:
            log.write(time.strftime("[%Y-%m-%d %H:%M:%S] [rag] supervisor: dev_server exited, "
                                    f"restart in {RESTART_DELAY}s\n"))
        time.sleep(RESTART_DELAY)


if __name__ == "__main__":
    sys.exit(main())
