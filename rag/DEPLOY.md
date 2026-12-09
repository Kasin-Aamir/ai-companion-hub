# RAG 部署手册（现状：全本地，2026-12-03 起）

> **线上形态 = RAG 全部在本机**：MySQL 元数据、Qdrant 向量（嵌入式）、embedding（ONNX INT8）、
> 检索 + 本地重排，全跑本机 Windows；服务器（阿里云 1.6G）只跑 bot，经 Tailscale 取上下文。
> 原因：1.6G ECS 扛不住 RAG（量化曾把内存打爆、SSH 失联），管理半径也放本机。
> **服务器侧零 RAG 组件**（目录/库/容器/镜像已全删，备份在 `DEPLOY_DIR/backup-20261202-*`）。
>
> ⚠️ **前提**：本机常开。本机关机/休眠/Tailscale 断 → bot 熔断（3 次失败 / 60s），
> 降级成"不注入知识库继续聊天"，不会崩；本机恢复后自动接回。

## 1. 拓扑

```
QQbot 容器（阿里云 1.6G，host 网络；只有 bot / frps）
   │  ragBaseUrl=http://<TAILSCALE_IP>:8100   （Tailscale，本机 IP）
   ▼
本机 Windows（8 核 / 15.2G）
   ├─ rag.dev_server 单进程：
   │    ├─ retrieval  :8100（绑 0.0.0.0，X-RAG-Token）
   │    └─ ingestion  :8101（只绑 127.0.0.1）
   ├─ MySQL 8.0.34  127.0.0.1:3306 / qqbot_rag_b（ngram FTS 索引 ft_chunk_text）
   ├─ Qdrant 嵌入式  data/rag/qdrant-bge（collection rag_chunks_bge_v1）
   ├─ embedding     /app/data/models/bge-small-zh-v1.5-onnx（INT8）
   └─ reranker      /app/data/models/bge-reranker-base-onnx（INT8 267M，本地推理）
```

- **Qdrant 嵌入式不支持多进程并发** → ingestion 与 retrieval 必须同一进程（`rag.dev_server` 就是这个用途）。
- 检索链路：**决策分类**（复用 BGE embedder 质心，高置信闲聊跳过检索）→ 向量召回 + MySQL FTS 词面召回 → RRF 融合 → 本地重排（超时则跳过、保 RRF 顺序）→ top_k。
- 决策分类器（2026-12-05）：零成本路线，不新增模型——`rag/common/classifier.py` 把三类例句（chat / knowledge / command）embed 成质心常驻，查询比余弦（CPU 5~15ms）。`need_rag=False` 仅在 chat 质心余弦 ≥ `RAG_CLASSIFIER_CHAT_THRESHOLD`（默认 0.55）时给出；分类器异常/超时/关闭一律降级为「默认检索」，绝不阻断。`/context` 响应带 `decision` 字段（need_rag / topic / confidence / source），bot 侧可按需接线。

## 2. 本机启动（**手动，无自启**）

> 2026-12-03 用户定案：**所有本地服务都不自启，一律手动启停**。注册表 Run 项 `QQbotRagLocal` 已删除。

```powershell
# 无窗口启动（服务管家「启动 RAG」也走这条）：
#   "…\pythonw.exe" "C:\qqbot\rag\scripts\rag-autostart.pyw"
# 带控制台窗口（调试用）：
rag\start-home-b.bat        # ASCII-only；崩溃 10s 自动重启；日志 rag\start-home-b.log
```

- **为什么有 pythonw 启动器**：`Start-Process -WindowStyle Hidden` 对 `.bat` 无效（cmd 不认），
  会弹一个控制台窗口，还带重启循环的刷屏。`pythonw.exe` 天生无控制台，所以无窗口启动走
  `rag/scripts/rag-autostart.pyw`：它读 `.env.b` → 起 `python -m rag.dev_server` → 挂了 10s 重启，
  日志同样写 `rag/start-home-b.log`（带 `[rag] supervisor:` 前缀的行是它写的）。
- **单实例**：两处都有守卫——pyw 先探 127.0.0.1:8100，bat 用 `netstat | findstr LISTENING`；
  已在跑就直接退出。**两个实例同时起会抢 Qdrant 嵌入式目录锁**，表现就是满屏
  `另一个程序正在使用此文件，进程无法访问`（2026-12-03 踩过）。
- 配置在 `rag/.env.b`（**纯 ASCII**，口令不入 git）。
- ⚠️ **改 `.env.b` 必须重启整个进程链**（pythonw → python）：变量在启动时读进环境，只杀 python 读到还是旧值。
  停：`Stop-Process` 掉 pythonw 和 python（服务管家「停止 RAG」会先杀守护再杀 PID）。
