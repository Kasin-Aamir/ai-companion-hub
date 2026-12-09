# RAG（rag-ingestion / rag-retrieval）

QQbot 的知识入库与在线检索子系统。代码上按职责分两块（ingestion / retrieval），
**但线上跑在同一进程里**（`rag.dev_server`），因为 Qdrant 嵌入式模式不支持多进程并发访问：

- **ingestion（8101）**：文档解析、切分、去重、Embedding、索引更新、任务查询。
- **retrieval（8100）**：查询向量化、权限过滤、召回、重排、上下文拼装。

```
QQbot (AIService)
      │  POST /api/v1/retrieval/context   (经 Tailscale 到本机)
      ▼
rag.dev_server 单进程
      ├──► Qdrant 嵌入式（data/rag/qdrant-bge，向量）
      └──► MySQL（qqbot_rag_b：文档/版本/任务/索引版本）
```

## 线上形态：全本地（2026-12-03 起）

```
QQbot 容器（阿里云 1.6G）
   │  Tailscale  ragBaseUrl=http://<TAILSCALE_IP>:8100
   ▼
本机 Windows（8 核 / 15.2G）
   ├─ rag.dev_server：retrieval 8100（X-RAG-Token）+ ingestion 8101（仅 127.0.0.1）
   ├─ MySQL qqbot_rag_b（ngram FTS 索引 ft_chunk_text）
   ├─ Qdrant 嵌入式 data/rag/qdrant-bge（collection rag_chunks_bge_v1）
   ├─ embedding bge-small-zh-v1.5-onnx（INT8）
   └─ reranker  bge-reranker-base-onnx（INT8 267M，本地交叉编码）
```

- **服务器侧零 RAG 组件**（旧方案 A 的目录/库/容器/镜像已全删）。
- 本机关机/休眠 → bot 连续 3 次失败熔断 60 秒，回落普通对话。
- 运维（启动/自启/备份/故障）见 `DEPLOY.md`。

## 快速开始（本机 = 唯一形态）

```powershell
# 1. 依赖 + 模型（首次）
python -m pip install -r rag\requirements.txt
python rag\scripts\download_embed_model.py

# 2. 配置（纯 ASCII，口令不入 git）
Copy-Item rag\.env.b.example rag\.env.b   # 填 DB 口令 / RAG_TOKEN

# 3. 起服务（单进程；崩溃 10s 自动重启；日志 rag\start-home-b.log）
rag\start-home-b.bat
```

`start-all.bat` 的 `[r]/[x]` 或桌面「服务管家」也能起停。
⚠️ 改 `.env.b` 后必须重启整个 bat 进程（bat 启动时已把变量读进环境）。

首次启动会创建库表；`RAG_DB_URL` 不设时回落到 `data/rag/rag.db`（SQLite，仅测试）。
`RAG_QDRANT_URL` 留空即用嵌入式本地目录（线上就是这么跑的，不需要 Docker）。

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

### 决策分类器（零成本，2026-12-05 上线）

消息进检索前先分类（`rag/common/classifier.py`）：复用常驻的 BGE embedder 把
chat / knowledge / command 三类例句 embed 成质心，查询向量比余弦（CPU 5~15ms），
输出两个决策：

1. **need_rag**：高置信闲聊（chat 质心余弦 ≥ `RAG_CLASSIFIER_CHAT_THRESHOLD`，
   默认 0.55）直接跳过整段检索，省召回+重排约 770ms；其余一律检索；
2. **topic**：粗分类标签，随 `/context` 响应的 `decision` 字段带出（need_rag /
   topic / confidence / source），供 bot 侧未来接线，当前 bot 路由不变。

降级铁律：分类器异常 / 超时 / 关闭 → `need_rag=True`（默认检索），绝不阻断；
低置信闲聊也按需要检索处理——宁可多检索，不可漏注入。
环境变量：`RAG_CLASSIFIER_ENABLED`(1) / `RAG_CLASSIFIER_CHAT_THRESHOLD`(0.55)。

### 混合检索 + 重排（线上已全开）

1. **双召回**：向量（Qdrant）之外多一路 MySQL ngram FULLTEXT（`sql/002_hybrid_fts.sql` 建
   `ft_chunk_text` 索引），专补专名/代码名/标题这类"词面就是语义"的漏召回；
2. **RRF 融合**（倒数排名，`RAG_RRF_K=60`）：只融合排名不比分数，对余弦/BM25 量纲差异免疫；
3. **重排**（`RAG_RERANK_PROVIDER=local`，线上已开）：bge-reranker ONNX INT8 交叉编码
   精排前 12 条候选，再截取 top_k——召回走宽、精排走严。
   模型缺失/推理失败/超过时间预算自动降级回 RRF 顺序，检索不炸。

