"""Unit tests for the read-only knowledge browsing layer (sqlite-backed)."""
from __future__ import annotations

import sys
import unittest
from contextlib import contextmanager
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from sqlalchemy import create_engine  # noqa: E402
from sqlalchemy.orm import sessionmaker  # noqa: E402

from rag.common import models  # noqa: E402
from rag.retrieval import knowledge  # noqa: E402


class KnowledgeBrowseTest(unittest.TestCase):
    def setUp(self) -> None:
        self.engine = create_engine(
            "sqlite:///:memory:", future=True, connect_args={"check_same_thread": False}
        )
        models.Base.metadata.create_all(self.engine)
        self.Session = sessionmaker(bind=self.engine, expire_on_commit=False, future=True)
        with self.Session() as s:
            s.add(models.RagDocument(id="doc-001", title="许愿墙", source="doc-001.md",
                                     tenant="public", visibility="public", status="ready"))
            s.add(models.RagDocument(id="doc-p-001", title="私人偏好", source="doc-p-001.md",
                                     tenant="user:1001", visibility="private", status="ready"))
            s.add(models.RagDocument(id="doc-gone", title="已删除", deleted=True))
            s.add(models.RagChunk(id="c1", doc_id="doc-001", ordinal=1, text="许愿内容最多 100 字"))
            s.add(models.RagChunk(id="c2", doc_id="doc-001", ordinal=2, text="第二条"))
            s.add(models.RagChunk(id="cp1", doc_id="doc-p-001", ordinal=1, text="私人内容"))
            s.add(models.RagIndexState(key="index_version", value="000012"))
            s.commit()

        @contextmanager
        def scope():
            s = self.Session()
            try:
                yield s
                s.commit()
            except Exception:
                s.rollback()
                raise
            finally:
                s.close()

        self._scope_patch = mock.patch("rag.common.db.session_scope", scope)
        self._scope_patch.start()

    def tearDown(self) -> None:
        self._scope_patch.stop()
        self.engine.dispose()

    def test_list_excludes_deleted_and_counts_chunks(self) -> None:
        data = knowledge.list_documents()
        self.assertEqual(data["total"], 2)
        ids = [d["id"] for d in data["documents"]]
        self.assertNotIn("doc-gone", ids)
        counts = {d["id"]: d["chunks"] for d in data["documents"]}
        self.assertEqual(counts["doc-001"], 2)
        self.assertEqual(data["index_version"], "000012")
        self.assertIn("user:1001", data["tenants"])

    def test_list_filters_by_tenant(self) -> None:
        data = knowledge.list_documents(tenant="user:1001")
        self.assertEqual([d["id"] for d in data["documents"]], ["doc-p-001"])

    def test_list_filters_by_keyword(self) -> None:
        self.assertEqual([d["id"] for d in knowledge.list_documents(query="许愿")["documents"]],
                         ["doc-001"])
        self.assertEqual(knowledge.list_documents(query="p-")["total"], 1)

    def test_get_document_returns_ordered_chunks(self) -> None:
        found = knowledge.get_document("doc-001")
        self.assertIsNotNone(found)
        self.assertEqual(found["document"]["chunks"], 2)
        self.assertEqual([c["ordinal"] for c in found["chunks"]], [1, 2])
        self.assertEqual(found["chunks"][0]["id"], "c1")

    def test_get_document_missing_or_deleted(self) -> None:
        self.assertIsNone(knowledge.get_document("nope"))
        self.assertIsNone(knowledge.get_document("doc-gone"))

    def test_stats_reports_counts_and_tolerates_vector_failure(self) -> None:
        class FakeEmbedder:
            name = "fake-bge"

        with mock.patch.object(knowledge, "embedder", lambda: FakeEmbedder()), \
                mock.patch.object(knowledge.vector, "count", return_value=3):
            s = knowledge.stats()
        self.assertEqual(s["documents"], 2)
        self.assertEqual(s["chunks"], 3)
        self.assertEqual(s["vector_points"], 3)
        self.assertEqual(s["embedder"], "fake-bge")
        self.assertEqual(s["index_version"], "000012")

        with mock.patch.object(knowledge, "embedder", lambda: FakeEmbedder()), \
                mock.patch.object(knowledge.vector, "count", side_effect=RuntimeError("down")):
            s = knowledge.stats()
        self.assertEqual(s["vector_points"], -1)


if __name__ == "__main__":
    unittest.main(verbosity=2)