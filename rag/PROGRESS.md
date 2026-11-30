# RAG 落地进度

更新时间：2026-11-30 15:0x（本地时区）

## 状态：已收尾（本地闭环），生产切流待用户确认

> 心跳核查 2026-11-30 15:11：冷启动冒烟通过（health 200 / index 000012 / 12 points / 命中 doc-001 0.545 / 19ms），随后已停服；未做重复开发。

> 2026-11-30 15:2x 心跳：连续空转，无可执行的新步骤；`automation_update` 在本运行未绑定，心跳无法自删，已在 `rules/agent_share.md` 留言区登记，待用户手动删除“RAG落地心跳”。

> 给心跳/后续会话：本任务已收尾，不要重复实现或重跑评测；如需继续，只做“未完成”里的第 1-3 项，且先征得用户同意再动服务器。

### 已完成

1. **双服务**
   - `rag/ingestion`（8101）：解析 md/txt/pdf/docx、切块、去重、Embedding、索引、任务、候选知识、索引版本。
   - `rag/retrieval`（8100）：查询向量化、租户过滤、向量召回 + 词面闸门、上下文拼装、trace。
   - 共享 MySQL（`qqbot_rag`）与 Qdrant；本地用嵌入式 Qdrant，生产用 Qdrant 服务。
2. **本地 embedding**
   - `BAAI/bge-small-zh-v1.5`（95MB，512 维，CPU，CLS pooling，查询前缀），不调云端。
   - 下载脚本：`rag/scripts/download_embed_model.py`；模型在 `data/models/`（不进 git）。
3. **权限**
   - 文档 tenant = public / user:<qq>；检索只按 user_id 推导租户，Qdrant 侧过滤。
   - 10 条越权负样本实测泄漏 0。
4. **评测**
   - 50 题（40 问答 + 10 权限），`tools/rag-eval`。
   - 基线：Recall@5 0.933 / MRR 0.967 / nDCG@10 0.941 / 泄漏 0 / P95 15ms。
   - 报告：`tools/rag-eval/reports/e1-local-bge/report.md`。
5. **QQbot 接入**
   - `RagContextClient` + `AIService.generateReply` 注入；`rag.enabled` 默认 **false**。
   - 检索失败/超时/空结果一律回落原对话链路。
   - `mvn test` 456 项全绿（含 `RagContextClient` 4 项降级契约：关闭/空上下文/5xx/身份与令牌透传）。
6. **交付物**
   - `rag/README.md`、`rag/DEPLOY.md`、`rag/docker-compose.yml`、两个 Dockerfile、`rag/sql/001_init.sql`、`.env.example`。
   - 批量入库：`rag/scripts/ingest_dir.py`。

### 未完成 / 需用户决定

1. **生产切流**：服务器 2G 内存，两个服务各加载一份 BGE 约 700MB，需决定
   - 只在服务器跑 retrieval（ingestion 本地或按需 `docker compose run`），或
   - 合并两服务为一个进程，或
   - 升级服务器内存。
   未动线上 bot / 服务器配置。
2. **Docker 构建未验证**：本机没有 Docker CLI。compose/Dockerfile 仅做静态检查。
3. **Rerank 未做**：当前排序 = 向量分 + 词面闸门；multi 题召回 0.8。
4. **GLM judge 未跑**：没有把千帆 key 注入环境；规则 judge 只验证链路。

### 本机运行态

- dev server PID 在 `logs/rag/dev.pid`（8100/8101）。
- MySQL：`qqbot_rag`，12 篇文档 / 12 chunk，index_version 000012。
- Qdrant 本地目录：`data/rag/qdrant-bge`，collection `rag_chunks_bge_v1`。

### 下一步（如心跳继续）

1. 用 `docker compose config` 或真实 Docker 构建验证镜像。
2. 接千帆 key 跑一次 `--judge openai`，把 L3 基线补上。
3. 评估 rerank（bge-reranker-base 或规则加权）对 multi 题的提升。
4. 生产切流方案定稿后再动服务器。

**不要再重复已完成的服务实现与评测数据集。**
