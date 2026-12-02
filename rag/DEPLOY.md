# RAG 部署手册（线上 = 方案 A：服务器单机 ONNX/INT8；方案 B 保留作回滚）

> **当前线上形态（2026-12-02 起）= 方案 A**：服务器单机跑 Qdrant + rag-retrieval（onnxruntime INT8，无 torch），
> bot `RAG_BASE_URL=http://127.0.0.1:8100`，本机是否开机不影响 bot。**第 9 节是 A 的部署实录**。
> 第 1~7 节是**方案 B**（服务器只存 Qdrant、模型在本机、走 Tailscale）：2026-12-01 首次切流用过，
> 现为回滚/离线开发形态，适用阿里云 1.6G ECS + 家用 Windows 主机同一 tailnet。

## 1. 拓扑

```
QQbot（阿里云，host 网络）
   │  RAG_BASE_URL=http://<本机TailscaleIP>:8100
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

## 8. 方案 A / B 的关系（A = 线上，B = 回滚）

- **方案 A（2026-12-02 切流，当前线上）**：服务器单机跑 Qdrant + ONNX/INT8 retrieval，见第 9 节实录；compose 是 `rag/docker-compose.a.yml`。
- **方案 B（2026-12-01 首次切流，现为回滚/离线开发）**：服务器只跑 Qdrant、本机跑双服务，见第 1~7 节；本机资产（`start-home-b.bat` + `.env.b`）完整保留，服务器只需要 `rag/docker-compose.qdrant.yml`。
- `rag/docker-compose.yml` 是早期“服务器跑 torch 双服务”的草稿（torch 太重，已弃用）。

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
