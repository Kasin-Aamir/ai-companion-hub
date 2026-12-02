# RAG 部署手册（线上 = 方案 B 全本地：知识库/向量/检索全在本机，服务器只留 bot）

> **当前线上形态（2026-12-03 起）= 方案 B'（全本地）**：知识库元数据（本机 MySQL `qqbot_rag_b`）、
> 向量（本机 Qdrant 嵌入式 `data/rag/qdrant-bge`）、embedding（本机 ONNX INT8）、检索服务（本机 8100）
> **全部在本机**；服务器只跑 bot，经 Tailscale `RAG_BASE_URL=http://<TAILSCALE_IP>:8100` 取上下文。
> 原因：阿里云 1.6G ECS 扛不住 RAG（2026-12-02 夜在服务器上跑模型量化直接把内存打爆、SSH 失联）。
> **服务器侧已彻底清空**：`/opt/youyou/rag` 目录、`qqbot_rag_b` 库、RAG/Qdrant 容器与镜像全部删除，
> 备份留在 `DEPLOY_DIR/backup-20261202-qqbot_rag_b.sql` 与 `DEPLOY_DIR/backup-20261202-rag.tgz`。
>
> ⚠️ **前提**：本机必须常开（别休眠）。本机关机/休眠/Tailscale 断 → bot 拿不到知识库
> （bot 侧有熔断器：3 次失败熔断 60s，降级成"不注入知识库继续聊天"，不会崩）。

## 1. 拓扑（当前线上 = 全本地）

```
QQbot（阿里云 1.6G，host 网络，只有 bot/frps 三个容器）
   │  RAG_BASE_URL=http://<TAILSCALE_IP>:8100   （Tailscale）
   ▼
本机 Windows（红米 redmin，常开）
   ├─ retrieval 8100（uvicorn，0.0.0.0）：query 向量化 + 向量召回 + 词面召回 + RRF → top_k
   ├─ MySQL 127.0.0.1:3306/qqbot_rag_b（rag_document/rag_chunk/...，含 ngram FTS 索引）
   ├─ Qdrant 嵌入式 data/rag/qdrant-bge（rag_chunks_bge_v1）
   └─ embedding：data/models/bge-small-zh-v1.5-onnx（INT8，无需 torch）
```

**服务器上零 RAG**：无检索容器、无 Qdrant、无 RAG 库、无 embedding 模型，只有一个 URL。

   ▼
本机 retrieval（8100，绑 Tailscale IP）
   │  RAG_QDRANT_URL=http://<服务器TailscaleIP>:6333
   ▼
阿里云 Qdrant（127.0.0.1 之外只绑 Tailscale IP，256MB 限额）
```

- 本机还跑 ingestion（8101，只绑 127.0.0.1），批量入库时写服务器 Qdrant。
- MySQL 元数据留在本机（`qqbot_rag_b`），服务器只存向量与 chunk 文本。
- 本机关机：bot 连续 3 次失败后熔断 60 秒，期间直接普通对话；开机后自动恢复。

## 2. 服务器 Qdrant（已部署）

```bash
docker run -d --name youyou-qdrant --restart unless-stopped \
  -p <服务器TailscaleIP>:6333:6333 -m 256m \
  -v /opt/youyou/rag/qdrant:/qdrant/storage \
  docker.1ms.run/qdrant/qdrant:v1.12.4
