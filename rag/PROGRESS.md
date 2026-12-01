# RAG 落地进度

更新时间：2026-12-01 21:1x（本地时区）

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
9. **千帆 judge 已跑（2026-12-01 21:07）**
   - key 来源：服务器 `bot-config.json` 的 `zhipuKey` 字段（实际是百度千帆 `bce-v3…` key），端点 `https://qianfan.baidubce.com/v2`。
   - `config/judge.json` 模型由占位 `glm-4-plus` 改为 `deepseek-v4.1-flash`（与服务器 bot 同款，实测 key 可用）。
   - 报告：`tools/rag-eval/reports/e2-b-judge/report.md`。L3：must_include 0.867 / 拒答判定 0.900 / 忠实度 4.744 / 相关性 3.795；L1/L2 与 rule 版一致（Recall@5 0.933、MRR 0.967、泄漏 0、P95 623ms）。
10. **NapCat 掉线已恢复（2026-12-01 21:03）**
   - 20:56 掉登录态 → 21:02 重启服务出新码 → 21:03:25 用户扫码登录成功，21:07:01 bot 自动重连。
   - 注意：用户 21:03:29 发的验证问题落在断线窗口（NapCat 已登录、bot 未重连），消息未被接收；需重发。
11. **知识库只读可视化（2026-12-01 21:5x）**
   - 新增 `rag/retrieval/knowledge.py` + 三个只读接口（stats / documents / documents/{id}），页面 `rag/retrieval/static/knowledge.html`，入口 `http://127.0.0.1:8100/ui`（本机）/ `http://<TAILSCALE_IP>:8100/ui`（Tailscale）。
   - 功能：统计条、文档列表（标题/id 过滤、租户筛选）、chunk 全文、检索测试框（直接看召回与分数）。
   - 6 项单测 `rag/tests/test_knowledge.py` 全绿；浏览器实测：统计 12 文档/12 分块/12 向量点、检索「生图用哪个端口」命中 doc-005(0.607)+doc-008(0.387)、点击文档可看全文。
   - 顺带：`rag/dev_server.py` 的端口等待从 20s 提到 120s（BGE 冷启动加载超过 20s 会导致误判启动失败）；探活遇到 `0.0.0.0`/`::` 改连回环（否则绑定地址连不上会 120s 后自杀）。
   - 启动统一入口：`start-all.bat` 新增 `[r] RAG 知识库` / `[x] 关 RAG`，手动启停（不进一键 [a]）；本机服务关掉 = 整个 RAG 停（页面打不开、bot 熔断回落普通对话）。

### 未完成 / 待办

1. ~~真机 RAG 验证~~ **已完成（2026-12-01 21:11）**：用户重发「生图用哪个端口？」→ bot 日志 `📚 RAG 知识库上下文注入: user=100000000`，回复「哈？9188啊，这都能忘，笨蛋。」，命中 doc-005《生图》。此前 21:03:29 那次因 bot 未重连而丢失。
2. **token 轮换**：`dev-token` 沿用中；本机 `rag/.env.b` 与 bot compose 的 `RAG_TOKEN` 要一起换成长随机串。
3. **本机常开**：B 依赖本机在线；关机则知识库问答退化为普通对话（熔断 60s 后无额外延迟）。
4. ~~GLM judge 未跑~~ **已完成（21:07，见已完成第 9 条）**；后续可换更强 judge 模型复测 L3。
5. **服务器网络修复记录**：eth0 DNS 补了 `223.5.5.5 119.29.29.29`；`/etc/hosts` 加过镜像域名条目（有备份 `/etc/hosts.bak_rag*`）。

### 本机运行态

- dev server PID：`logs/rag/dev-ts.pid`，retrieval 绑 `0.0.0.0:8100`（2026-12-01 22:0x 由 `<TAILSCALE_IP>` 改为 `0.0.0.0`，让本机浏览器直开 `http://127.0.0.1:8100/ui`，服务器仍走 Tailscale `<TAILSCALE_IP>:8100`）；启动方式 `rag\start-home-b.bat`（读 `rag\.env.b`）。
- MySQL：`qqbot_rag_b`，12 篇文档 / 12 chunk，index_version 000012。
- 服务器 Qdrant：`rag_chunks_bge_v1`，12 个点。
- 提交链：`9742615`（B 部署+熔断）→ `e16af16`（昵称+弹幕修复）。

### 下一步

1. ~~用户真机发中性问题 → 查 bot 日志确认 RAG 注入与命中文档~~ **已完成（21:11）**。
2. 换正式 token（本机 + bot compose 一起改，重启容器）。
3. ~~接千帆 key 跑 `--judge openai`，补 L3 基线~~ **已完成（21:07）**。
4. 可选：~~给知识库加只读浏览入口~~ **已完成（/ui，见已完成第 11 条）**；后续可加在线入库编辑（当前只读）。
4. 若本机经常关机，再考虑方案 A（服务器 ONNX 轻量检索）。
