# RAG 子系统

知识入库与检索服务，可作为独立组件接入任意应用，不绑定特定聊天平台。
按职责分为 ingestion 与 retrieval，两者可同进程运行，也可拆分部署。

- **ingestion（8101）**：文档解析、切分、去重、Embedding、索引更新、任务查询。
- **retrieval（8100）**：查询向量化、权限过滤、召回、重排、上下文拼装。

```
应用  ->  POST /api/v1/retrieval/context  ->  rag.dev_server
                                            ├── 向量库
                                            └── 元数据库
```

## 快速开始

```bash
python -m pip install -r rag/requirements.txt
cp rag/.env.example rag/.env      # 填写数据库地址与 RAG_TOKEN
python -m rag.dev_server
```

首次启动会创建所需表。未配置数据库地址时使用 SQLite，仅用于测试。

## API

### 入库（8101，需 `X-RAG-Token`）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/v1/documents` | JSON 导入：`doc_id/title/content/tenant/version/source` |
| POST | `/api/v1/documents/upload` | multipart 上传 `.md/.txt/.pdf/.docx` |
| PUT | `/api/v1/documents/{id}` | 更新文档内容 |
| DELETE | `/api/v1/documents/{id}` | 软删除并清理向量 |
| GET | `/api/v1/documents/{id}` | 元数据与分块数 |
| GET | `/api/v1/tasks/{id}` | 入库任务状态 |
| GET | `/api/v1/index/status` | 索引版本、待处理任务、分块数、向量点数 |

### 检索（8100，需 `X-RAG-Token`）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/v1/retrieval/search` | 返回 `results[]`、`index_version`、`took_ms` |
| POST | `/api/v1/retrieval/context` | 返回可直接注入 Prompt 的 `context` 与 `sources[]` |

结果字段：`chunk_id / doc_id / doc_version / score / vector_score / lexical_overlap /
retrieval_path / rerank_score? / title / text / tenant`。

## 检索链路

1. **双召回**：向量召回之外增加全文召回，补充专名、代码名、标题等词面命中。
2. **RRF 融合**：按倒数排名融合，不直接比较不同检索的分数。
3. **重排（可选）**：对候选做交叉编码精排，再截取 `top_k`。

任一步失败都不会中断检索：重排超时或模型不可用时保留 RRF 顺序。

### 决策分类器

消息进入检索前先做轻量分类，高置信闲聊可跳过检索。分类器异常、超时或关闭时默认执行检索，
不会阻断知识库注入。

相关变量：`RAG_CLASSIFIER_ENABLED`、`RAG_CLASSIFIER_CHAT_THRESHOLD`。

### 重排

由 `RAG_RERANK_PROVIDER` 选择：

| 取值 | 说明 |
|---|---|
| `none` | 关闭重排，只做召回与融合 |
| `local` | 本地 ONNX 交叉编码模型 |
| `api` | 外部重排服务 |

`api` 支持 `siliconflow` 与 `bailian` 两种协议，返回按 `index` 回填到输入顺序。
模型缺失、请求失败或超出预算时，自动退回融合排序。

## 权限模型

- 文档有 `tenant`：`public` 或 `user:<id>`。
- 检索只接受 `user_id`，服务端拼成 `tenant=user:<id>`，仅放行公共文档与本人文档。
- 调用方不能通过 `tenant` 字段越权。
- 默认使用共享令牌，适合私有部署；对外暴露时需增加身份鉴权。

## 一致性

- 元数据库保存文档、版本、分块与任务，向量库是可重建索引。
- 成功入库会更新 `index_version`；跨版本分数不可直接比较。
- 写入顺序：清理旧向量 → 写入分块 → 写入向量 → 置为就绪 → 更新索引版本。

## Embedding

默认使用本地 ONNX 向量模型。更换模型需同时指定模型目录与新的 collection，并重建索引。
`hash` 仅用于离线单测。

## 配置

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `RAG_DB_URL` | SQLite 数据库 | 元数据库地址 |
| `RAG_QDRANT_URL` | 空 | 设置后连接向量服务，否则使用嵌入式目录 |
| `RAG_QDRANT_PATH` | `data/rag/qdrant` | 嵌入式向量目录 |
| `RAG_QDRANT_COLLECTION` | `rag_chunks` | 向量集合名 |
| `RAG_EMBED_PROVIDER` | `auto` | `auto/local/hash` |
| `RAG_TOKEN` | 空 | 共享令牌，部署时必须设置 |
| `RAG_MIN_SCORE` | `0.38` | 向量相似度过低时丢弃 |
| `RAG_LEXICAL_MIN` | `0.18` | 词面覆盖率下限 |
| `RAG_TOP_K` | `10` | 默认召回数量 |
| `RAG_MAX_CONTEXT_CHARS` | `1800` | 注入 Prompt 的字符预算 |

## 限制

- 入库为同步执行，大文件会占用请求线程。
- 默认权限模型适合私有部署，对外暴露前必须增加身份鉴权。
- 仅支持 Markdown、纯文本、PDF 与 Word；扫描版 PDF 不支持 OCR。
