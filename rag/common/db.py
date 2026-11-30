"""Database engine/session and schema bootstrap."""
from __future__ import annotations

import threading
from contextlib import contextmanager

from sqlalchemy import create_engine, select
from sqlalchemy.exc import OperationalError
from sqlalchemy.orm import Session, sessionmaker

from . import models
from .config import settings

_connect_args = {"check_same_thread": False} if settings.db_url.startswith("sqlite") else {}
engine = create_engine(
    settings.db_url,
    pool_pre_ping=True,
    future=True,
    connect_args=_connect_args,
)
SessionLocal = sessionmaker(bind=engine, expire_on_commit=False, future=True)


_init_lock = threading.Lock()
_initialized = False


def init_db() -> None:
    """Idempotent schema bootstrap; tolerant of two services starting at once."""
    global _initialized
    with _init_lock:
        if _initialized:
            return
        try:
            models.Base.metadata.create_all(engine)
        except OperationalError as exc:
            if "already exists" not in str(exc) and "1050" not in str(exc):
                raise
            models.Base.metadata.create_all(engine, checkfirst=True)
        with SessionLocal() as s:
            row = s.get(models.RagIndexState, "index_version")
            if row is None:
                s.add(models.RagIndexState(key="index_version", value="0"))
                s.add(models.RagIndexState(key="version_seq", value="0"))
                s.commit()
        _initialized = True


@contextmanager
def session_scope() -> Session:
    s = SessionLocal()
    try:
        yield s
        s.commit()
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def get_index_version(s: Session) -> str:
    row = s.get(models.RagIndexState, "index_version")
    return row.value if row else "0"


def bump_index_version(s: Session) -> str:
    seq_row = s.get(models.RagIndexState, "version_seq")
    seq = int(seq_row.value if seq_row else "0") + 1
    if seq_row is None:
        s.add(models.RagIndexState(key="version_seq", value=str(seq)))
    else:
        seq_row.value = str(seq)
    value = f"{seq:06d}"
    row = s.get(models.RagIndexState, "index_version")
    if row is None:
        s.add(models.RagIndexState(key="index_version", value=value))
    else:
        row.value = value
    return value


def pending_task_count(s: Session) -> int:
    stmt = select(models.RagTask).where(models.RagTask.status.in_(["pending", "running"]))
    return len(list(s.scalars(stmt)))
