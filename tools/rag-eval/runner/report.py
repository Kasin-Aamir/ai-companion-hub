"""Report rendering: Markdown for humans, JSON for baselines."""
from __future__ import annotations

import json
from datetime import datetime, timezone
from pathlib import Path


def _fmt(value, digits: int = 3) -> str:
    if value is None:
        return "-"
    if isinstance(value, float):
        return f"{value:.{digits}f}"
    return str(value)


def write_report(out_dir: Path, result: dict, baseline: dict | None) -> None:
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "summary.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    s = result["summary"]
    lines = [
        "# RAG 评估报告",
        "",
        f"- 时间：{result['meta']['finished_at']}",
        f"- 目标：{result['meta']['target']}（{result['meta'].get('base_url', 'offline')}）",
        f"- index_version：`{result['meta'].get('index_version', '')}`",
        f"- embedder：`{result['meta'].get('embedder', '')}`",
        f"- judge：`{result['meta'].get('judge', '')}`",
        f"- 用例：{s['total']}（问答 {s['qa_cases']} / 权限 {s['permission_cases']}）",
        "",
        "## 总体指标",
        "",
        "| 指标 | 值 |",
        "|---|---|",
        f"| Recall@1 | {_fmt(s['recall@1'])} |",
        f"| Recall@5 | {_fmt(s['recall@5'])} |",
        f"| Recall@10 | {_fmt(s['recall@10'])} |",
        f"| MRR | {_fmt(s['mrr'])} |",
        f"| nDCG@10 | {_fmt(s['ndcg@10'])} |",
        f"| HitRate@5 | {_fmt(s['hit@5'])} |",
        f"| 空结果率 | {_fmt(s['empty_rate'])} |",
        f"| 拒答正确率 | {_fmt(s['abstain_accuracy'])} |",
        f"| 权限泄漏 | {s['permission_leaks']} / {s['permission_cases']} |",
        f"| 延迟 P50 / P95 | {s['latency_p50_ms']}ms / {s['latency_p95_ms']}ms |",
        "",
        "## 分类",
        "",
        "| 类别 | 用例 | Recall@5 | MRR | 空结果率 |",
        "|---|---|---|---|---|",
    ]
    for cat, item in result["by_category"].items():
        lines.append(
            f"| {cat} | {item['count']} | {_fmt(item['recall@5'])} | {_fmt(item['mrr'])} | {_fmt(item['empty_rate'])} |"
        )
    paths = result.get("paths", {})
    if paths:
        counts = paths.get("counts", {})
        lines += [
            "",
            "## 召回路径",
            "",
            f"- 消融模式：`{paths.get('recall_mode', 'both')}`",
            f"- 命中路径分布：vector {counts.get('vector', 0)} / fts {counts.get('fts', 0)} / hybrid {counts.get('hybrid', 0)} / other {counts.get('other', 0)}",
            f"- 双路命中问题数：{paths.get('dual_hit_queries', 0)}",
        ]

    l2 = result.get("l2", {})
    lines += [
        "",
        "## 上下文层",
        "",
        f"- 平均注入字符：{l2.get('avg_chars', 0)}",
        f"- 来源可追溯率：{_fmt(l2.get('traceable_rate'))}",
        f"- 重复 chunk 率：{_fmt(l2.get('duplicate_rate'))}",
        "",
        "## 生成层",
        "",
    ]
    l3 = result.get("l3", {})
    if l3.get("cases", 0) == 0:
        lines.append("- 未执行（--judge none）")
    else:
        lines += [
            f"- judge 模式：`{l3.get('mode')}`，用例 {l3.get('cases')}",
            f"- must_include 覆盖率：{_fmt(l3.get('must_include'))}",
            f"- 拒答判定正确率：{_fmt(l3.get('abstain_ok'))}",
            f"- 忠实度均值：{_fmt(l3.get('faithfulness'))}",
            f"- 相关性均值：{_fmt(l3.get('relevance'))}",
        ]
        if l3.get("mode") == "rule":
            lines.append("- 注：rule 为抽取式占位判定，只验证链路，不代表生成质量。")

    failures = result.get("failures", [])
    lines += ["", "## 失败明细", ""]
    if not failures:
        lines.append("无")
    else:
        lines += ["| qid | 问题 | 原因 | 首位召回 |", "|---|---|---|---|"]
        for f in failures[:15]:
            lines.append(
                f"| {f['qid']} | {f['question'][:28]} | {f['reason']} | {f.get('top_doc', '-')} |"
            )

    if baseline:
        lines += ["", "## 基线对比", "", "| 指标 | 基线 | 本次 | 变化 |", "|---|---|---|---|"]
        for key in ("recall@5", "mrr", "ndcg@10", "abstain_accuracy"):
            old = baseline.get("summary", {}).get(key)
            new = s.get(key)
            if old is None or new is None:
                continue
            lines.append(f"| {key} | {_fmt(old)} | {_fmt(new)} | {new - old:+.3f} |")

    (out_dir / "report.md").write_text("\n".join(lines) + "\n", encoding="utf-8")


def load_baseline(path: Path | None) -> dict | None:
    if path and path.exists():
        return json.loads(path.read_text(encoding="utf-8"))
    return None


def now_iso() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")
