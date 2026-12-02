# RAG 评估（rag-eval）

QQbot 仓库内的 RAG 离线评测子系统。它不参与线上对话，只以 HTTP 客户端身份调用
`rag-retrieval`，跑完输出可对比的报告。

- 状态：**已跑通**（本地 BGE + MySQL + Qdrant 真实链路；线上形态已复跑，见下方基线）。
- 数据集：50 题（40 条问答 + 10 条权限负样本）。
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
| 用例 | 50（fact 20 / multi 10 / abstain 10 / permission 10） |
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

## 目录

```
tools/rag-eval/
├─ config/
│  ├─ targets.json        # mock / local / staging
│  └─ judge.json          # 千帆 OpenAI 兼容端点（默认模型名占位，按控制台改）
├─ datasets/
│  ├─ seed/               # 12 篇灌库语料（含 2 篇私有文档）
│  └─ golden/
│     ├─ qa_v1.jsonl          # 40 题：事实 20 / 多跳 10 / 拒答 10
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
