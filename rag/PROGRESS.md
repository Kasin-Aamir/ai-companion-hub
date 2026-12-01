# RAG 落地进度

更新时间：2026-12-01 00:5x（本地时区）

## 状态：方案 B 已落地（服务器 Qdrant + Tailscale 直连），bot 切流待确认

> 方案 B：服务器只跑 Qdrant；模型、入库、检索都在本机；bot 通过 Tailscale 访问本机 8100。
> 本机不常开时，bot 连续 3 次失败后熔断 60 秒，直接回落普通对话。

### 已完成

1. **双服务**
   - `rag-ingestion`（8101，只绑 127.0.0.1）：解析 md/txt/pdf/docx、切块、去重、Embedding、索引、任务、候选知识。
   - `rag-retrieval`（8100，绑本机 Tailscale IP）：查询向量化、租户过滤、向量召回 + 词面闸门、上下文拼装。
2. **部署形态 B**
   - 服务器（阿里云 1.6G）：只跑 Qdrant，`<TAILSCALE_IP>:6333`，256MB 限额，数据 `/opt/youyou/rag/qdrant`。
   - 本机：BGE-small-zh-v1.5（95MB，CPU）+ MySQL `qqbot_rag_b` + retrieval/ingestion。
   - 服务器实测：Qdrant 本机 1ms；服务器→本机 health 0.30s；检索 0.81–0.91s，在 bot 1.5s 超时内。
3. **熔断（B 的关键降级）**
   - `RagContextClient`：连续 3 次失败 → 60 秒内直接跳过 RAG，不等待、不刷日志。
   - `RagContextClientTest` 5 项：关闭、空上下文、5xx、身份/令牌透传、熔断。
4. **评测**
   - 50 题（40 问答 + 10 权限），B 架构实测：Recall@5 0.933 / MRR 0.967 / nDCG@10 0.941 / 泄漏 0 / P95 512ms。
   - 报告：`tools/rag-eval/reports/e2-b/report.md`。
5. **代码修复**
   - Qdrant 客户端 `trust_env=False`：避开 Windows IE 代理导致的 502。
   - 入库去重增加 `status=ready` 条件：失败文档重试不会被误判为已入库。
   - retrieval 启动预热 BGE（含一次真实推理），消除首条消息 7–8s 冷启动。
6. **交付物**
   - `rag/README.md`、`rag/DEPLOY.md`、`rag/docker-compose.qdrant.yml`、`rag/start-home-b.bat`、`rag/.env.b.example`。
   - 旧的 SSH 隧道脚本已删除（Tailscale 直连更快）。

### 未完成 / 需用户决定

1. **bot 切流**：服务器 bot 加 `RAG_ENABLED=true / RAG_BASE_URL=http://<TAILSCALE_IP>:8100 / RAG_TOKEN=... / RAG_TIMEOUT_MS=2500`，重启后生效。本次未动线上 bot。
2. **本机常开**：B 依赖本机在线；关机则知识库问答退化为普通对话（熔断 60s 后无额外延迟）。
3. **Docker 镜像构建未验证**：服务器直接用现成 qdrant 镜像，双服务 Dockerfile 仍只做静态检查。
4. **GLM judge 未跑**：环境无千帆 key，当前 L3 是规则判定。
5. **服务器网络修复记录**：eth0 DNS 补了 `223.5.5.5 119.29.29.29`；`/etc/hosts` 加过镜像域名条目（有备份 `/etc/hosts.bak_rag*`）。

### 本机运行态

- dev server PID：`logs/rag/dev-ts.pid`，retrieval 绑 `<TAILSCALE_IP>:8100`。
- MySQL：`qqbot_rag_b`，12 篇文档 / 12 chunk，index_version 000012。
- 服务器 Qdrant：`rag_chunks_bge_v1`，12 个点。

### 下一步

1. 用户确认后配置 bot 环境变量并重启，真机发一条知识库问题验证。
2. 接千帆 key 跑 `--judge openai`，补 L3 基线。
3. 若本机经常关机，再考虑方案 A（服务器 ONNX 轻量检索）。
