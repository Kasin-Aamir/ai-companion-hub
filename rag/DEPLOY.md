# RAG 部署手册（服务器）

> 目标机：阿里云 ECS，2G 内存 + 3G swap，已跑宝塔 MySQL/Redis 与 bot/frps 容器。
> 本文只描述 RAG 两服务的部署，不动现有 bot 容器。

## 0. 前置检查

```bash
free -m                 # 至少 1.5G 可用（BGE 两服务各约 700M）
docker --version
mysql -uroot -p -e "select version()"
```

2G 机器内存紧张，优先方案：**retrieval 单独起，ingestion 用 `docker compose run --rm` 按需跑**，
或把两个 app 合并成一个进程（`python -m rag.dev_server` 仅限本机，不建议生产）。

## 1. 建库

```bash
mysql -uroot -p < rag/sql/001_init.sql
```

确认字符集：

```sql
SELECT default_character_set_name FROM information_schema.SCHEMATA WHERE schema_name='qqbot_rag';
```

## 2. 准备模型

在能联网的机器上下载后 scp（服务器无境外出口，不要指望运行时拉 HuggingFace）：

```powershell
python rag\scripts\download_embed_model.py
scp -r data\models\bge-small-zh-v1.5 root@<SERVER_IP>:/opt/youyou/rag/data/models/
```

模型 95MB，校验文件数 10 个。

## 3. 配置

```bash
cd /opt/youyou/rag
cp .env.example .env
vi .env
```

`.env` 至少要有：

```
RAG_DB_URL=mysql+pymysql://root:<password>@127.0.0.1:3306/qqbot_rag?charset=utf8mb4
RAG_TOKEN=<随机长串>
RAG_QDRANT_COLLECTION=rag_chunks_bge_v1
RAG_EMBED_PROVIDER=local
```

不要把密码提交进 git。

## 4. 启动

```bash
docker compose up -d --build qdrant retrieval
docker compose ps
curl -s http://127.0.0.1:8100/health
curl -s -H "X-RAG-Token: $RAG_TOKEN" http://127.0.0.1:8100/api/v1/index/status
```

首次启动 Qdrant 会建 collection（第一次入库时）。

## 5. 灌库

在服务器上（或本机通过 SSH 隧道）跑批量入库：

```bash
python -m rag.scripts.ingest_dir --dir /opt/youyou/knowledge --tenant public \
  --base-url http://127.0.0.1:8101 --token "$RAG_TOKEN"
```

单个文件也可以用 HTTP 直传：

```bash
curl -X POST http://127.0.0.1:8101/api/v1/documents \
  -H "X-RAG-Token: $RAG_TOKEN" -H "Content-Type: application/json" \
  -d '{"doc_id":"doc-001","title":"...","content":"...","tenant":"public"}'
```

入库后等 `pending_tasks == 0`，记录 `index_version`。

## 6. QQbot 接入

`application.yml` / 环境变量（默认关闭）：

```
rag:
  enabled: true
  base-url: http://127.0.0.1:8100
  token: ${RAG_TOKEN}
  timeout-ms: 1500
  top-k: 5
```

开启前先在测试环境验证：`RAG_ENABLED=false` 时行为与现状完全一致；开启后检索失败必须回落普通对话。

## 7. 回滚

```bash
docker compose stop retrieval ingestion
# bot 侧把 rag.enabled 改回 false 并重启
```

Qdrant 数据在 `./data/qdrant`，删掉即可重建；MySQL 里 `rag_*` 表与业务表无耦合。

## 8. 观测

- 服务日志：`docker logs -f youyou-rag-retrieval`
- 关键日志：`search trace=<id> tenant=<t> hits=<n> took=<ms>`
- 索引状态：`/api/v1/index/status`
- 慢查询：`took_ms > 200` 时先查 Qdrant 内存与 collection 大小。
