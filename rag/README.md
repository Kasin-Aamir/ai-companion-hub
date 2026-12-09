# RAG：rag-ingestion / rag-retrieval

给 bot 提供文档检索的独立 Python 服务，拆成两个角色：

- **ingestion（8101）**：解析 md/txt/pdf/docx → 切块 → 去重 → embedding → 写 MySQL 元数据与向量库，附带任务状态与候选知识管理
- **retrieval（8100）**：查询向量化 → 租户过滤 → 向量召回 + MySQL ngram FTS 词面召回 → RRF 融合 → 可选重排 → 上下文拼装

```
bot (RagContextClient)
   │  POST /api/v1/retrieval/context   X-RAG-Token
   ▼
retrieval :8100 ── 向量 + 词面双路召回 ── RRF ── 可选重排 ── 上下文
   │
   ├─ MySQL：文档 / 版本 / 租户 / ngram FTS 索引
   └─ Qdrant：向量（默认嵌入式目录，无需额外服务）
   ▲
   │  写入
ingestion :8101 ── 解析 / 切块 / 去重 / embedding
```

## 部署形态

1. **单进程（默认推荐）**：`python -m rag.dev_server`，同一进程同时挂载 8100 与 8101。Qdrant 嵌入式模式不支持多进程并发访问，所以默认不拆。
2. **分离部署**：ingestion 与 retrieval 各跑一个进程/容器，共享同一个 MySQL 与 Qdrant；两边 `RAG_TOKEN` 必须一致。

## 快速开始

```powershell
python -m pip install -r rag\requirements.txt
python rag\scripts\download_embed_model.py

Copy-Item rag\.env.b.example rag\.env.b     # 填 RAG_DB_URL / RAG_TOKEN
python -m rag.dev_server
```

- 没配 `RAG_DB_URL` 时回落到 SQLite（`data/rag/rag.db`），只适合本地调试与单测
- 首次启动会自动建表
- 入口页：`http://127.0.0.1:8100/ui`（只读知识库浏览）

## API

所有接口用 `X-RAG-Token` 校验；`RAG_TOKEN` 留空时不校验（仅限本机）。

**ingestion :8101**

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/v1/documents` | 提交文档（文本或路径） |
| POST | `/api/v1/documents/upload` | 上传文件 |
| GET | `/api/v1/documents/{doc_id}` | 文档详情 |
| POST | `/api/v1/knowledge/candidates` | 候选知识入库 |
| GET | `/api/v1/tasks/{task_id}` | 任务状态 |
| GET | `/api/v1/index/status` | 索引状态 |
| GET | `/health` | 存活探针 |

**retrieval :8100**

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/v1/retrieval/search` | 只返回命中的 chunk |
| POST | `/api/v1/retrieval/context` | 返回拼好的上下文 + 来源 |
| GET | `/api/v1/index/status` | 索引状态 |
| GET | `/api/v1/knowledge/stats` / `documents` / `documents/{doc_id}` | 知识库浏览 |
| GET | `/ui` | 可视化浏览页 |
| GET | `/health` | 存活探针 |

请求体示例：

```json
{
  "query": "许愿接口要传哪些字段",
  "tenant": "public",
  "top_k": 10,
  "recall_mode": "both",
  "max_chars": 1800
}
```

`recall_mode` 可取 `both` / `vector` / `fts`，用于消融对比。

## 检索链路

1. 向量召回 `RAG_RECALL_VECTOR_K` 条
2. MySQL ngram FTS 词面召回 `RAG_RECALL_FTS_K` 条（专名、编号、`IP:port` 这类精确串靠它）
3. RRF 融合，`RAG_RRF_K` 控制平滑
4. 可选重排：`none` / `local`（bge-reranker ONNX INT8）/ `api`（外部 rerank 服务）
5. 按 `RAG_MAX_CONTEXT_CHARS` 裁剪上下文

降级策略：

- FTS 不可用（SQLite、缺索引）→ 退化为 vector-only
- 重排超时 → 丢弃重排结果，按 RRF 顺序返回
- embedding 不可用 → `auto` 模式下回落本地 / hash

## 检索闸门

`rag/common/classifier.py` 用 embedding 质心做三分类（chat / knowledge / command），高置信度闲聊直接跳过检索，省一次往返。阈值由 `RAG_CLASSIFIER_CHAT_THRESHOLD` 控制（默认 0.55）；分类器异常、超时或关闭时一律按“需要检索”处理，不阻断对话。

## 环境变量

| 变量 | 默认 | 说明 |
|---|---|---|
| `RAG_DB_URL` | sqlite:///data/rag/rag.db | 生产用 `mysql+pymysql://user:pass@host/db` |
| `RAG_QDRANT_URL` | 空 | 留空 = 嵌入式目录 |
| `RAG_QDRANT_PATH` | data/rag/qdrant | 嵌入式数据目录 |
| `RAG_QDRANT_COLLECTION` | rag_chunks | 换 embedding 时换 collection |
| `RAG_EMBED_PROVIDER` | auto | auto / local / onnx / hash / zhipu |
| `RAG_EMBED_MODEL_PATH` | models/bge-small-zh-v1.5 | 本地模型目录 |
| `RAG_EMBED_ONNX_PATH` | models/bge-small-zh-v1.5-onnx | ONNX 目录 |
| `RAG_EMBED_DEVICE` / `_THREADS` | cpu / 0 | 0 = 自动 |
| `RAG_EMBED_API_URL` / `_KEY` | 空 | 走云端 embedding 时使用 |
| `RAG_TOKEN` | 空 | 接口鉴权；空 = 不校验 |
| `RAG_TOP_K` | 10 | 默认返回条数 |
| `RAG_MIN_SCORE` / `RAG_LEXICAL_MIN` | 0.38 / 0.18 | 向量 / 词面阈值 |
| `RAG_MAX_CONTEXT_CHARS` | 1800 | 上下文预算 |
| `RAG_RERANK_PROVIDER` | none | none / local / api |
| `RAG_RERANK_MODEL_PATH` | models/reranker | 本地重排模型 |
| `RAG_RERANK_API_URL` / `_MODEL` / `_KEY` | 空 | api 模式使用 |
| `RAG_CLASSIFIER_ENABLED` | 1 | 检索闸门开关 |

完整列表见 `rag/common/config.py`。

## 权限模型

- 每个文档带 `tenant`，检索时按调用方传入的 `tenant` 过滤；`public` 对所有租户可见
- 目前只做到“调用方自报 tenant”，属于受信调用方模型；需要强隔离时应在网关层做身份到 tenant 的映射

## 目录

```
rag/
├── common/      配置、DB、向量、embedding、切块、解析、重排、分类器
├── ingestion/   入库服务
├── retrieval/   检索服务 + 只读浏览页
├── scripts/     模型下载、ONNX 导出、语料准备、备份
├── sql/         建表与 FTS 索引
└── docker/      两个服务的 Dockerfile
```