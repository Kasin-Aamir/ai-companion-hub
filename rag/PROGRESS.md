# RAG 落地进度

更新时间：2026-12-01 18:0x（本地时区）

## 状态：方案 B 已上线（bot 已切流），真机 RAG 对话验证待用户发中性问题

> 方案 B：服务器只跑 Qdrant；模型、入库、检索都在本机；bot 通过 Tailscale 访问本机 8100。
> 本机不常开时，bot 连续 3 次失败后熔断 60 秒，直接回落普通对话。

### 已完成

1. **双服务**
   - `rag-ingestion`（8101，只绑 127.0.0.1）：解析 md/txt/pdf/docx、切块、去重、Embedding、索引、任务、候选知识。
   - `rag-retrieval`（8100，绑本机 Tailscale IP）：查询向量化、租户过滤、向量召回 + 词面闸门、上下文拼装。
2. **部署形态 B（已生效）**
   - 服务器（阿里云 1.6G）：只跑 Qdrant，`<TAILSCALE_IP>:6333`，256MB 限额，数据 `/opt/youyou/rag/qdrant`。
   - 本机：BGE-small-zh-v1.5（95MB，CPU）+ MySQL `qqbot_rag_b` + retrieval/ingestion，retrieval 绑 `<TAILSCALE_IP>:8100`。
   - 实测：Qdrant 本机 1ms；服务器→本机 health 0.30s；检索 0.81–0.91s。
3. **bot 已切流（2026-12-01）**
   - 新 jar（含 RAG 支持 + 许愿昵称修复）已上传并重建容器，`docker compose up -d --build bot`。
   - 容器注入 `RAG_ENABLED=true / RAG_BASE_URL=http://<TAILSCALE_IP>:8100 / RAG_TOKEN=dev-token / RAG_TIMEOUT_MS=2500 / 熔断 3 次 60s`。
   - `deploy/server/docker-compose.yml` 已同步这段 env，下次 `deploy.bat` 不会丢。
   - NapCat 登录态失效 → 重启出新二维码，用户扫码后 4100 恢复，bot `✅ NapCat 重连成功`。
4. **许愿墙两处修复（2026-12-01，commit `e16af16`）**
   - QQ 许愿昵称：优先取 `sender.nickname`，不再默认 `QQ…0000`；显式「许愿 昵称：内容」仍最优先。
   - 弹幕刷屏：`wish.js` 原来每行随机抽 3 条，只有 1 条愿望时复制满屏；改为打乱后每条最多出现一次。
     线上已更新 `wish.js?v=20261201b`（服务器有 `.bak-20261201*` 备份）。
5. **熔断（B 的关键降级）**
   - `RagContextClient`：连续 3 次失败 → 60 秒内直接跳过 RAG，不等待、不刷日志。
   - `RagContextClientTest` 5 项：关闭、空上下文、5xx、身份/令牌透传、熔断。
6. **评测**
   - 50 题（40 问答 + 10 权限），B 架构实测：Recall@5 0.933 / MRR 0.967 / nDCG@10 0.941 / 泄漏 0 / P95 512ms。
   - 报告：`tools/rag-eval/reports/e2-b/report.md`。
7. **代码修复**
   - Qdrant 客户端 `trust_env=False`：避开 Windows IE 代理导致的 502。
   - 入库去重增加 `status=ready` 条件：失败文档重试不会被误判为已入库。
   - retrieval 启动预热 BGE（含一次真实推理），消除首条消息 7–8s 冷启动。
8. **数据清理**
   - 真机验证时「许愿内容最多多少字？」被许愿指令拦截写进许愿墙（id=1），已从服务器 `blog_wish` 删除，许愿墙归零。
   - 教训已录入 `rules/knowledge_pitfall.md`：RAG 真机验证别用指令前缀开头的问题。

### 未完成 / 待办

1. **真机 RAG 验证**：等用户向幽幽发中性知识库问题（如「生图用哪个端口？」），
   然后查 bot 日志应出现 `📚 RAG 知识库上下文注入`。
2. **token 轮换**：`dev-token` 沿用中；本机 `rag/.env.b` 与 bot compose 的 `RAG_TOKEN` 要一起换成长随机串。
3. **本机常开**：B 依赖本机在线；关机则知识库问答退化为普通对话（熔断 60s 后无额外延迟）。
4. **GLM judge 未跑**：环境无千帆 key，当前 L3 是规则判定。
5. **服务器网络修复记录**：eth0 DNS 补了 `223.5.5.5 119.29.29.29`；`/etc/hosts` 加过镜像域名条目（有备份 `/etc/hosts.bak_rag*`）。

### 本机运行态

- dev server PID：`logs/rag/dev-ts.pid`，retrieval 绑 `<TAILSCALE_IP>:8100`；启动方式 `rag\start-home-b.bat`（读 `rag\.env.b`）。
- MySQL：`qqbot_rag_b`，12 篇文档 / 12 chunk，index_version 000012。
- 服务器 Qdrant：`rag_chunks_bge_v1`，12 个点。
- 提交链：`9742615`（B 部署+熔断）→ `e16af16`（昵称+弹幕修复）。

### 下一步

1. 用户真机发中性问题 → 查 bot 日志确认 RAG 注入与命中文档。
2. 换正式 token（本机 + bot compose 一起改，重启容器）。
3. 接千帆 key 跑 `--judge openai`，补 L3 基线。
4. 若本机经常关机，再考虑方案 A（服务器 ONNX 轻量检索）。
