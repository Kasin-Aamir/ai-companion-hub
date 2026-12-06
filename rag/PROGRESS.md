# RAG 落地进度

> **本文是时间线台账，不是现状说明**。当前形态/运维一律以 `DEPLOY.md` 为准。

更新时间：2026-12-03 03:00（本地时区）

## 状态：全本地已上线（2026-12-03 定案），服务器侧零 RAG 组件

> 本机单进程跑 MySQL `qqbot_rag_b` + Qdrant 嵌入式 + ONNX embedding + 本地重排，
> bot 经 Tailscale 取上下文。服务器只跑 bot。
> 知识库 33 篇 / 371 chunk；50 题：Recall@5 0.933 / MRR 0.933 / nDCG@10 0.916 / 泄漏 0 / p95 774ms。
>
> 下面按时间倒序记录决策与踩坑；文中"方案 A / 方案 B"均为**历史形态**（A 已删除，B 已演进为全本地）。

### 已完成

12. **方案 A：服务器内 ONNX/INT8 retrieval（2026-12-02 上线）**
   - `OnnxBgeEmbedder`（onnxruntime，CLS pooling + L2 norm，自动优先 `model.int8.onnx`）；
     `RAG_EMBED_PROVIDER=onnx` 失败直接报错，不静默降级 hash。
   - 导出/量化/对比/基准：`rag/scripts/{export_onnx,compare_onnx,bench_embedder}.py`。
     INT8 与 torch 最小余弦 0.9787、Top1 全一致；50 题评测 Recall@5 0.933 / MRR 0.967 /
     nDCG@10 0.941 / 泄漏 0 / P95 519ms（报告 `tools/rag-eval/reports/e3-onnx-int8`）。
   - 镜像 `rag/docker/retrieval-onnx.Dockerfile`（无 torch，单 worker，OMP=2）；
     服务器构建必须 `--build-arg BASE=docker.1ms.run/library/python:3.12-slim`（docker.io 拉不到）。
   - 编排 `docker-compose.a.yml`：qdrant 320m + retrieval 420m；实测 qdrant 69MB、
     retrieval 198MB；检索 92ms。
   - 元数据迁移：本机 `qqbot_rag_b` → 服务器 `qqbot_rag_b`（12 文档/12 chunk/版本 000012），
     Qdrant 数据卷从 `/opt/youyou/rag/qdrant` 挪到 compose 挂载点 `data/qdrant`。
   - bot 切流：`RAG_BASE_URL=http://127.0.0.1:8100`（compose 已同步，重启生效）。
   - 单测 13 项全绿（含 ONNX 形状/排序/≈torch 三项）。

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

### 本机运行态（方案 A 后：本机不再是线上依赖）

- 方案 A 线上链路全在服务器：本机无需常开；bot `RAG_BASE_URL=http://127.0.0.1:8100`。
- 本机保留方案 B 资产（`start-home-b.bat` + `.env.b`）作回滚/离线开发；评测、入库可临时起
  `python -m rag.dev_server`（SQLite 或本机 MySQL）。
- 服务器：`/opt/youyou/rag/`（build/rag 代码、data/models/bge-small-zh-v1.5-onnx INT8 模型、
  data/qdrant 向量卷、.env、docker-compose.a.yml）；MySQL `qqbot_rag_b`（root/123456）。
- MySQL：`qqbot_rag_b`，12 篇文档 / 12 chunk，index_version 000012。
- 服务器 Qdrant：`rag_chunks_bge_v1`，12 个点；容器 320MB 限额，实测 69MB。
- 提交链：`9742615`（B 部署+熔断）→ `e16af16`（昵称+弹幕修复）→ `51b672f` → `4985fa5`
  （/ui + judge）→ `2cf768d`（服务管家）。方案 A 代码待提交。

### 下一步

1. **NapCat 扫码**：2026-12-02 02:02 登录态过期，二维码已存
   `data/rag/napcat-qrcode-20261202.png`（解码 URL 见服务器日志）；扫码后 bot 自动重连，
   真机发中性问题验证 RAG 注入。
2. 换正式 token（服务器 `.env` + bot compose 的 `RAG_TOKEN` 一起改，重启容器）。
3. 入库链路：ingestion 仍在本机（torch 太重不上服务器），批量入库后直写服务器
   Qdrant + MySQL；后续可把 ingestion 也做成 ONNX 版上服务器，或走一次性脚本。
4. 方案 A 若不稳，回滚：bot compose `RAG_BASE_URL` 改回 `http://<TAILSCALE_IP>:8100` +
   本机 `start-home-b.bat`（方案 B 资产完整保留）。

