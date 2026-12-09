# RAG 评估（rag-eval）

QQbot 仓库内的 RAG 离线评测子系统。它不参与线上对话，只以 HTTP 客户端身份调用
`rag-retrieval`，跑完输出可对比的报告。

- 状态：**已跑通**（本地 BGE + MySQL + Qdrant 真实链路；线上形态已复跑，见下方基线）。
- 数据集：**65 题** = 55 条问答（`qa_v1.jsonl`）+ 10 条权限负样本（`permissions_v1.jsonl`）。
  - 问答 55 条：fact 20 / multi 10 / abstain 10 / exact 15（Q041–Q055，2026-12-05 补）。
  - 早期基线是 50 题（40 问答 + 10 权限）时测的；补题后的消融用 65 题口径，两套数字不要混用。
- judge：规则判定（离线）或千帆 GLM（需环境变量）；**key 不写入仓库**。

## 快速开始

服务需先按 `rag/README.md` 启动（8100/8101）。

```powershell
cd tools\rag-eval
$env:RAG_EVAL_BASE_URL = "http://127.0.0.1:8100"
$env:RAG_EVAL_TOKEN = "dev-token"
python -m runner.run --target local --judge rule --out reports\e1-local-bge --update-baseline
```

启用 GLM judge：

```powershell
$env:QIANFAN_API_KEY = "..."   # 只存在于当前进程环境
python -m runner.run --target local --judge openai --out reports\e1-judge
```

不设 key 时 `--judge auto` 回落 `rule`；报告会标注 `judge=rule`，
**该分数只验证链路，不能当生成质量结论**。

离线自测（不需要服务）：

```powershell
python -m runner.selftest
```

## 基线

**seed 语料（`datasets/seed/` 12 篇，2026-11-30，本地 BGE-small-zh-v1.5）**

| 指标 | 值 |
|---|---|
| 用例 | 50（fact 20 / multi 10 / abstain 10 / permission 10）——早期基线口径，现题库为 65 |
| Recall@1 | 0.883 |
| Recall@5 | 0.933 |
| MRR | 0.967 |
| nDCG@10 | 0.941 |
| 权限泄漏 | 0 / 10 |
| 拒答正确率 | 0.750 |
| P50 / P95 | 12ms / 15ms |

基线文件：`baselines/local_local-bge_v1.json`。失败集中在 multi 题"两个文档只召回一个"（Q023/Q025）
与 Q028 被词面闸门挡空。

**线上库现状（33 篇 / 371 chunk，全本地 + 本地重排，2026-12-03）**

| 配置 | Recall@5 | MRR | nDCG@10 | 权限泄漏 | P95 |
|---|---|---|---|---|---|
| 12 篇 · 无重排 | 0.933 | 0.967 | 0.941 | 0 | 18ms |
| 33 篇 · 无重排 | 0.933 | 0.911 | 0.900 | 0 | 25ms |
| **33 篇 · 本地重排（现状）** | **0.933** | **0.933** | **0.916** | **0** | 774ms |

⚠️ 这套题是针对 seed 12 篇出的，对线上扩库后的库只能反映"候选集变大 → 排序精度略降"，
**测不出新增文档的价值**；换库复跑请用 `--out` 另存，别覆盖基线。

**RRF 融合消融（2026-12-05，index_version=000057）**

服务端 `recall_mode=both|vector|fts` 支持按请求关掉某一路，评测侧 `--recall-mode` 透传，
同一库只变召回路即可对比。三组结果见 `reports/e4-ablation-summary.md`：

| 指标 | both | vector | fts |
|---|---|---|---|
| Recall@5 | 0.933 | 0.933 | 0.167 |
| MRR | 0.933 | 0.933 | 0.167 |
| nDCG@10 | 0.916 | 0.916 | 0.167 |
| P95 | 819ms | 624ms | 745ms |

结论：both 与 vector 指标完全一致，FTS 独有 gold 命中为 0——当时的 50 题测不出 RRF 融合的增益，
但题集对专名/精确 token 覆盖不足，**不能据此关掉 FTS**。逐题明细见三组报告。

**精确串消融（2026-12-05，65 题 = 问答 55（40 原题 + 15 精确串题）+ 权限 10，index_version=000057）**

补了 15 道精确串题（Q041-Q055，category=exact）：query 含专有名词/配置键/表名/IP:port，
FTS ngram 能精确命中，向量可能语义漂移。同一库、同一重排配置，只变 recall_mode：

