# RAG（rag-ingestion / rag-retrieval）

QQbot 的知识入库与在线检索子系统。两个 HTTP 服务共享 MySQL 与 Qdrant，但业务职责分离：

- **rag-ingestion（8101）**：文档解析、切分、去重、Embedding、索引更新、任务查询。
- **rag-retrieval（8100）**：查询向量化、权限过滤、召回、上下文拼装。

```
QQbot (AIService)
      │  POST /api/v1/retrieval/context
      ▼
rag-retrieval ──► Qdrant（向量）
      │
      └────────► MySQL（文档/版本/任务/索引版本）
                    ▲
rag-ingestion ──────┘  写文档、切块、向量化、更新索引
```

## 部署形态 B（服务器只存向量，模型在本机）—— 2026-12-02 起为回滚态

```
QQbot（阿里云）──Tailscale──► 本机 rag-retrieval（8100）──Tailscale──► 服务器 Qdrant（6333）
                                      │
                                      └── 本机 MySQL（qqbot_rag_b，元数据）
```

- 服务器不装 torch/BGE，只跑 Qdrant（256MB 限额，仅绑 Tailscale IP）。
- 文档解析、切块、Embedding、检索全部在本机；向量写服务器 Qdrant。
- 本机关机时 bot 连续 3 次失败后熔断 60 秒，直接回落普通对话。
- 完整步骤、IP/端口、回滚见 `DEPLOY.md`。

## 部署形态 A（服务器内跑 ONNX/INT8 retrieval，2026-12-02 落地并切流）

```
QQbot（同机）──127.0.0.1:8100──► rag-retrieval（onnxruntime，INT8 模型 23MB）
                                    ├──► 本机 Qdrant（host 网络，320MB 限额）
                                    └──► 本机 MySQL（qqbot_rag_b，元数据）
```

- 不再依赖本机开机：模型、检索、向量库、元数据全在服务器。
- 镜像 `rag/docker/retrieval-onnx.Dockerfile`：**无 torch**，只装 onnxruntime + transformers(tokenizer)。
  服务器构建需带 `--build-arg BASE=docker.1ms.run/library/python:3.12-slim`（docker.io 拉不到）。
- `RAG_EMBED_PROVIDER=onnx`，模型自动优先加载 `model.int8.onnx`（INT8 与 torch 版最小余弦 0.9787，
  50 题评测 Recall@5/MRR/nDCG 与 torch 版完全一致）。
- 编排：`docker-compose.a.yml`（qdrant 320m + retrieval 420m，1.6G 机器可行）。
- 导出/量化/对比脚本：`rag/scripts/{export_onnx,compare_onnx,bench_embedder}.py`。

## 快速开始（本机）

**线上是方案 A，日常不需要在本机起任何东西**；下面只用于方案 B 回滚、离线开发或临时评测/入库。
方案 B 直接双击 `rag\start-home-b.bat`（读 `rag\.env.b`）。
下面的“本地嵌入式 Qdrant”方式只用于离线开发/测试：

```powershell
# 1. 本地 embedding 模型（BGE-small-zh-v1.5，95MB，不调云端）
python rag\scripts\download_embed_model.py

# 2. 依赖
python -m pip install -r rag\requirements.txt

# 3. 启动（同一进程内跑两个服务，共享 Qdrant 本地实例）
$env:RAG_DB_URL="mysql+pymysql://root:root@127.0.0.1:3306/qqbot_rag?charset=utf8mb4"
$env:RAG_QDRANT_PATH="<LOCAL_DIR>\Word\QQbot\data\rag\qdrant-bge"
$env:RAG_QDRANT_COLLECTION="rag_chunks_bge_v1"
$env:RAG_TOKEN="dev-token"
python -m rag.dev_server
```

首次启动会创建库表；`RAG_DB_URL` 不设时回落到 `data/rag/rag.db`（SQLite，仅测试）。
Qdrant 不设 `RAG_QDRANT_URL` 时使用嵌入式本地目录；生产必须连 Qdrant 服务。

## API

### 入库（8101，需 `X-RAG-Token`）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/v1/documents` | JSON 导入：`doc_id/title/content/tenant/version/source`；也可传 `path`（仅允许仓库 `data/` 下） |
| POST | `/api/v1/documents/upload` | multipart 上传 `.md/.txt/.pdf/.docx` |
| PUT | `/api/v1/documents/{id}` | 更新（需带新 content） |
| DELETE | `/api/v1/documents/{id}` | 软删 + 删除向量 |
| GET | `/api/v1/documents/{id}` | 元数据与 chunk 数 |
| POST | `/api/v1/knowledge/candidates` | 候选知识暂存 |
| GET | `/api/v1/tasks/{id}` | 入库任务状态 |
| GET | `/api/v1/index/status` | `index_version`、待处理任务、chunk 数、向量点数、embedder |