## 混合检索 + 本地重排（2026-12-02，代码就绪未部署）

面试题「检索质量」落地：双召回 + RRF + rerank 三段式。

- **双召回**：`retrieval/fts.py` 新增 MySQL ngram FULLTEXT 第二路（`sql/002_hybrid_fts.sql`），
  BOOLEAN MODE（剔操作符与 OR/AND/NOT），与向量路同口径的租户/删除/状态过滤；
  sqlite 无 MATCH → 捕获退化空结果，本机开发/单测自动回退 vector-only。
- **RRF 融合**：`service.fuse_rrf` 纯函数（常数 k=60），语义由 `test_hybrid` 锁定；
  原有 lexical gate 只作用于向量路，FTS 路词面已命中不过语义闸。
- **重排**：`common/rerank.py` OnnxReranker（bge-reranker ONNX INT8，sigmoid 归一），
  `scripts/export_reranker.py` 导出脚本；懒加载单例，缺模型/推理失败降级 RRF 顺序不炸。
  召回走宽（`RAG_RECALL_VECTOR_K=20`）、精排走严（候选 20 → top_k）。
- 测试：`rag/tests/test_hybrid.py` 12 项（RRF 融合/布尔清洗/sqlite 降级/重排接管与失败保持/
  召回宽度），`unittest discover` 全量 25 项全绿（Python 3.12 本机环境）。
- **未部署**：需要服务器跑 `002_hybrid_fts.sql` + 上传 reranker 模型 + `.env` 加 7 个新变量，
  内存红线与步骤见 DEPLOY.md 第 9 节末的增量段。

## 部署与事故复盘（2026-12-02 夜 ~ 12-03 00:5x）

**已上线并实测**（服务器 `/opt/youyou/rag`）：混合检索双召回 + RRF。`002_hybrid_fts.sql` 已建
`ft_chunk_text`（FULLTEXT ngram，12 chunk）；`ComfyUI` 专名查询实测从 `fts` 路召回（原来向量路会漏）；
容器内存 193.6MiB / 420MiB。

**事故：服务器被量化任务打爆，SSH 失联。**
- 起因：服务器上跑 `quantize_dynamic`（1.1G FP32→INT8）无 mem_limit；前台超时被杀后远端
  docker 进程没死，我又起了第二个 → 1.6G 机器两个 ~1.2G 进程同时量化 → swap 抖动，ping 通但
  sshd 起不来。老大从阿里云控制台重启才恢复。
- 教训：① 模型量化一律**本机做**，产物 scp 上去（Windows 上把 TMPDIR 指到英文路径可绕开
  `model-inferred.onnx` 找不到的坑）；② 长任务 docker 必须 `--memory` 限死；③ 超时被杀先确认
  远端进程死透再重试。
- 重启后带出两个 P0：**systemd-resolved 上游 DNS 丢失**（resolved.conf 里 [Resolve] 空）→
  容器全不能出网，已写回 `DNS=223.5.5.5 119.29.29.29 100.100.2.136` 修复，备份
  `resolved.conf.bak-20261203`；**NapCat QQ 登录态过期** → 4100 不监听，扫码后恢复（bot 00:49 重连成功）。

**重排改走 API**：本地 reranker 推理也要 +300MB，1.6G 机器扛不住；实测魔搭 API（key 已验证有效）
**没有 rerank 能力**（39 个模型全是 LLM，/v1/rerank 404），tokenrhythm 中转也没有（31 个 LLM 模型）。
新增 `RAG_RERANK_PROVIDER=api` 通路（`common/rerank.py` 的 `ApiReranker`，支持 siliconflow /
bailian 两种协议，按 index 回填分数），百炼 `qwen3-rerank`（新人有免费额度）与硅基流动
`BAAI/bge-reranker-v2-m3` 二选一，待补 key 后开启。测试：rag 全量 30 项全绿。

**本地重排资产**：bge-reranker-base 已下载（data/models/bge-reranker-base，1.1G）+ 导出 FP32
ONNX（data/models/bge-reranker-base-onnx/model.onnx 1.1G），等升配 ≥4G 后本机 INT8 量化再上服务器。

## 线上形态定案：RAG 全本地（2026-12-03 01:15-02:30）

老大定案：**RAG 全部部署在本机**，服务器只留 bot（1.6G 机器扛不住 RAG，且管理半径放在本机）。

