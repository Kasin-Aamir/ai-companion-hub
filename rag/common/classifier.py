"""轻量决策分类器（2026-12-05）：消息进检索前先分类。

零成本路线：不复用云端、不下载新模型——直接复用线上已常驻的 BGE-small
ONNX embedder，把每个类别预先 embed 成质心，查询向量与之比余弦。
CPU 上约 5~15ms，相对检索 p95=774ms 可忽略。

决策面（用户定案「两者都要」）：
1. need_rag：这条消息要不要注入知识库上下文（闲聊直接跳过检索，省整段 774ms）；
2. topic：粗分类标签（chat / knowledge / command / other），随 /context 响应
   带出，供 bot 侧未来接线（当前 bot 路由仍是正则，分类不介入）。

铁律（降级死命令）：
- 分类器任何异常/超时 → need_rag=True（默认检索），source="degraded"，
  绝不因为分类器挂了而阻断检索；
- need_rag=False 只允许在高置信时给出（chat 质心余弦 >= 阈值），
  低置信一律按需要检索处理——宁可多检索，不可漏注入。
"""
from __future__ import annotations

import logging
import threading
from dataclasses import dataclass

from ..ingestion.service import embedder
from .config import settings

log = logging.getLogger("rag.classifier")

# 质心语料：每个类别若干条覆盖该类别典型表达的例句（手写，够用即可）
# chat：问候/闲聊/日常寒暄，不需要任何知识库上下文
# knowledge：技术/知识类问句，需要注入
# command：指令前缀（bot 侧正则已拦，这里只做粗标签兜底）
# other：兜底类，不参与决策（按需要检索处理）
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
    confidence: float  # 最佳类别质心余弦
    source: str  # centroid / degraded / disabled


class CentroidClassifier:
    """BGE 质心分类器：例句 embed 一次缓存常驻，查询比余弦。"""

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
        try:
            self._ensure()
            q = self._embed.embed_query(text)
            best_topic, best_score = "other", 0.0
            for topic, centroid in self._centroids.items():
                score = _cosine(q, centroid)
                if score > best_score:
                    best_topic, best_score = topic, score
            # 只有「明显是闲聊」才跳过检索；knowledge/command/other 一律检索
            need_rag = not (best_topic == "chat" and best_score >= self._threshold)
            return Decision(need_rag, best_topic, best_score, "centroid")
        except Exception as exc:  # noqa: BLE001 - 分类是增益项，失败必须降级为默认检索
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
    """惰性构建单例；分类器关闭时返回 None（调用方按默认检索处理）。"""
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
    """统一入口：任何情况都返回可用 Decision，永不抛异常。"""
    clf = build_classifier()
    if clf is None:
        return Decision(True, "other", 0.0, "disabled")
    return clf.classify(text)