```bash
curl -X POST http://127.0.0.1:8101/api/v1/documents \
  -H "X-RAG-Token: dev-token" -H "Content-Type: application/json" \
  -d '{"doc_id":"doc-001","title":"许愿墙","content":"...","tenant":"public"}'
```

### 检索（8100，需 `X-RAG-Token`）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/v1/retrieval/search` | 返回 `results[]`、`index_version`、`trace_id`、`took_ms` |
| POST | `/api/v1/retrieval/context` | 返回可直接注入 Prompt 的 `context` 与 `sources[]` |
| GET | `/api/v1/index/status` | 与入库侧同口径 |

搜索结果字段：`chunk_id / doc_id / doc_version / score / vector_score / lexical_overlap / retrieval_path / rerank_score? / title / text / tenant`。
`lexical_overlap` 是词面覆盖率，用于挡住“向量相似但没说到”的结果。

### 混合检索 + 重排（2026-12-02，默认 vector-only，加配置即生效）

1. **双召回**：向量（Qdrant）之外多一路 MySQL ngram FULLTEXT（`sql/002_hybrid_fts.sql` 建
   `ft_chunk_text` 索引），专补专名/代码名/标题这类"词面就是语义"的漏召回；
2. **RRF 融合**（倒数排名，`RAG_RRF_K=60`）：只融合排名不比分数，对余弦/BM25 量纲差异免疫；
3. **重排**（可选，`RAG_RERANK_PROVIDER=local` 开）：bge-reranker ONNX INT8 交叉编码
   精排候选（默认候选 20 条），再截取 top_k——召回走宽、精排走严。
   模型缺失/推理失败自动降级回 RRF 顺序，检索不炸。

相关环境变量：`RAG_RECALL_VECTOR_K`(20) / `RAG_RECALL_FTS_K`(10) / `RAG_RRF_K`(60) /
`RAG_RERANK_PROVIDER`(none) / `RAG_RERANK_MODEL_PATH` / `RAG_RERANK_MAX_LENGTH`(256) / `RAG_RERANK_THREADS`。
`retrieval_path` 取值：`vector` → `hybrid-rrf`（双路命中）→ `fts`（仅词面命中）→ 尾缀 `+rerank`。
sqlite（本机开发/单测）没有 MATCH...AGAINST，FTS 路自动退化为空，等同 vector-only。
重排模型导出：`rag/scripts/export_reranker.py`（用法见 DEPLOY.md 第 9 节末）。

**重排三种形态**（`RAG_RERANK_PROVIDER` 切换，失败一律降级回 RRF 顺序）：

| provider | 说明 | 内存 | 适用 |
|---|---|---|---|
| `none` | 关闭（默认） | 0 | 只用双召回 + RRF |
| `local` | 本地 bge-reranker ONNX INT8 | +300MB 左右 | 内存够的机器（≥4G） |
| `api` | 外部推理服务，零本地内存 | 0 | **1.6G 小机器的正解** |

`api` 支持两种协议（`RAG_RERANK_API_STYLE`）：
- `siliconflow`：`POST {RAG_RERANK_API_URL}`，body `{model, query, documents}` → `{results:[{index, relevance_score}]}`
  （Jina 兼容同一形状，换 URL 即可）；模型 `BAAI/bge-reranker-v2-m3`。
- `bailian`（阿里云百炼）：`POST {RAG_RERANK_API_URL}`，body `{model, input:{query,documents}, parameters:{top_n}}`
  → `{output:{results:[{index, relevance_score}]}}`；模型 `qwen3-rerank` / `gte-rerank-v2`。
两种协议的返回都按 `index` 回填到输入顺序，缺 index 的记 0 分。

### 可视化浏览（只读，2026-12-01 新增）

浏览器打开 `http://<retrieval 地址>:8100/ui`（**方案 A 线上**：服务在服务器且只绑 127.0.0.1，本地开 `ssh -L 8100:127.0.0.1:8100 root@<服务器>` 后访问 `http://127.0.0.1:8100/ui`；**方案 B**：本机直接 `http://127.0.0.1:8100/ui`，跨机器走 Tailscale `http://<TAILSCALE_IP>:8100/ui`；`RAG_RETRIEVAL_HOST` 设 `0.0.0.0` 时都不必绕隧道），
首次进入填 `RAG_TOKEN`（只存浏览器 localStorage）。页面功能：

- 顶部统计：文档数、分块数、索引版本、向量点数、embedder；
- 文档列表：按标题/id 过滤、按租户筛选，点击看每篇的 chunk 全文；
- 检索测试框：输入问句直接看召回结果与分数，等价于 bot 回复前拿到的上下文来源。