```

验证：

```bash
curl -s http://<服务器TailscaleIP>:6333/collections
docker stats --no-stream youyou-qdrant
```

实测：空载 20–60MB，12 条向量；服务器余量约 680MB。

> 服务器 DNS 曾出现公网域名解析超时，已把 eth0 DNS 补为 `223.5.5.5 119.29.29.29`；
> 为拉镜像还加过 `oprfuxst.mirror.aliyuncs.com` 等 hosts 条目。若以后镜像拉取异常，先查这两处。

## 3. 本机启动

```powershell
cd <LOCAL_DIR>\Word\QQbot
Copy-Item rag\.env.b.example rag\.env.b   # 首次，填 token/库密码
.\rag\start-home-b.bat
```

等价命令：

```powershell
$env:RAG_DB_URL="mysql+pymysql://root:<pwd>@127.0.0.1:3306/qqbot_rag_b?charset=utf8mb4"
$env:RAG_QDRANT_URL="http://<服务器TailscaleIP>:6333"
$env:RAG_QDRANT_COLLECTION="rag_chunks_bge_v1"
$env:RAG_EMBED_PROVIDER="local"
$env:RAG_EMBED_MODEL_PATH="<LOCAL_DIR>\Word\QQbot\data\models\bge-small-zh-v1.5"
$env:RAG_TOKEN="<token>"
python -m rag.dev_server --ingestion-port 8101 --retrieval-port 8100 --retrieval-host <本机TailscaleIP>
```

取 IP：两台机器分别执行 `tailscale ip -4`。

首次启动会加载并预热 BGE（约 8–20 秒），之后单次检索热态约 0.5–0.9 秒。

## 4. QQbot 接入（已上线；方案 A 填 `127.0.0.1:8100`，方案 B 填 `<本机TailscaleIP>:8100`）

bot 侧已注入并生效（`deploy/server/docker-compose.yml` 已同步，防止下次部署覆盖）：

`application.yml` 是部署期配置，默认关闭。服务器上把以下环境变量给 bot 容器/进程：

```
RAG_ENABLED=true
RAG_BASE_URL=http://127.0.0.1:8100      # 方案 A（当前线上）；方案 B 回滚时改回 http://<本机TailscaleIP>:8100
RAG_TOKEN=<与 ingestion/retrieval 相同>
RAG_TIMEOUT_MS=2500
RAG_CIRCUIT_FAILURES=3
RAG_CIRCUIT_COOLDOWN_MS=60000
```

然后重启 bot 才生效。

## 5. 验证

```powershell
# 本机
curl http://<本机TailscaleIP>:8100/health
# 服务器（经 Tailscale 回本机）
curl http://<本机TailscaleIP>:8100/health
curl -X POST http://<本机TailscaleIP>:8100/api/v1/retrieval/search \
  -H "X-RAG-Token: $env:RAG_TOKEN" -H "Content-Type: application/json" \
  -d '{"query":"许愿内容最多多少字","top_k":3}'
```

50 题评测（本机）：

```powershell
cd tools\rag-eval
$env:RAG_EVAL_BASE_URL="http://<本机TailscaleIP>:8100"
$env:RAG_EVAL_TOKEN="<token>"
python -m runner.run --target local --judge rule --out reports\e2-b
```

当前基线：Recall@5 0.933 / MRR 0.967 / 泄漏 0 / P95 512ms。

> ⚠ 真机测试别用「许愿 …」开头的问题——以「许愿」开头会被许愿指令拦截，
> 根本不进 RAG 管线（2026-12-01 真机踩过）。用「生图用哪个端口？」这类中性问题验证。

## 6. 故障与回滚

| 现象 | 处理 |
|---|---|
| 本机关机/休眠 | bot 熔断 60s，普通对话；本机开机后自动恢复 |
| 本机 Tailscale IP 变化 | 改 `.env.b` 的 `RAG_RETRIEVAL_HOST`，重启本机服务，改 bot 的 `RAG_BASE_URL` |
| 服务器 Qdrant IP 变化 | 改本机 `RAG_QDRANT_URL`，`docker run` 的 `-p` 绑定也要改 |
| 向量丢失 | 本机 `qqbot_rag_b` 保留元数据，重新灌库即可重建 |
| 回滚 | bot 设 `RAG_ENABLED=false` 重启；本机停 `dev_server`；服务器 `docker stop youyou-qdrant` |

## 7. 安全

- Qdrant **只绑 Tailscale IP**，不暴露公网；无 API key，依赖 Tailscale 网络 ACL。
- retrieval 也绑 Tailscale IP，带 `X-RAG-Token`；ingestion 只绑 127.0.0.1。
- 不要把 `.env.b`、token、数据库密码提交进 git。
- 若以后 tailnet 里设备变多，给 Qdrant 加 API key 或收紧 ACL。

## 8. 方案 A / B 的关系（A = 已下线，B = 当前线上）

- **方案 B'（2026-12-03 起，当前线上）**：全本地——本机跑 MySQL + Qdrant 嵌入式 + ONNX embedding + retrieval，
  服务器只留 bot 走 Tailscale 取上下文。启动：`rag\start-home-b.bat`（已注册开机自启），
  配置 `rag/.env.b`（Qdrant 用本地 path 模式、embedding 用 ONNX）。
- **方案 A（2026-12-02 短暂上线，2026-12-03 已下线）**：服务器单机跑 Qdrant + ONNX/INT8 retrieval，
  bot 走 `127.0.0.1:8100`。**已彻底移除**（目录/库/容器/镜像全删，备份留在 `DEPLOY_DIR/backup-20261202-*`）。
  第 9 节保留其部署实录，仅作历史参考。
- **方案 B 原始形态（服务器只存 Qdrant、本机跑双服务）**：2026-12-01 首次切流用过，现已演进为 B'（Qdrant 也搬回本机）。

## 9. 方案 A 部署实录（服务器 ONNX/INT8，已上线）

```bash
# 1) 导出 + 量化（本机，torch 环境）
python rag/scripts/export_onnx.py --model data/models/bge-small-zh-v1.5 \
    --out data/models/bge-small-zh-v1.5-onnx        # 得 model.onnx（FP32）
