# RAG 部署手册（方案 B：服务器只存 Qdrant，模型在本机）

> 适用：阿里云 1.6G ECS + 家用 Windows 主机（同一 Tailscale 网络）。
> 服务器不装 torch/BGE，只跑 Qdrant；文档切块、Embedding、检索都在本机。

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

## 4. QQbot 接入（已上线，2026-12-01）

bot 侧已注入并生效（`deploy/server/docker-compose.yml` 已同步，防止下次部署覆盖）：

`application.yml` 是部署期配置，默认关闭。服务器上把以下环境变量给 bot 容器/进程：

```
RAG_ENABLED=true
RAG_BASE_URL=http://<本机TailscaleIP>:8100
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

## 8. 与方案 A/C 的关系

- `rag/docker-compose.yml` 是“服务器跑双服务”的方案 A/C，不是当前 B。
- 方案 B 的服务器只需要 `rag/docker-compose.qdrant.yml`。