对应的只读 API（均需 `X-RAG-Token`）：

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/v1/knowledge/stats` | 文档/分块/租户/index_version/向量点数 |
| GET | `/api/v1/knowledge/documents?tenant=&q=` | 文档列表（已删除的不返回） |
| GET | `/api/v1/knowledge/documents/{doc_id}` | 单篇文档 + 全部 chunk |

`/ui` 只是静态壳不校验 token，数据接口才校验；公网暴露前必须把 `/ui` 也纳入鉴权。

## 权限模型（当前阶段）

- 文档有 `tenant`：`public` 或 `user:<qq>`；`visibility` 仅作标记。
- 检索只接受 `user_id`（服务端拼成 `tenant=user:<id>`），Qdrant 过滤器只放行 `public` + 本人。
- **不接受调用方直接传 tenant** 作为权限依据（API 里保留 `tenant` 字段仅用于评测/管理，生产接入应只传 `user_id`）。
- 群聊场景由 bot 传 `user_id=0` 或专用公共租户，不携带私聊身份。

这是“内网可信调用 + 共享令牌”阶段的模型；公网暴露前必须换成签名身份或网关鉴权。

## 一致性

- MySQL 是权威（文档、版本、chunk、任务），Qdrant 是可重建索引。
- 每次成功入库 bump 一次 `index_version`（`rag_index_state`）。
- 评测/回归必须记录该版本；跨版本分数不可直接比较。
- 写入顺序：先删旧向量 → 写 chunk → 写向量 → 置 `ready` → bump 版本。失败时文档标 `failed`，不会留下半套向量。

## Embedding

- 默认本地 `BAAI/bge-small-zh-v1.5`（512 维，CLS pooling，查询加 BGE 指令前缀）。
- 模型目录由 `RAG_EMBED_MODEL_PATH` 指定，换模型 = 换目录 + 新 collection + 重建索引。
- `RAG_EMBED_PROVIDER=hash` 仅用于离线单测，不代表语义质量；`zhipu` 保留但默认不启用。

## 配置

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `RAG_DB_URL` | `sqlite:///<repo>/data/rag/rag.db` | 生产用 `mysql+pymysql://.../qqbot_rag?charset=utf8mb4` |
| `RAG_QDRANT_URL` | 空 | 设置后连 Qdrant 服务；空则用本地目录 |
| `RAG_QDRANT_PATH` | `data/rag/qdrant` | 本地模式目录 |
| `RAG_QDRANT_COLLECTION` | `rag_chunks` | 换 embedding 时换 collection |
| `RAG_EMBED_PROVIDER` | `auto` | `auto/local/hash/zhipu` |
| `RAG_EMBED_MODEL_PATH` | `data/models/bge-small-zh-v1.5` | 本地模型目录 |
| `RAG_TOKEN` | 空 | 共享令牌；生产必须设置 |
| `RAG_MIN_SCORE` | `0.38` | 向量相似度下限 |
| `RAG_LEXICAL_MIN` | `0.18` | 查询词覆盖率下限（低于此且相似度 <0.62 则丢弃） |
| `RAG_TOP_K` | `10` | 默认召回数 |
| `RAG_MAX_CONTEXT_CHARS` | `1800` | 注入 Prompt 的字符预算 |

## 部署

当前线上采用**方案 A**（2026-12-02 起）：服务器单机跑 Qdrant + ONNX/INT8 retrieval，bot 走 `RAG_BASE_URL=http://127.0.0.1:8100`。
方案 B（本机双服务 + Tailscale + 服务器 Qdrant）自 2026-12-01 切流后已退为**回滚/离线开发形态**，资产（`start-home-b.bat` + `.env.b`）保留。
完整步骤见 `DEPLOY.md`；方案 A 的 compose 是 `docker-compose.a.yml`，方案 B 是 `docker-compose.qdrant.yml`，方案 C（服务器跑 torch 双服务）是 `docker-compose.yml`（已弃用）。

## 当前限制

1. 没有 Rerank/Cross-Encoder；排序是向量分 + 词面闸门。
2. 入库是同步执行；大文件会占住请求线程（任务表已留，后续可切队列）。
3. 权限依赖内网可信调用，公网暴露前必须加身份鉴权。
4. 只支持 md/txt/pdf/docx；扫描版 PDF 无 OCR。
5. 生产切流已执行：2026-12-01 先切方案 B（`RAG_ENABLED=true` + 本机双服务），2026-12-02 切到方案 A（`RAG_BASE_URL=http://127.0.0.1:8100`），本机是否开机不再影响 bot；连续 3 次失败仍熔断 60 秒回落普通对话。