# INT8 量化本机临时目录会炸，到 Linux 容器里做：
docker run --rm -v <model目录>:/m -v <quant脚本>:/q.py <python镜像> \
    sh -c 'pip install -q onnxruntime onnx numpy && python /q.py'
# 结果 model.int8.onnx ≈ 23MB（FP32 的 1/4）

# 2) 服务器铺目录 + 模型 + 元数据
scp model.int8.onnx <tokenizer文件> root@<服务器>:/opt/youyou/rag/data/models/bge-small-zh-v1.5-onnx/
scp data/rag/qqbot_rag_b_dump.sql root@<服务器>:/tmp/
ssh root@<服务器> 'mysql -uroot -p*** -e "CREATE DATABASE qqbot_rag_b ..." &&
    sed "s/qqbot_rag/qqbot_rag_b/g" rag/sql/001_init.sql | mysql ... qqbot_rag_b &&
    mysql qqbot_rag_b < /tmp/rag_dump.sql'

# 3) 构建镜像（docker.io 拉不到，用镜像源）
cd /opt/youyou/rag/build
docker build -f rag/docker/retrieval-onnx.Dockerfile \
    --build-arg BASE=docker.1ms.run/library/python:3.12-slim \
    -t youyou-rag-retrieval-onnx:latest .

# 4) 起服务（注意 qdrant 数据卷要在 ./data/qdrant，compose 挂载点）
cp rag/.env.a.example /opt/youyou/rag/.env   # 填 MySQL 密码 / RAG_TOKEN（模板里是 CHANGE_ME）
docker compose -f /opt/youyou/rag/docker-compose.a.yml up -d
curl http://127.0.0.1:8100/health
curl -H 'X-RAG-Token: ***' http://127.0.0.1:8100/api/v1/knowledge/stats

# 5) bot 切流：RAG_BASE_URL=http://127.0.0.1:8100，重启 bot 容器
```

- 实测内存：qdrant 69MB / 320MB 限额，retrieval 198MB / 420MB 限额；检索 ~92ms。
- 坑：① qdrant 旧数据卷在 `/opt/youyou/rag/qdrant`，compose 挂的是 `./data/qdrant`，要挪；
  ② 服务器 `docker.io` 直连不通，镜像全走 `docker.1ms.run` 前缀；③ INT8 最小余弦 0.9787，
  50 题指标与 torch 版完全一致（Recall@5 0.933 / MRR 0.967 / nDCG@10 0.941）。

### 混合检索 + 重排增量（2026-12-02，部署新步骤）

```bash
# 1) FTS 索引（服务器 MySQL，一次性；重复执行报 Duplicate key name 忽略即可）
mysql -uroot -p*** qqbot_rag_b < rag/sql/002_hybrid_fts.sql

