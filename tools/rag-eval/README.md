# RAG 评估工具

用于对比检索链路的离线评测子系统。它以 HTTP 客户端身份调用检索服务，输出可复现的报告。

- 数据集：问答用例与权限负样本。
- judge：规则判定或兼容 OpenAI 协议的模型服务；密钥只从环境变量读取。

## 快速开始

先按 `rag/README.md` 启动检索服务。

```bash
cd tools/rag-eval
export RAG_EVAL_BASE_URL="http://127.0.0.1:8100"
export RAG_EVAL_TOKEN="dev-token"
python -m runner.run --target local --judge rule --out reports/e1-local
```

启用模型 judge 时设置对应环境变量，密钥只存在于当前进程环境。
不配置密钥时 `--judge auto` 回落到规则判定，此时分数只用于验证链路。

离线自测不需要服务：

```bash
python -m runner.selftest
```

## 指标

| 层 | 调用 | 指标 |
|---|---|---|
| 检索 | `POST /api/v1/retrieval/search` | Recall@1/5/10、MRR、nDCG@10、HitRate@5、延迟分位 |
| 上下文 | `POST /api/v1/retrieval/context` | 注入字符、来源可追溯率、重复分块率 |
| 生成 | 规则或模型判定 | 必含信息覆盖率、拒答正确率、忠实度、相关性 |

消融开关 `--recall-mode both|vector|fts` 用于对比不同召回组合，需服务端支持对应参数。
权限负样本单独统计，出现泄漏时进程返回非零退出码。

## 目录

```
tools/rag-eval/
├── config/      目标与 judge 配置
├── datasets/    语料与题集
├── runner/      运行入口、指标、报告与自测
└── baselines/   基线结果
```

## 数据集规范

```json
{"qid":"Q001","category":"fact","question":"...","gold_doc_ids":["doc-001"],
 "must_include":["100"],"expect_abstain":false,"tenant":"public"}
```

权限样例使用 `forbidden_doc_ids` 标记不得返回的文档。

## 约定

- 更换 Embedding 后旧基线作废，需新建基线文件。
- 题集只追加；调整口径时升级文件名。
- 报告不进版本库，基线进版本库。
