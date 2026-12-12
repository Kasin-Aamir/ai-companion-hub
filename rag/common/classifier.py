"""检索决策分类器。

用少量示例句做向量相似度判断，避免每轮对话都为「要不要查知识库」付一次模型调用；
判定异常或置信度不足时一律回落默认策略，不阻断对话。"""

from __future__ import annotations

import logging
import threading
from dataclasses import dataclass

from ..ingestion.service import embedder
from .config import settings

log = logging.getLogger("rag.classifier")

TOPIC_EXAMPLES: dict[str, list[str]] = {
    "chat": [
        "在吗",
        "你好呀",
        "今天天气怎么样",
        "吃了吗",
        "哈哈哈",
        "晚安",
        "早安",
        "你今天开心吗",
        "好无聊陪我聊聊天",
        "在干嘛呢",
    ],
    "knowledge": [
        "部署手册在哪",
        "生图用哪个端口",
        "知识库怎么更新",
        "检索延迟怎么优化",
        "LoRA 训练流程是什么",
        "Rerank 超时了怎么办",
        "向量库用的什么",
        "这个报错是什么意思",
    ],
    "command": [
        "许愿今天发财",
        "戳一下幽幽",
        "回忆杀来一条",
        "今天运势怎么样",
        "今天吃什么",
    ],
}


@dataclass


class Decision:
    need_rag: bool
    topic: str
    confidence: float
    source: str


class CentroidClassifier:

    name = "centroid-bge"

    def __init__(self, embed, examples: dict[str, list[str]], chat_threshold: float) -> None:
        self._embed = embed
        self._examples = examples
        self._threshold = chat_threshold
        self._centroids: dict[str, list[float]] = {}
        self._lock = threading.Lock()
        self._ready = False

    def _ensure(self) -> None:
        if self._ready:
            return
        with self._lock:
            if self._ready:
                return
            emb = self._embed
            for topic, lines in self._examples.items():
                vecs = [emb.embed_query(t) for t in lines]
                self._centroids[topic] = _mean_vector(vecs)
            self._ready = True
            log.info("classifier centroids ready: %s", sorted(self._centroids))

    def classify(self, text: str) -> Decision:
        """按与各主题质心的余弦相似度做判定。

        只有明确判成闲聊且置信度足够时才跳过检索；判定过程出任何异常都回落到
        「需要检索」，宁可多查一次，也不要在用户真问资料时给出无依据的回答。
        """
        try:
            self._ensure()
            q = self._embed.embed_query(text)
            best_topic, best_score = "other", 0.0
            for topic, centroid in self._centroids.items():
                score = _cosine(q, centroid)
                if score > best_score:
                    best_topic, best_score = topic, score

            # 只有「明确判成闲聊、且置信度过线」才跳过检索。
            # 其它主题（other）一律去查：分类器不认识的话题往往正是需要资料的话题。
            need_rag = not (best_topic == "chat" and best_score >= self._threshold)
            return Decision(need_rag, best_topic, best_score, "centroid")
        except Exception as exc:
            log.warning("classifier failed (%s) — defaulting need_rag=True", exc)
            return Decision(True, "other", 0.0, "degraded")


def _mean_vector(vecs: list[list[float]]) -> list[float]:
    dim = len(vecs[0])
    out = [sum(v[i] for v in vecs) / len(vecs) for i in range(dim)]
    norm = sum(x * x for x in out) ** 0.5 or 1.0
    return [x / norm for x in out]


def _cosine(a: list[float], b: list[float]) -> float:
    dot = sum(x * y for x, y in zip(a, b))
    na = sum(x * x for x in a) ** 0.5 or 1.0
    nb = sum(y * y for y in b) ** 0.5 or 1.0
    return dot / (na * nb)

_classifier = None
_classifier_lock = threading.Lock()


def build_classifier() -> CentroidClassifier | None:
    global _classifier
    if not settings.classifier_enabled:
        return None
    with _classifier_lock:
        if _classifier is None:
            _classifier = CentroidClassifier(
                embedder(), TOPIC_EXAMPLES, settings.classifier_chat_threshold
            )
        return _classifier


def classify_query(text: str) -> Decision:
    clf = build_classifier()
    if clf is None:
        return Decision(True, "other", 0.0, "disabled")
    return clf.classify(text)