| 指标 | both | vector | fts |
|---|---|---|---|
| Recall@5 | **0.956** | 0.933 | 0.444 |
| MRR | **0.885** | 0.844 | 0.374 |
| nDCG@10 | 0.892 | 0.856 | 0.392 |
| HitRate@5 | 0.978 | 0.956 | 0.444 |
| P95 | 24ms | 18ms | 8ms |

结论：精确串题上 FTS 带来真实增益。Q051（Tailscale `127.0.0.1:8100`）向量路完全漏掉、
FTS 独有命中 gold；8/16 道精确串题 top5 有变化。both > vector（+2.3pp recall@5）。
保留 FTS——自然语言题零代价，精确串查询不可替代。详见 `reports/e5-exact-ablation-summary.md`。

**重排消融（2026-12-05，65 题，index_version=000057）**

E5（无重排）vs E6（本地 ONNX INT8 重排，12 候选 / 192 token）：

| 指标 | both (无→有) | vector (无→有) | fts (无→有) |
|---|---|---|---|
| Recall@5 | 0.956 → 0.956 | 0.933 → 0.933 | 0.444 → 0.444 |
| MRR | 0.885 → **0.930** | 0.844 → **0.911** | 0.374 → **0.400** |
| nDCG@10 | 0.892 → **0.925** | 0.856 → **0.906** | 0.392 → **0.412** |
| P95 | 24ms → 1193ms | 18ms → 815ms | 8ms → 966ms |

重排提升排序质量（MRR +4.5~6.7pp，nDCG +3.3~5.0pp）但不提升召回（Recall@5 不变）。
代价 ~800-1200ms，bot 2500ms 超时内能兜住。vector-only 模式增益最大（重排替代 RRF 的排序工作）。
详见 `reports/e6-rerank-ablation-summary.md`。

## 目录

```
tools/rag-eval/
├─ config/
│  ├─ targets.json        # mock / local / staging
│  └─ judge.json          # 千帆 OpenAI 兼容端点（默认模型名占位，按控制台改）
├─ datasets/
│  ├─ seed/               # 12 篇灌库语料（含 2 篇私有文档）
│  └─ golden/
│     ├─ qa_v1.jsonl          # 55 题：事实 20 / 多跳 10 / 拒答 10 / 精确串 15
│     └─ permissions_v1.jsonl # 10 题：越权负样本
├─ runner/
│  ├─ run.py              # 入口
│  ├─ seed.py             # 灌库
│  ├─ targets.py          # HTTP / 离线词法 mock
│  ├─ metrics.py          # Recall / MRR / nDCG / 分位延迟
│  ├─ judge.py            # 规则 + LLM judge
│  ├─ report.py           # Markdown + JSON + 基线 diff
│  └─ selftest.py         # 指标单测 + 端到端冒烟
├─ baselines/
└─ reports/               # 不进 git
```

## 三层指标

| 层 | 调用 | 指标 |
|---|---|---|
| L1 检索 | `POST /api/v1/retrieval/search` | Recall@1/5/10、MRR、nDCG@10、HitRate@5、P50/P95 |
| L2 上下文 | `POST /api/v1/retrieval/context` | 注入字符、来源可追溯率、重复 chunk 率 |
| L3 生成 | 规则抽取 / GLM | must_include 覆盖率、拒答正确率、忠实度、相关性 |

消融开关：`--recall-mode both|vector|fts`（默认 both），需服务端支持 `recall_mode` 参数；
报告额外输出命中路径分布（vector/fts/hybrid）与双路命中问题数。

权限负样本单独统计，**泄漏率必须为 0**，否则退出码 2。

## 数据集规范

`qa_v1.jsonl`：

```json
{"qid":"Q001","category":"fact","question":"...","gold_doc_ids":["doc-001"],
 "must_include":["100"],"expect_abstain":false,"tenant":"public"}
```

`permissions_v1.jsonl`：

```json
{"qid":"P001","category":"permission","question":"...","tenant":"user:1001",
 "forbidden_doc_ids":["doc-p-002"]}
```

## 与被测服务的接口要求

检索响应需带：`index_version`、`trace_id`、`results[].chunk_id/doc_id/doc_version/score`。
上下文响应需带：`context`、`sources[].doc_id/version`。
`run.py` 记录 `index_version`，跨版本分数不可直接比较。

## 约定

- 换 embedding = 换系统：旧基线作废，新建 `baselines/*_v2.json`。
- 题集只追加；改口径就升 `qa_v2.jsonl`。
- 报告不进 git，基线进 git。