# 2) 重排模型导出（本机 torch 环境，bge-reranker-base 是 XLM-R 系，无需 token_type_ids）
python rag/scripts/export_reranker.py --model data/models/bge-reranker-base \
    --out data/models/bge-reranker-base-onnx        # INT8 ≈ 100MB 量级
scp -r data/models/bge-reranker-base-onnx root@<服务器>:/opt/youyou/rag/data/models/

# 3) /opt/youyou/rag/.env 追加（先只开混合检索，重排观察内存后再开）
RAG_RECALL_VECTOR_K=20
RAG_RECALL_FTS_K=10
RAG_RRF_K=60
RAG_RERANK_PROVIDER=local            # 先 none，重排观察 RSS 后再改 local
RAG_RERANK_MODEL_PATH=/opt/youyou/rag/data/models/bge-reranker-base-onnx
```
- 内存红线：服务器只有 1.6G，retrieval 容器限额 420MB，embedding INT8 已占 ~200MB。
  重排 INT8 预计再加 100~300MB——开 `local` 前先 `docker stats` 盯 RSS，超 420MB 限额
  会被 OOMKill，改回 `RAG_RERANK_PROVIDER=none` 重启即可（rerank 是增益项，缺失自动降级）。
- 验证：`/api/v1/retrieval/search` 返回里看 `retrieval_path`（应出现 `hybrid-rrf`），
  `/api/v1/index/status` 的 `reranker` 字段应为 `onnx-reranker`。

## 10. 本机全本地形态的运维（2026-12-03 起线上）

**启动 / 自启**
- 手动：`rag\start-home-b.bat`（ASCII-only bat；崩了 10 秒后自动重启，日志 `rag\start-home-b.log`）。
- 开机自启：注册表 `HKCU\...\Run → QQbotRagLocal`（登录时静默拉起）。
- ⚠️ **bat 与 .env.b 必须是纯 ASCII**：cmd 按 GBK 解码，UTF-8 中文注释/中文路径会让 `for /f` 解析错位
  （表现为变量读不到、每行被截成 `""` 报错）。路径用 `%LOCALAPPDATA%` 展开，避开发「辉」字。
- ⚠️ 从 IDE/工具会话里起的进程会随会话结束被杀；常驻必须由 explorer / 任务计划程序拉起。

**Qdrant 嵌入式模式**
- `RAG_QDRANT_URL` 留空 → 走 `QdrantClient(path=...)`，本机无需 Docker。
- 嵌入式模式**不支持多进程并发访问同一目录**：ingestion 与 retrieval 必须在同一进程
  （`rag.dev_server` 就是这个用途），拆成两个服务会抢文件锁。

**MySQL**
- 本机 MySQL 8.0.34（`<LOCAL_DIR>\MySQL8\...`），RAG 用库 `qqbot_rag_b`。
- 本机另有 `qqbot` 库（bot_memory / chat_log 等）是**本机开发测试用**的，不是线上数据，别混。

**每日备份**（Windows 计划任务 `QQbotRagBackup`，每日 03:30）
- 脚本：`rag/scripts/backup-rag-db.ps1`；口令从 `rag/.env.b` 读（不入库）。
- 产物：`data/rag/backups/qqbot_rag_b-<时间戳>.sql` + `qdrant-<时间戳>/`，保留 14 天。
- 日志：`rag/backup-rag-db.log`。
- 验证过的坑：① `Start-Process` 在环境变量大小写重复（HTTPS_PROXY/https_proxy）时会抛字典冲突 →
  改用 `cmd /c` 字节直通重定向；② PowerShell 自己的 `>` 会写 UTF-16LE，dump 必须走 cmd 重定向；
  ③ 验证恢复要用 cmd/bash 的 `<` 字节直通，PowerShell 管道会把 SQL 喂坏（恢复后 0 行）。

## 11. 知识库扩容（2026-12-03：12 篇 / 12 chunk → 33 篇 / 371 chunk）

**两步流程**（都在本机跑，ingestion 与 retrieval 同一个进程，避开 Qdrant 嵌入式模式的文件锁）：

```powershell
# 1) 准备语料：把仓库里的文档拷成 staging 目录（幂等，映射写在脚本里）
powershell -NoProfile -ExecutionPolicy Bypass -File rag\scripts\prepare-corpus.ps1
# 2) 入库：走 ingestion HTTP API（8101），doc_id = sha1(相对路径)[:10]
python rag\scripts\ingest_dir.py --dir data\rag\corpus --tenant public `
    --base-url http://127.0.0.1:8101 --token dev-token
```

