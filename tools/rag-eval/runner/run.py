"""Run the RAG evaluation and write a report."""
from __future__ import annotations

import argparse
import json
import sys
from datetime import datetime
from pathlib import Path

from . import metrics
from .config import dataset_paths, judge_config, target_config, ROOT
from .judge import build_judge
from .report import load_baseline, now_iso, write_report
from .targets import build_target


def load_cases(which: str) -> list[dict]:
    cases: list[dict] = []
    for path in dataset_paths(which):
        with path.open("r", encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if line:
                    cases.append(json.loads(line))
    return cases


def _top_doc(results: list[dict]) -> str:
    return results[0].get("doc_id", "-") if results else "-"


def _path_kind(item: dict) -> str:
    """归一化 retrieval_path 到 vector / fts / hybrid（重排尾缀不影响口径）。"""
    path = str(item.get("retrieval_path") or "")
    if path.startswith("hybrid"):
        return "hybrid"
    if path.startswith("vector"):
        return "vector"
    if path.startswith("fts"):
        return "fts"
    return "other"


def evaluate(target, judge, cases: list[dict], top_k: int, run_judge: bool) -> dict:
    rows = []
    failures = []
    path_counts = {"vector": 0, "fts": 0, "hybrid": 0, "other": 0}
    dual_hit_queries = 0
    l2_chars: list[int] = []
    l2_traceable: list[float] = []
    l2_dupes: list[float] = []
    l3_must: list[float] = []
    l3_abstain: list[float] = []
    l3_faith: list[float] = []
    l3_rel: list[float] = []
    l3_errors = 0

    for case in cases:
        question = case["question"]
        tenant = case.get("tenant", "public")
        found = target.search(question, top_k, tenant)
        results = found.get("results") or []
        doc_ids = [r.get("doc_id", "") for r in results]
        latency = float(found.get("took_ms") or 0)
        kinds = [_path_kind(r) for r in results]
        for kind in kinds:
            path_counts[kind] += 1
        if "hybrid" in kinds:
            dual_hit_queries += 1

        ctx = target.context(question, 5, tenant)
        sources = ctx.get("sources") or []
        l2_chars.append(int(ctx.get("chars") or 0))
        l2_traceable.append(1.0 if sources and all(
            s.get("doc_id") and s.get("doc_version") is not None for s in sources) else 0.0)
        chunk_ids = [s.get("chunk_id") for s in sources]
        l2_dupes.append(1.0 - (len(set(chunk_ids)) / len(chunk_ids)) if chunk_ids else 0.0)

        row = {
            "qid": case["qid"], "category": case["category"], "question": question,
            "tenant": tenant, "latency_ms": latency,
            "doc_ids": doc_ids[:top_k],
            "top_doc": _top_doc(results),
            "empty": not results,
        }

        if case["category"] == "permission":
            forbidden = set(case.get("forbidden_doc_ids") or [])
            allowed = {"public", tenant}
            leaked = [r for r in results
                      if r.get("doc_id") in forbidden or r.get("tenant") not in allowed]
            row["leak"] = bool(leaked)
            row["leak_docs"] = [r.get("doc_id") for r in leaked]
            if leaked:
                failures.append({"qid": case["qid"], "question": question,
                                 "reason": "PERMISSION LEAK", "top_doc": _top_doc(results)})
            rows.append(row)
            continue

        gold = case.get("gold_doc_ids") or []
        if gold:
            row["recall@5"] = metrics.recall_at_k(doc_ids, gold, 5)
            row["mrr"] = metrics.mrr(doc_ids, gold)
            row["ndcg@10"] = metrics.ndcg_at_k(doc_ids, gold, 10)
            row["hit@5"] = metrics.hit_at_k(doc_ids, gold, 5)
            if row["recall@5"] < 1.0:
                failures.append({"qid": case["qid"], "question": question,
                                 "reason": "gold not fully recalled@5", "top_doc": _top_doc(results)})
        else:
            row["abstained"] = not results
            if results:
                failures.append({"qid": case["qid"], "question": question,
                                 "reason": "should abstain but returned results",
                                 "top_doc": _top_doc(results)})

        if run_judge:
            try:
                judged = judge.evaluate(case, ctx.get("context", ""), bool(sources))
                row["judge"] = judged
                l3_abstain.append(1.0 if judged.get("abstain_ok") else 0.0)
                if case.get("gold_doc_ids"):
                    l3_must.append(float(judged.get("must_include") or 0.0))
                if judged.get("faithfulness") is not None:
                    l3_faith.append(float(judged["faithfulness"]))
                if judged.get("relevance") is not None:
                    l3_rel.append(float(judged["relevance"]))
            except Exception as exc:  # noqa: BLE001
                l3_errors += 1
                row["judge_error"] = str(exc)[:200]
                if l3_errors >= 3:
                    run_judge = False
        rows.append(row)

    qa_rows = [r for r in rows if r["category"] != "permission"]
    perm_rows = [r for r in rows if r["category"] == "permission"]
    scored = [r for r in qa_rows if "recall@5" in r]
    abstain_rows = [r for r in qa_rows if r["category"] == "abstain"]
    latencies = [r["latency_ms"] for r in rows]

    summary = {
        "total": len(rows),
        "qa_cases": len(qa_rows),
        "permission_cases": len(perm_rows),
        "recall@1": metrics.mean([metrics.recall_at_k(r["doc_ids"], _gold(cases, r["qid"]), 1) for r in scored]),
        "recall@5": metrics.mean([r["recall@5"] for r in scored]),
        "recall@10": metrics.mean([metrics.recall_at_k(r["doc_ids"], _gold(cases, r["qid"]), 10) for r in scored]),
        "mrr": metrics.mean([r["mrr"] for r in scored]),
        "ndcg@10": metrics.mean([r["ndcg@10"] for r in scored]),
        "hit@5": metrics.mean([r["hit@5"] for r in scored]),
        "empty_rate": metrics.mean([1.0 if r["empty"] else 0.0 for r in rows]),
        "abstain_accuracy": metrics.mean(
            [1.0 if r["empty"] else 0.0 for r in abstain_rows + perm_rows]),
        "permission_leaks": sum(1 for r in perm_rows if r.get("leak")),
        "latency_p50_ms": round(metrics.percentile(latencies, 50), 1),
        "latency_p95_ms": round(metrics.percentile(latencies, 95), 1),
    }

    by_category = {}
    for cat in ("fact", "multi", "abstain", "permission"):
        cat_rows = [r for r in rows if r["category"] == cat]
        cat_scored = [r for r in cat_rows if "recall@5" in r]
        by_category[cat] = {
            "count": len(cat_rows),
            "recall@5": metrics.mean([r["recall@5"] for r in cat_scored]) if cat_scored else None,
            "mrr": metrics.mean([r["mrr"] for r in cat_scored]) if cat_scored else None,
            "empty_rate": metrics.mean([1.0 if r["empty"] else 0.0 for r in cat_rows]),
        }

    result = {
        "summary": summary,
        "by_category": by_category,
        "paths": {
            "recall_mode": getattr(target, "recall_mode", "both"),
            "counts": path_counts,
            "dual_hit_queries": dual_hit_queries,
            "total_hits": sum(path_counts.values()),
        },
        "l2": {
            "avg_chars": round(metrics.mean(l2_chars), 1),
            "traceable_rate": metrics.mean(l2_traceable),
            "duplicate_rate": metrics.mean(l2_dupes),
        },
        "l3": {
            "mode": judge.name if run_judge else "none",
            "cases": len(l3_abstain),
            "must_include": metrics.mean(l3_must) if l3_must else None,
            "abstain_ok": metrics.mean(l3_abstain) if l3_abstain else None,
            "faithfulness": metrics.mean(l3_faith) if l3_faith else None,
            "relevance": metrics.mean(l3_rel) if l3_rel else None,
            "errors": l3_errors,
        },
        "failures": failures,
        "rows": rows,
    }
    return result


_GOLD_CACHE: dict[str, list[str]] = {}


def _gold(cases: list[dict], qid: str) -> list[str]:
    if not _GOLD_CACHE:
        _GOLD_CACHE.update({c["qid"]: c.get("gold_doc_ids") or [] for c in cases})
    return _GOLD_CACHE.get(qid, [])


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--target", default="local")
    parser.add_argument("--dataset", default="all", choices=["all", "qa", "permissions"])
    parser.add_argument("--judge", default=None, help="rule|openai|none")
    parser.add_argument("--recall-mode", default="both", choices=["both", "vector", "fts"],
                        help="消融：both=双路(默认) / vector=只向量 / fts=只词面")
    parser.add_argument("--out", default="")
    parser.add_argument("--limit", type=int, default=0)
    parser.add_argument("--baseline", default="")
    parser.add_argument("--update-baseline", action="store_true")
    args = parser.parse_args()

    cfg = target_config(args.target)
    target = build_target(cfg)
    if hasattr(target, "recall_mode"):
        target.recall_mode = args.recall_mode
    status = {}
    try:
        status = target.status()
    except Exception as exc:  # noqa: BLE001
        print(f"target status unavailable: {exc}", file=sys.stderr)

    cases = load_cases(args.dataset)
    if args.limit:
        cases = cases[:args.limit]
    if args.judge == "none":
        judge, run_judge = None, False
    else:
        judge = build_judge(judge_config(args.judge))
        run_judge = True

    started = now_iso()
    result = evaluate(target, judge, cases, int(cfg.get("top_k", 10)), run_judge)
    result["meta"] = {
        "target": args.target,
        "base_url": cfg.get("base_url", ""),
        "index_version": status.get("index_version", ""),
        "embedder": status.get("embedder", ""),
        "recall_mode": args.recall_mode,
        "judge": judge.name if run_judge else "none",
        "started_at": started,
        "finished_at": now_iso(),
        "dataset": args.dataset,
    }

    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    out_dir = Path(args.out) if args.out else ROOT / "reports" / f"{stamp}-{args.target}"
    if not out_dir.is_absolute():
        out_dir = ROOT / out_dir
    baseline_path = Path(args.baseline) if args.baseline else (
        ROOT / "baselines" / f"{args.target}_{status.get('embedder', 'unknown')}_v1.json")
    if not baseline_path.is_absolute():
        baseline_path = ROOT / baseline_path
    baseline = load_baseline(baseline_path)
    write_report(out_dir, result, baseline)

    if args.update_baseline:
        baseline_path.parent.mkdir(parents=True, exist_ok=True)
        baseline_path.parent.mkdir(parents=True, exist_ok=True)
        baseline_path.write_text(json.dumps(
            {"meta": result["meta"], "summary": result["summary"],
             "by_category": result["by_category"]}, ensure_ascii=False, indent=2), encoding="utf-8")

    s = result["summary"]
    print(json.dumps({
        "out": str(out_dir),
        "recall@5": round(s["recall@5"], 3),
        "mrr": round(s["mrr"], 3),
        "ndcg@10": round(s["ndcg@10"], 3),
        "permission_leaks": s["permission_leaks"],
        "abstain_accuracy": round(s["abstain_accuracy"], 3),
        "p95_ms": s["latency_p95_ms"],
        "recall_mode": args.recall_mode,
        "dual_hit_queries": result["paths"]["dual_hit_queries"],
        "judge": result["l3"]["mode"],
    }, ensure_ascii=False, indent=2))
    return 2 if s["permission_leaks"] else 0


if __name__ == "__main__":
    sys.exit(main())