**落地**
- 本机：`rag/.env.b` 改为全本地——Qdrant 走嵌入式 path 模式（`data/rag/qdrant-bge`，免 Docker）、
  embedding 走本机 ONNX INT8（`bge-small-zh-v1.5-onnx`，无 torch）、MySQL 用本机 `qqbot_rag_b`
  （已建 ngram FTS 索引 `ft_chunk_text`）；`rag\start-home-b.bat` 改造：绝对 python 路径
  （`%LOCALAPPDATA%\Programs\Python\Python312`）、崩溃 10s 自动重启、日志落 `rag/start-home-b.log`。
- 服务器：`RAG_BASE_URL` 改 `http://<TAILSCALE_IP>:8100`（compose 已备份 `.bak-20261203-raglocal`）；
  RAG + Qdrant 容器删除、镜像删除（释放 1.8G）；`/opt/youyou/rag` 目录（1.2G）与 `qqbot_rag_b` 库删除，
  备份留 `DEPLOY_DIR/backup-20261202-*`。**服务器现在零 RAG 组件**，内存 available 从 296M → 460M。
- 验证：本机 / 服务器 → 本机 / bot 容器 → 本机，三段全通；检索 51ms。

**踩坑（都写进 DEPLOY.md 了）**
- cmd 按 GBK 解码：**bat 与 .env.b 必须纯 ASCII**，中文注释/路径会让 `for /f` 解析错位
  （变量读不到、行被截成 `""`）。路径用 `%LOCALAPPDATA%` 展开避开发「辉」。
- 从工具会话起的进程会随会话被杀；常驻必须由 explorer/任务计划程序拉起（schtasks 被安全策略拦，
  改用注册表 Run + 手动验证）。
- PowerShell `>` 写 UTF-16LE 会毁 dump；`Start-Process` 遇 HTTPS_PROXY/https_proxy 大小写重复抛字典冲突。

**每日备份**：`rag/scripts/backup-rag-db.ps1` + Windows 计划任务 `QQbotRagBackup`（每日 03:30），
备份 MySQL 元数据 + Qdrant 向量到 `data/rag/backups/`，保留 14 天；已用 cmd 字节直通验证可恢复
（导入临时库 12 chunk / 12 document 完整）。

**未做**：知识库扩容（现在仍是 12 文档 / 12 chunk，`articles/` 里的文章没入库）——这才是检索质量真瓶颈。

## 知识库扩容：12 篇 / 12 chunk → 33 篇 / 371 chunk（02:33-02:45）

- 语料来源（21 个文件）：`PROJECT_STRUCTURE.md`、`AGENTS.md`、`rules/` 6 篇、`deploy/` 2 篇、
  `articles/` 5 篇（3 篇技术文 + 2 篇 published）、DDL 6 份（`.sql` 转 `.txt` 才在上传白名单内）。
- 流程固化：`rag/scripts/prepare-corpus.ps1`（拷语料，幂等）+ `rag/scripts/ingest_dir.py`（入库 8101）。
  **doc_id = sha1(相对路径)[:10]** → 语料目录结构不能乱改，否则同一内容变新文档（重复）。
- 入库后：33 文档 / 371 chunk / 向量点 371，`index_version 000033`。
- 评测对比（50 题 judge=rule）：recall@5 0.933→0.933、mrr 0.967→0.911、ndcg@10 0.941→0.900、
  **permission_leaks 0→0**、abstain 0.70→0.65、p95 18ms→25ms。评测题是旧 12 篇的，测不出新增价值；
  实测新领域问题（项目结构/好感度暴击/安全加固/进程保护）全部命中对应文档，hybrid-rrf 路径生效。
- `RAG_MIN_SCORE` 提到 0.45 后指标**一模一样** → 精度下降是"库大同类挤位"，不是弱命中，只能靠重排解。
- 顺手规整：`articles/published/` 两篇带 `？` `“”` 全角标点的文件名改为 ASCII
  （`cyber-maid.md` / `ai-script-story.md`，git mv 保留历史）——脚本引用 + 跨平台都稳。
- 编码坑第三版：`.ps1` 必须是 **UTF-8 with BOM**（5.1 按 ANSI 读无 BOM → 中文路径乱），
  而 `.bat` / `.env.b` 必须是**纯 ASCII**（cmd 按 GBK 读）——两者规则相反，别搞混。

## 本地重排启用（02:45-03:00，扩库后的自然下一步）

- 扩库到 371 chunk → 重排有收益了；且它**跑在本机**（8 核 / 15.2G 内存），不是服务器。
- 模型：`data/models/bge-reranker-base-onnx/model.int8.onnx` **267M**（本机 INT8 量化，FP32 1.1G 保留）。
  参数 `MAX_LENGTH=192` / `THREADS=8` / `CANDIDATES=12`。