**语料清单（21 个文件）**：`PROJECT_STRUCTURE.md`、`AGENTS.md`、`rules/`（overview / common / knowledge_pitfall /
start / end / agent_share）、`deploy/`（部署手册、服务器加固与反代方案）、`articles/`（3 篇技术文 + 2 篇 published）、
DDL（`schema.sql`、`sql/qqbot_schema.sql`、`sql/p2|p10|p11|p12`）。

**规则与坑**
- **doc_id 由相对路径哈希决定** → 语料目录结构一旦改了，同一内容会变成新文档（重复）。
  要增量更新就保持 `prepare-corpus.ps1` 里的 dst 路径不变。
- `.sql` 不在上传白名单（`.md/.markdown/.txt/.pdf/.docx`）→ DDL 一律转 `.txt` 再入。
- `prepare-corpus.ps1` 必须是 **UTF-8 with BOM**（PowerShell 5.1 按 ANSI 读无 BOM 文件 → 中文路径全乱）。
  文件名带 `？` `“”` 全角标点的源文件（`articles/published/` 两篇）已改名为 ASCII。
- 暂未入库（怕过时内容引噪音）：`PLAN.md`、`rules/archive_*.md`、`rules/handover_agent*.md`、`sql/blog_*.sql`。

**扩库前后评测对比**（`tools/rag-eval`，50 题，judge=rule）

| 指标 | 12 篇 | 33 篇 | 说明 |
|---|---|---|---|
| recall@5 | 0.933 | 0.933 | 持平 |
| mrr | 0.967 | 0.911 | ↓ 库大了同类内容挤位 |
| ndcg@10 | 0.941 | 0.900 | ↓ 同上 |
| permission_leaks | 0 | 0 | 私有文档未泄漏 |
| abstain_accuracy | 0.70 | 0.65 | ↓ |
| p95_ms | 18 | 25 | 库大了检索略慢 |

评测题是针对旧 12 篇出的，**测不出新增文档的价值**；实测新领域问题（项目结构 / 好感度暴击 / 安全加固 /
进程保护）都能命中对应文档，混合检索的 `hybrid-rrf` 路径在真实查询里生效。
把 `RAG_MIN_SCORE` 提到 0.45 后指标**完全不变** → 精度下降不是弱命中造成的，只能靠重排解决。

## 12. 本地重排（2026-12-03 启用，跑在本机）

扩库到 371 chunk 后重排才划算，而且**必须跑在本机**（服务器 1.6G 扛不住，见第 9 节事故）。
本机 8 核 / 15.2G 内存，重排模型常驻不心疼。

**模型**：`data/models/bge-reranker-base-onnx/`
- `model.int8.onnx` **267M**（FP32 1.1G → INT8），`OnnxReranker` 优先加载它；
- tokenizer 文件必须与模型同目录（`tokenizer.json` / `sentencepiece.bpe.model` / `config.json` …）。

**配置**（`rag/.env.b`）
```
RAG_RERANK_PROVIDER=local
RAG_RERANK_MODEL_PATH=<LOCAL_DIR>\Word\QQbot\data\models\bge-reranker-base-onnx
RAG_RERANK_MAX_LENGTH=192     # 长 chunk 的交叉编码很贵
RAG_RERANK_THREADS=8          # 本机物理核
RAG_RERANK_CANDIDATES=12      # 候选数（延迟线性上涨）
```

**延迟与 bot 超时的平衡**：bot 侧 `RAG_TIMEOUT_MS=2500`，重排是逐条 pair 推理，
20 候选 / 256 token 实测 **1.5~3.3s（会超时）** → 压到 12 候选 / 192 token 后 p95 **774ms**，安全。
推理耗时与候选数、序列长度都近似线性，先压这两个再动线程数。

**指标**（`tools/rag-eval` 50 题，judge=rule）

