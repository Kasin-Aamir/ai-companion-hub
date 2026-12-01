"""Unit tests for parsing, chunking, embedding and the lexical relevance gate."""
from __future__ import annotations

import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from rag.common.chunker import make_chunks, split_text  # noqa: E402
from rag.common.embedding import HashEmbedder, LocalBgeEmbedder, OnnxBgeEmbedder  # noqa: E402
from rag.common.parser import normalize  # noqa: E402

MODEL_DIR = ROOT / "data" / "models" / "bge-small-zh-v1.5"
ONNX_DIR = ROOT / "data" / "models" / "bge-small-zh-v1.5-onnx"


class ChunkerTest(unittest.TestCase):
    def test_split_respects_paragraphs_and_size(self) -> None:
        text = "\n\n".join(["第一段" * 10, "第二段" * 60, "第三段" * 10])
        pieces = split_text(text, size=120, overlap=20)
        self.assertGreaterEqual(len(pieces), 2)
        self.assertTrue(all(len(p) <= 140 for p in pieces))

    def test_chunk_ordinals_are_stable(self) -> None:
        chunks = make_chunks("A" * 50 + "\n\n" + "B" * 50, size=60, overlap=10)
        self.assertEqual([c.ordinal for c in chunks], list(range(1, len(chunks) + 1)))
        again = make_chunks("A" * 50 + "\n\n" + "B" * 50, size=60, overlap=10)
        self.assertEqual([c.content_hash for c in chunks], [c.content_hash for c in again])

    def test_normalize_collapses_blank_lines(self) -> None:
        self.assertEqual(normalize("a\r\n\r\n\r\n\r\nb\x00"), "a\n\nb")


class EmbedderTest(unittest.TestCase):
    def test_hash_embedder_is_deterministic(self) -> None:
        emb = HashEmbedder(64)
        a = emb.embed(["许愿墙"])[0]
        b = emb.embed(["许愿墙"])[0]
        self.assertEqual(a, b)
        self.assertAlmostEqual(sum(x * x for x in a), 1.0, places=5)

    @unittest.skipUnless(MODEL_DIR.is_dir(), "local BGE model not downloaded")
    def test_local_bge_ranks_related_above_unrelated(self) -> None:
        emb = LocalBgeEmbedder(str(MODEL_DIR))
        self.assertEqual(emb.dim, 512)
        query = emb.embed_query("许愿内容最多多少字")
        related = emb.embed_documents(["许愿内容最长 100 个字符。"])[0]
        unrelated = emb.embed_documents(["生图服务使用 9188 端口。"])[0]
        sim = lambda a, b: sum(x * y for x, y in zip(a, b))  # noqa: E731
        self.assertGreater(sim(query, related), sim(query, unrelated) + 0.05)

    @unittest.skipUnless(
        (ONNX_DIR / "model.onnx").is_file() and (ONNX_DIR / "tokenizer.json").is_file(),
        "onnx model not exported",
    )
    def test_onnx_bge_matches_shape_and_ranks(self) -> None:
        emb = OnnxBgeEmbedder(str(ONNX_DIR))
        self.assertEqual(emb.dim, 512)
        query = emb.embed_query("许愿内容最多多少字")
        self.assertAlmostEqual(sum(x * x for x in query), 1.0, places=4)
        related = emb.embed_documents(["许愿内容最长 100 个字符。"])[0]
        unrelated = emb.embed_documents(["生图服务使用 9188 端口。"])[0]
        sim = lambda a, b: sum(x * y for x, y in zip(a, b))  # noqa: E731
        self.assertGreater(sim(query, related), sim(query, unrelated) + 0.05)

    @unittest.skipUnless(
        MODEL_DIR.is_dir()
        and (ONNX_DIR / "model.onnx").is_file()
        and (ONNX_DIR / "tokenizer.json").is_file(),
        "torch or onnx model missing",
    )
    def test_onnx_close_to_torch(self) -> None:
        torch_emb = LocalBgeEmbedder(str(MODEL_DIR))
        onnx_emb = OnnxBgeEmbedder(str(ONNX_DIR))
        text = "生图服务使用 9188 端口。"
        a = torch_emb.embed_documents([text])[0]
        b = onnx_emb.embed_documents([text])[0]
        self.assertGreater(sum(x * y for x, y in zip(a, b)), 0.98)


if __name__ == "__main__":
    unittest.main(verbosity=2)
