# RAG 评测（rag-eval）

对 `rag-retrieval` / `rag-ingestion` 做离线评测的轻量工具：喂题集、跑检索、算指标、出可对比的 Markdown/JSON 报告。只走 HTTP，不依赖服务端代码。

## 能测什么

- **检索质量**：Recall@1/5/10、MRR、nDCG@10、HitRate@5、P50/P95 延迟
- **权限隔离**：越权问题是否召回了不该看的文档（`permissions_v1.jsonl`）
- **问答质量**（可选）：把检索上下文交给 LLM 判分，或只做 `must_include` 规则校验
- **消融对比**：`--recall-mode both|vector|fts` 单开某一路召回，看混合检索到底有没有用

## 目录

```
tools/rag-eval/
├── config/
│   ├── targets.json        # mock / local / staging 三种被测目标
│   └── judge.json          # OpenAI 兼容判分端点（key 只读环境变量）
├── datasets/
│   ├── seed/               # 灌库用的示例文档
│   └── golden/
│       ├── qa_v1.jsonl          # 问答题集（fact / multi / abstain / exact）
│       └── permissions_v1.jsonl # 越权题集
├── runner/
│   ├── run.py              # 入口：跑题、算分、出报告
│   ├── seed.py             # 把 datasets/seed 灌进知识库
│   ├── targets.py          # HTTP 目标 + 离线词面 mock
│   ├── metrics.py          # Recall / MRR / nDCG / 分位延迟
│   ├── judge.py            # 规则判分 + LLM judge
│   ├── report.py           # Markdown / JSON / 基线 diff
│   └── selftest.py         # 指标单测 + 端到端冒烟
├── baselines/              # 你自己生成的基线（默认不入库）
└── reports/                # 跑分产物（已 gitignore）
```

## 快速开始

离线冒烟，不需要任何服务：

```bash
cd tools/rag-eval
python -m runner.selftest
```

对着本地 RAG 服务跑：

```powershell
$env:RAG_EVAL_BASE_URL = "http://127.0.0.1:8100"
$env:RAG_EVAL_TOKEN    = "your-token"
python -m runner.run --target local --judge rule --out reports\local
```

`config/targets.json` 里有三档：

- `mock`：纯本地词面匹配，用来验证指标代码本身，不代表语义质量
- `local` / `staging`：真实 HTTP 服务，需要 token（从环境变量读，不落盘）

## 题集格式

`datasets/golden/qa_v1.jsonl`，一行一题：

```json
{"qid":"Q001","category":"fact","question":"...","gold_doc_ids":["doc-001"],
 "must_include":["100"],"expect_abstain":false,"tenant":"public"}
```

`category` 建议覆盖四类：`fact`（单点事实）、`multi`（跨文档）、`abstain`（库里没有，应拒答）、`exact`（专名/编号/IP:port 这类精确串）。

`permissions_v1.jsonl` 用来测隔离，一行一题：

```json
{"qid":"P001","category":"permission","question":"...","tenant":"user:1001",
 "forbidden_doc_ids":["doc-p-002"]}
```

要求 `tenant=user:x` 的查询不得召回 `forbidden_doc_ids`，统计里叫「越权泄漏」。

## 判分

默认 `--judge rule`：只校验 `must_include` 是否出现、`abstain` 是否拒答，不花钱、可离线复现。

需要语义打分时用 `--judge openai`：接口、模型、key 环境变量名都在 `config/judge.json` 里配，任何 OpenAI 兼容端点都行。**Key 只从环境变量读，不要写进这个文件。** 没配 key 时 `auto` 会回落到 `rule`。

## 生成你自己的基线

```bash
python -m runner.run --target local --judge rule --out reports/base --update-baseline
```

基线写到 `baselines/`，下次跑会自动做指标 diff。仓库里不带任何预置分数：换 embedding、换切块策略、换语料，分数都不可比，请各自建基线。

## 被测服务需要返回什么

- 检索响应：`index_version`、`trace_id`、`results[].chunk_id/doc_id/doc_version/score`
- 上下文响应：`context`、`sources[].doc_id/version`

`run.py` 会记录 `index_version`，索引版本不同的两次结果不应直接比较。

## 约定

- 换 embedding、换分块、换语料 → 新建 `baselines/*_v2.json`，不要覆盖旧基线
- 题集只追加，改口径时升版本（`qa_v2.jsonl`）
- `reports/` 不入库，需要长期保留的结论请单独整理成文档