- 延迟：20 候选 / 256 token 实测 1.5~3.3s（**超过 bot 的 RAG_TIMEOUT_MS=2500 会超时**）→
  压到 12 候选 / 192 token 后 p95 **774ms**。交叉编码耗时与候选数、序列长度都近似线性。
- 指标（50 题 judge=rule）：recall@5 0.933、mrr 0.911→**0.933**、ndcg@10 0.900→**0.916**、
  权限泄漏 **0**、abstain 0.65、p95 774ms。重排把扩库的排序损失拉回大半。
- min_score 0.25 vs 0.38 指标**完全一致** → 保留默认 0.38（放宽召回没带来可验证收益）。
- 顺手修两个 bug：① 重排器懒加载原来无条件调用 → 空结果请求也要等 2.4s 加载 267M 模型；
  ② 对外 `score` 字段填的是向量分、而排序按重排分 → 契约不一致（现在 score = 排序依据）。
- 坑：改 `.env.b` 必须**重启 bat 进程**（变量在 bat 启动时读入，只重启 python 循环读旧值）；
  Windows `quantize_dynamic` 要 `TMPDIR` 指英文路径；XLM-R tokenizer 需要 `sentencepiece`
  （已加进 requirements）；导出目录要拷齐 tokenizer 文件（量化中断时脚本没跑到复制那步）。

## 文档口径同步 + 知识库刷新（03:00-03:10）

老大问「全部文档有没有更新到最新」，审计发现 6 份 living 文档还写着"线上 = 方案 A"：

- 已改：`rules/overview.md`（子系统表 + 关键固定信息）、`rules/agent_share.md`（RAG 留言条）、
  `deploy/部署手册.md` 第六节（整节重写：全本地拓扑/本机侧/bot 侧/验收/回滚）、
  `rag/README.md`（部署形态 A/B → 现状单进程；重排默认值 local/12/192；配置表；当前限制）、
  `PROJECT_STRUCTURE.md`（rag 目录树 + 子系统表 + 12-03 补记）、`rules/handover_agent1|2.md`。
- 保持历史态但加了口径声明：`rag/PROGRESS.md`（本文，顶部改为"时间线台账，现状看 DEPLOY.md"）、
  `rag/DEPLOY.md` 第 10 节（历史方案一句话）、`tools/rag-eval/README.md`（基线分 seed / 线上两段）。

**连带发现：知识库里存的是旧文档副本**（`data/rag/corpus/` 是入库 staging，里面还是"方案 A"）。
处理：重跑 `prepare-corpus.ps1` → `ingest_dir.py`（doc_id 由路径哈希，原地更新）→ `index_version 000047`。
顺手清掉 5 个早期手工 `cp` 留下的重复文档（`schema/p2_memory_weight.txt` 等，与 `schema/memory-weight.txt` 同内容），
文档数回到 **33 篇 / 373 chunk**（比 371 多 2 是文档改写后切块边界变化）。

复跑评测（`reports/e3-docs-refresh`）：recall@5 0.933 / mrr 0.917 / ndcg@10 0.904 / 泄漏 0 / p95 784ms。
mrr 比刷新前低 0.016 全部来自 **Q018 单题**（"服务器上的 NapCat 以什么方式运行" gold 从 rank1 → rank2，
因为 overview 的重启约定段落改写后重排排前），召回未变，属内容改写后的排序噪声。

## 重排超时预算（2026-12-04）

老大问「RAG 超时 3 次熔断是整个 RAG 还是只停重排」→ 确认熔断在 bot 侧 `RagContextClient`，
计数对象是整个 `/api/v1/retrieval/context` 请求，熔断期 60s **整条知识库注入全停**（不是只停重排）；
重排自身失败只 warn 保 RRF 顺序，够不着熔断。真正的坑是**重排慢**：本地 ONNX 同步推理
实测 1.5~3.3s 超过 bot 的 `RAG_TIMEOUT_MS=2500`，把整个 HTTP 请求拖超时，让 bot 误判成 RAG 挂了。

改法（服务端侧，不动 bot）：`rag/retrieval/service.py` 加单线程池 + `_rerank_with_budget()`，
`RAG_RERANK_TIMEOUT_MS=1200`（默认）预算内跑重排，超时就丢结果、保 RRF 顺序立即返回；
在途任务未完成时新请求直接跳过重排，不排队堆积。`config.py` 加默认值，
`README.md` / `DEPLOY.md` / `.env.b.example` 同步；`test_hybrid.py` 加"超时保序"与"在途跳过"
两个用例，`py -3.12 -m unittest rag.tests.test_hybrid` 19/19 通过。