- ⚠️ 从 IDE/工具会话里起的进程会随会话被杀；常驻必须由 explorer / 服务管家拉起。
- ⚠️ **本机重启后 RAG 不会自己回来**，bot 会熔断降级（不注入知识库）——需要时手动起一次。

## 3. bot 接入（服务器侧）

bot 侧 RAG **业务旋钮**走 `bot-config.json`（`RagContextClient` 每次调用热读文件，键名小写）：

```
ragEnabled=true
ragBaseUrl=http://<TAILSCALE_IP>:8100   # 本机 Tailscale IP
ragTimeoutMs=2500
ragCircuitFailures=3
ragCircuitCooldownMs=60000
```

改完**无需重启**：admin 后台「RAG 知识库」页保存即生效（或直接改服务器 bot-config.json，下次检索调用即读）。

**鉴权 token（服务端密码）不进 bot-config.json、不进后台**：bot 只从环境变量 `RAG_TOKEN` 读，
配在 `deploy/server/docker-compose.yml` 的 bot `environment`（须与本机 `rag/.env.b` 的 `RAG_TOKEN` 一致）。
轮换时改 compose + `.env.b` 两处并重启 bot 容器。

## 4. 验证与评测

```bash
# 连通性
curl http://127.0.0.1:8100/health
curl -X POST http://127.0.0.1:8100/api/v1/retrieval/search \
  -H "X-RAG-Token: dev-token" -H "Content-Type: application/json" \
  -d '{"query":"生图用哪个端口","top_k":3}'

# 服务状态：reranker 应为 onnx-reranker
curl http://127.0.0.1:8100/api/v1/index/status -H "X-RAG-Token: dev-token"

# 服务器 → 本机 端到端
ssh root@<SERVER_IP> 'docker exec qqbot-bot curl -s -m 30 -X POST \
  http://<TAILSCALE_IP>:8100/api/v1/retrieval/context -H "X-RAG-Token: dev-token" \
  -H "Content-Type: application/json" -d "{\"query\":\"生图端口是多少\",\"top_k\":2}"'

# 50 题评测
cd tools/rag-eval
RAG_EVAL_BASE_URL=http://127.0.0.1:8100 RAG_EVAL_TOKEN=dev-token \
  python -m runner.run --target local --judge rule --out reports/<名字>
```

⚠️ 真机验证别用「许愿 …」开头的问题——会被许愿指令拦截，不进 RAG 管线。

**当前指标**（50 题，judge=rule）：

| 配置 | recall@5 | mrr | ndcg@10 | 权限泄漏 | p95 |
|---|---|---|---|---|---|
| 12 篇 · 无重排（历史基线） | 0.933 | 0.967 | 0.941 | 0 | 18ms |
| 33 篇 · 无重排 | 0.933 | 0.911 | 0.900 | 0 | 25ms |
| **33 篇 · 本地重排（现状）** | **0.933** | **0.933** | **0.916** | **0** | 774ms |

## 5. 知识库扩容（现状 33 篇 / 371 chunk）

```powershell
# 1) 准备语料（幂等，源→staging 映射写在脚本里；目录结构不能改，doc_id 由相对路径哈希决定）
powershell -File rag\scripts\prepare-corpus.ps1
# 2) 入库（走 ingestion 8101；.sql 不在白名单，DDL 一律转 .txt 再入）
python rag\scripts\ingest_dir.py --dir data\rag\corpus --tenant public `
    --base-url http://127.0.0.1:8101 --token dev-token
