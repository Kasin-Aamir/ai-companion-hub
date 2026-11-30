"""Retrieval metrics used by the harness (binary relevance, doc level)."""
from __future__ import annotations

import math


def _unique(ids: list[str]) -> list[str]:
    seen: set[str] = set()
    out: list[str] = []
    for i in ids:
        if i not in seen:
            seen.add(i)
            out.append(i)
    return out


def recall_at_k(retrieved: list[str], gold: list[str], k: int) -> float:
    if not gold:
        return 0.0
    top = set(_unique(retrieved)[:k])
    return len(top & set(gold)) / len(set(gold))


def hit_at_k(retrieved: list[str], gold: list[str], k: int) -> float:
    if not gold:
        return 0.0
    return 1.0 if set(_unique(retrieved)[:k]) & set(gold) else 0.0


def mrr(retrieved: list[str], gold: list[str]) -> float:
    if not gold:
        return 0.0
    target = set(gold)
    for rank, doc in enumerate(_unique(retrieved), start=1):
        if doc in target:
            return 1.0 / rank
    return 0.0


def ndcg_at_k(retrieved: list[str], gold: list[str], k: int = 10) -> float:
    if not gold:
        return 0.0
    target = set(gold)
    dcg = 0.0
    for rank, doc in enumerate(_unique(retrieved)[:k], start=1):
        if doc in target:
            dcg += 1.0 / math.log2(rank + 1)
    ideal = sum(1.0 / math.log2(i + 1) for i in range(1, min(len(target), k) + 1))
    return dcg / ideal if ideal else 0.0


def percentile(values: list[float], q: float) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    idx = max(0, min(len(ordered) - 1, int(round((q / 100.0) * (len(ordered) - 1)))))
    return float(ordered[idx])


def mean(values: list[float]) -> float:
    return sum(values) / len(values) if values else 0.0