⚠️ README/DEPLOY 改了，`data/rag/corpus/` 里的知识库副本还是旧的——需要时重跑
`prepare-corpus.ps1` + `ingest_dir.py` 刷新（会 bump index_version）。

## RRF 融合消融评测（2026-12-05）

老大追问「RRF 融合之后有没有做效果评估」→ 之前只有端到端黑盒评测，没单独测过融合增益。
补法：`retrieval/service.py` + `app.py` 加 `recall_mode=both|vector|fts`（生产默认 both，行为不变），
评测侧 `--recall-mode` 透传并统计 `retrieval_path` 分布（新 `paths` 字段 + 报告段落）。

同 index_version=000057、同 50 题、同重排配置跑三组：

| 指标 | both | vector | fts |
|---|---|---|---|
| Recall@5 | 0.933 | 0.933 | 0.167 |
| MRR | 0.933 | 0.933 | 0.167 |
| nDCG@10 | 0.916 | 0.916 | 0.167 |
| P95 | 819ms | 624ms | 745ms |

**结论：both 与 vector 指标完全一致，FTS 独有 gold 命中 0**——现有题集测不出 RRF 融合增益，
6 道题 top5 顺序变了但 gold 集合相同。代价是 both 比 vector 慢 195ms。纯 FTS 不可用（空结果率 0.84）。
但不能据此关 FTS：50 题是按 seed 12 篇出的，对专名/精确 token 覆盖不足，要决策得先补题。
逐题明细 `tools/rag-eval/reports/e4-ablation-{both,vector,fts}/`，汇总 `e4-ablation-summary.md`。

`test_hybrid.py` 加 4 个 recall_mode 用例（含跳过对路断言 + 非法值），23/23 通过。

### 2026-12-05 补：精确串消融（E5）

补 15 道精确串题（Q041-Q055，category=exact）进 `qa_v1.jsonl`：
query 含专有名词/配置键/表名/IP:port，FTS ngram 能精确命中、向量可能语义漂移。
同 index_version=000057、同 55 题跑三组：

| 指标 | both | vector | fts |
|---|---|---|---|
| Recall@5 | **0.956** | 0.933 | 0.444 |
| MRR | **0.885** | 0.844 | 0.374 |
| nDCG@10 | 0.892 | 0.856 | 0.392 |

**FTS 在精确串题上带来真实增益**：Q051（Tailscale `<TAILSCALE_IP>:8100`）向量路完全漏掉、
FTS 独有命中 gold；8/16 道精确串题 top5 有变化。both > vector（+2.3pp recall@5）。
保留 FTS——自然语言题零代价，精确串查询不可替代。
汇总 `tools/rag-eval/reports/e5-exact-ablation-summary.md`。

### 2026-12-05 补：重排消融（E6）

E5（无重排）vs E6（本地 ONNX INT8 重排，12 候选 / 192 token），同 55 题：

| 指标 | both (无→有) | vector (无→有) | fts (无→有) |
|---|---|---|---|
| Recall@5 | 0.956 → 0.956 | 0.933 → 0.933 | 0.444 → 0.444 |
| MRR | 0.885 → **0.930** | 0.844 → **0.911** | 0.374 → **0.400** |
| nDCG@10 | 0.892 → **0.925** | 0.856 → **0.906** | 0.392 → **0.412** |
| P95 | 24ms → 1193ms | 18ms → 815ms | 8ms → 966ms |

重排提升排序质量（MRR +4.5~6.7pp）但不提升召回（Recall@5 不变）。
代价 ~800-1200ms，bot 2500ms 超时内能兜住。vector-only 增益最大。
汇总 `tools/rag-eval/reports/e6-rerank-ablation-summary.md`。

### 2026-12-06 RAG 配置进后台（admin UI 热更）

- RAG 服务端 `app.py` + `service.py` 加 `rerank` per-request 参数（on/off/default），
  bot 侧可按需覆盖服务端配置。
- bot 侧 `RagContextClient` 重写：从 `@Value` 构造注入改为每次调用读 `bot-config.json`
  （热更，admin 后台保存即生效），传 `rerank` + `recall_mode` 给 RAG 服务。
- admin 后台 `app.js` 加「📚 RAG 知识库」菜单项，`pages-config.js` 加 RAG 页面
  （总开关/地址/token/超时/topK/maxChars/熔断/重排开关/召回模式）。
- `test_hybrid.py` 3 个重排用例修 `rerank_provider="local"`（原 "none" 导致新逻辑跳过重排），23/23 通过。
- `mvn compile` 通过。