```

- 语料源文件：项目结构 / AGENTS / rules/ 现行各篇 / 部署+加固 / 文章 / DDL（篇数以 prepare-corpus.ps1 实际产出为准）。
- 暂不入库（过时内容引噪音）：`PLAN.md`、`rules/archive_*`、`rules/迁移清单_*`、`rules/handover.md`、`sql/blog_*`。
- `prepare-corpus.ps1` 必须 **UTF-8 with BOM**；同名中文全角标点文件已改名 ASCII。

## 6. 本地重排

模型 `/app/data/models/bge-reranker-base-onnx/`：`model.int8.onnx` 267M + tokenizer 同目录
（XLM-R 系，依赖 `sentencepiece`，已进 requirements）。

```
# rag/.env.b
RAG_RERANK_PROVIDER=local
RAG_RERANK_MODEL_PATH=LOCAL_DIR\models\bge-reranker-base-onnx
RAG_RERANK_MAX_LENGTH=192     # 256 会把 p95 顶到 3s+，超过 bot 的 2500ms 超时
RAG_RERANK_THREADS=8
RAG_RERANK_CANDIDATES=12      # 20 候选实测 1.5~3.3s 会熔断
RAG_RERANK_TIMEOUT_MS=1200    # 超时跳过重排保 RRF 顺序，不拖过 bot 的 2500ms
```

- 耗时与候选数、序列长度都近似线性；先压这两个再动线程数。
- 懒加载：只在有候选时才加载模型（空请求 16ms）。
- 对外 `score` 字段 = **最终排序依据**（重排分优先，其次向量分，最后 RRF 分）。
- 重排失败或超过 `RAG_RERANK_TIMEOUT_MS`（1200ms）自动退回 RRF 顺序，检索不中断（warn 日志）。
- 超时的重排任务在后台跑完即弃；在途期间新请求直接跳过重排，不排队堆积（单线程池，2026-12-04）。
- 降级开关：`RAG_RERANK_PROVIDER=none`（重启 bat 生效）。
- 也可走 API rerank（百炼 qwen3-rerank / 硅基流动 bge-reranker-v2-m3，
  `RAG_RERANK_PROVIDER=api` + `RAG_RERANK_API_STYLE`，本机推理挂了再切）。

## 7. 每日备份（Windows 计划任务 `QQbotRagBackup`，每日 03:30）

- 脚本 `rag/scripts/backup-rag-db.ps1`（口令从 `.env.b` 读）；日志 `rag/backup-rag-db.log`。
- 产物：`data/rag/backups/qqbot_rag_b-<时间戳>.sql` + `qdrant-<时间戳>/`，保留 14 天。
- 恢复验证用 cmd/bash 的 `<` 字节直通（PowerShell 管道会把 SQL 喂坏，恢复后 0 行）。

## 8. 故障排查

| 现象 | 处理 |
|---|---|
| bot 拿不到知识库 | 查本机服务活着没（8100 /health）、Tailscale 通不通；bot 侧熔断 60s 自动恢复 |
| 改了 .env.b 不生效 | **重启整个 bat**，不是只杀 python |
| 检索超时/熔断 | 服务端重排超 1200ms 会自动跳过保 RRF 顺序；若仍超时，压候选数/长度或临时 `RAG_RERANK_PROVIDER=none` |
| 泛问题返回空 | `min_score=0.38` 语义闸门拦截，属正常行为（懒加载下空结果仅 ~16ms） |
| 向量丢失 | `qqbot_rag_b` 元数据在，重跑 prepare-corpus + ingest_dir 重建 |
| Tailscale IP 变 | 改 `.env.b` + 重启 bat + bot 侧改 `ragBaseUrl`（后台热更，无需重启） |
| 彻底关闭 RAG | bot 后台设 `ragEnabled=false`（热生效）；本机停 bat |

## 9. 编码与运维坑速查（都真踩过）

- `.bat` / `.env.b` 必须**纯 ASCII**（cmd 按 GBK 解码，中文注释会让 `for /f` 解析错位）；路径用 `%LOCALAPPDATA%` 展开避开发「辉」字。
- `.ps1` 必须 **UTF-8 with BOM**（PowerShell 5.1 按 ANSI 读无 BOM 文件）。
- PowerShell `>` 写 UTF-16LE 会毁 dump；`Start-Process` 遇 `HTTPS_PROXY/https_proxy` 大小写重复抛字典冲突 → 用 `cmd /c` 字节直通。
- Windows `quantize_dynamic` 报 `model-inferred.onnx` 找不到 → `TMPDIR/TEMP/TMP` 指英文路径（如 `D:\tmp\ragquant`）。
- **任何模型量化/大内存任务不在服务器跑**（1.6G 机器量化直接把 SSH 打爆过，只能控制台重启）。
- 服务器重启会丢 DNS（`resolved.conf` 上游为空）和 QQ 登录态（NapCat 需重新扫码），见项目记忆。

## 10. 历史方案（已废弃，仅存档）

- **方案 A**（服务器单机 ONNX/INT8，2026-12-02 短暂上线）：2026-12-03 已彻底移除
  （`/opt/youyou/rag`、`qqbot_rag_b` 库、容器与镜像全删），备份在服务器 `DEPLOY_DIR/backup-20261202-*`。
- **方案 B 原始形态**（服务器只跑 Qdrant、本机跑双服务走 Tailscale，2026-12-01 首次切流）：
  已演进为全本地形态，服务器侧不再需要任何东西。部署实录看 git 历史（本文件 2026-12-03 之前的版本）。