| 配置 | recall@5 | mrr | ndcg@10 | 权限泄漏 | abstain | p95 |
|---|---|---|---|---|---|---|
| 12 篇 · 无重排 | 0.933 | 0.967 | 0.941 | 0 | 0.70 | 18ms |
| 33 篇 · 无重排 | 0.933 | 0.911 | 0.900 | 0 | 0.65 | 25ms |
| **33 篇 · 重排** | **0.933** | **0.933** | **0.916** | **0** | 0.65 | 774ms |

重排把扩库带来的排序损失拉回大半（mrr +0.022 / ndcg +0.016），剩下那点差距是"库大了同类内容抢位"的结构性代价。

**坑**
- 改 `.env.b` 后**必须重启 bat 进程**（`start-home-b.bat`）——它在启动时把变量读进环境，
  只杀 python 重启循环读到的还是旧值（本机踩过）。
- Windows 上 `quantize_dynamic` 会报 `model-inferred.onnx` 找不到 → 把 `TMPDIR/TEMP/TMP`
  指到**英文路径**（如 `D:\tmp\ragquant`）。
- bge-reranker 是 XLM-R 系 → tokenizer 需要 `sentencepiece`（已加进 `requirements*.txt`）；
  只装 `transformers` 会报 "Couldn't instantiate the backend tokenizer"。
- `OnnxReranker.score` 一次最多 8 条（`_BATCH`），候选多时自动分批。
- 重排器**懒加载**且只在有候选时才加载：没有候选的请求不必把 267M 模型拉进内存
  （修掉"空结果请求要等 2.4s 加载模型"的问题）。
- 对外 `score` 字段 = **最终排序依据**：有重排分用重排分，其次向量分，都没有才退 RRF 分。

### 2026-12-03 增补：本地重排在 1.6G 机器上不现实，改走 API

**事故记录（勿重复）**：在服务器上跑 `onnxruntime.quantization.quantize_dynamic`（1.1G FP32 → INT8）
把机器内存打爆，SSH 完全连不上（ping 通、sshd 分配不出内存），只能从阿里云控制台重启。
原因：① 量化容器**没有加 mem_limit**；② 第一次前台跑超时被杀后**远端 docker 进程仍在跑**，
我又起了第二个，1.6G 机器上两个 ~1.2G 进程同时量化 → 必炸。
**铁律**：① 任何模型量化/大内存任务**不在服务器上跑**，本机做（Windows 上
`quantize_dynamic` 会报 `model-inferred.onnx` 找不到，把 TMPDIR 指到英文路径即可绕开），
量化产物再 scp 上去；② 跑长任务前先 `docker run --memory=512m` 限死；③ 超时被杀后**先确认远端进程死透**再重试。

**因此重排改走 API**（零本地内存）：

```bash
# /opt/youyou/rag/.env 追加（二选一）
# 阿里云百炼 qwen3-rerank（推荐：中文强、国内直连、新人有免费额度）
RAG_RERANK_PROVIDER=api
RAG_RERANK_API_STYLE=bailian
RAG_RERANK_API_URL=https://dashscope.aliyuncs.com/api/v1/services/rerank/text-rerank/text-rerank
RAG_RERANK_API_MODEL=qwen3-rerank
RAG_RERANK_API_KEY=<DASHSCOPE_API_KEY>

# 或硅基流动 bge-reranker-v2-m3
RAG_RERANK_PROVIDER=api
RAG_RERANK_API_STYLE=siliconflow
RAG_RERANK_API_URL=https://api.siliconflow.cn/v1/rerank
RAG_RERANK_API_MODEL=BAAI/bge-reranker-v2-m3
RAG_RERANK_API_KEY=<SF_API_KEY>
```
- 成本量级：一次检索 20 个 chunk ≈ 3~5K tokens，约 0.002~0.005 元/次；
  bot 实际一天几十次检索，月成本几块钱，新人免费额度基本够长期跑。
- 降级：key 失效/接口报错/超时 → 自动退回 RRF 顺序，检索不中断（日志有 warn）。
- 验证：`/api/v1/index/status` 的 `reranker` 应为 `api-reranker`；search 返回里出现 `rerank_score`。