相关环境变量：`RAG_RECALL_VECTOR_K`(20) / `RAG_RECALL_FTS_K`(10) / `RAG_RRF_K`(60) /
`RAG_RERANK_PROVIDER`(local) / `RAG_RERANK_MODEL_PATH` / `RAG_RERANK_MAX_LENGTH`(192) /
`RAG_RERANK_THREADS`(8) / `RAG_RERANK_CANDIDATES`(12) / `RAG_RERANK_TIMEOUT_MS`(1200)。
`retrieval_path` 取值：`vector` → `hybrid-rrf`（双路命中）→ `fts`（仅词面命中）→ 尾缀 `+rerank`。
对外 `score` 字段 = **最终排序依据**（重排分优先，其次向量分，最后 RRF 分）。
sqlite（本机单测）没有 MATCH...AGAINST，FTS 路自动退化为空，等同 vector-only。

> 延迟约束：bot 侧 `ragTimeoutMs`（默认 2500）是硬线。重排在服务端另有独立预算
> `RAG_RERANK_TIMEOUT_MS=1200`（2026-12-04）：跑超时就丢结果、按 RRF 顺序立即返回，
> 慢重排不会再拖过 bot 超时导致整条 RAG 熔断；后台超时的那次任务跑完即弃，
> 在途期间新请求直接跳过重排，不排队堆积。20 候选 / 256 token 实测 1.5~3.3s，
> 故压到 12 候选 / 192 token（p95 774ms）。

**重排三种形态**（`RAG_RERANK_PROVIDER` 切换，失败或超时一律降级回 RRF 顺序）：

| provider | 说明 | 内存 | 适用 |
|---|---|---|---|
| `local` | 本地 bge-reranker ONNX INT8（**线上**） | +300MB 左右 | 内存够的机器（≥4G） |
| `none` | 关闭，只用双召回 + RRF | 0 | 排障/降级 |
| `api` | 外部推理服务，零本地内存 | 0 | 本机推理挂了时的备选 |

`api` 支持两种协议（`RAG_RERANK_API_STYLE`）：
- `siliconflow`：`POST {RAG_RERANK_API_URL}`，body `{model, query, documents}` → `{results:[{index, relevance_score}]}`
  （Jina 兼容同一形状，换 URL 即可）；模型 `BAAI/bge-reranker-v2-m3`。
- `bailian`（阿里云百炼）：`POST {RAG_RERANK_API_URL}`，body `{model, input:{query,documents}, parameters:{top_n}}`
  → `{output:{results:[{index, relevance_score}]}}`；模型 `qwen3-rerank` / `gte-rerank-v2`。
两种协议的返回都按 `index` 回填到输入顺序，缺 index 的记 0 分。

### 可视化浏览（只读，2026-12-01 新增）

浏览器打开 `http://127.0.0.1:8100/ui`（本机直接开；跨机器走 Tailscale `http://<TAILSCALE_IP>:8100/ui`），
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
| `RAG_QDRANT_PATH` | `data/rag/qdrant` | 本地嵌入式目录（线上用 `data/rag/qdrant-bge`） |
| `RAG_QDRANT_COLLECTION` | `rag_chunks` | 换 embedding 时换 collection（线上 `rag_chunks_bge_v1`） |
| `RAG_EMBED_PROVIDER` | `auto` | `auto/local/hash/zhipu` |
| `RAG_EMBED_MODEL_PATH` | `/app/data/models/bge-small-zh-v1.5` | 本地模型目录（统一放 E 盘，可用 RAG_MODELS_DIR 覆盖） |
| `RAG_TOKEN` | 空 | 共享令牌；生产必须设置 |
| `RAG_MIN_SCORE` | `0.38` | 向量相似度下限 |
| `RAG_LEXICAL_MIN` | `0.18` | 查询词覆盖率下限（低于此且相似度 <0.62 则丢弃） |
| `RAG_TOP_K` | `10` | 默认召回数 |
| `RAG_MAX_CONTEXT_CHARS` | `1800` | 注入 Prompt 的字符预算 |

## 部署

当前线上 = **全本地**（2026-12-03 起）：本机单进程跑 MySQL + Qdrant 嵌入式 + ONNX embedding + 本地重排，
服务器只留 bot 走 Tailscale（`bot-config.json` 的 `ragBaseUrl=http://<TAILSCALE_IP>:8100`，
admin 后台「RAG 知识库」页热更，2026-12-06 起；旧版 `RAG_*` 环境变量方案已废弃）。
bot 侧 10 个 `rag*` 键的完整口径见 `PROJECT_STRUCTURE.md` §7，部署步骤见 `deploy/部署手册.md` §6.3。
完整运维（启动/自启/备份/故障/回滚）见 `DEPLOY.md`；历史方案 A（服务器单机）与旧方案 B（服务器存向量）
已废弃，实录看 git 历史。

## 当前限制

1. 重排只精排前 12 条候选、截断 192 token，且超过 1200ms 预算当次跳过——不是最优精度。
2. 入库是同步执行；大文件会占住请求线程（任务表已留，后续可切队列）。
3. 权限依赖内网可信调用，公网暴露前必须加身份鉴权。
4. 只支持 md/txt/pdf/docx；扫描版 PDF 无 OCR（`.sql` 也不在白名单，DDL 要转 `.txt`）。
5. **本机是单点**：关机/休眠/Tailscale 断 → bot 熔断 60s 回落普通对话（不会崩，但没知识库）。
