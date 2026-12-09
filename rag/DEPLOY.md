# RAG 部署

## 依赖

- Python 3.10+
- MySQL 8（ngram FTS 需要 InnoDB 全文索引；不配 MySQL 时回落 SQLite，只有向量召回）
- 可选：Docker + Compose（用容器跑 ingestion / retrieval / Qdrant）
- 可选：GPU（不必须，CPU 跑 bge-small 足够）

## 方式一：本机单进程

```powershell
python -m pip install -r rag\requirements.txt
python rag\scripts\download_embed_model.py

# 建库（名字随意，和 RAG_DB_URL 对齐即可）
mysql -uroot -p -e "CREATE DATABASE qqbot_rag DEFAULT CHARSET utf8mb4;"

Copy-Item rag\.env.b.example rag\.env.b
# 填 RAG_DB_URL / RAG_TOKEN，按需改模型路径
python -m rag.dev_server
```

启动后：

- 检索：`http://127.0.0.1:8100`
- 入库：`http://127.0.0.1:8101`
- 浏览页：`http://127.0.0.1:8100/ui`

## 方式二：Docker Compose

`rag/docker-compose.yml` 定义了 qdrant、ingestion、retrieval 三个服务：

```bash
cd rag
cp .env.b.example .env
# 填 RAG_DB_URL / RAG_TOKEN；容器里连宿主机 MySQL 用 host.docker.internal 或实际 IP
docker compose up -d --build
```

模型目录要挂进容器（compose 里已按 `data/models` 约定挂载）。首次启动前先在本机跑一次 `download_embed_model.py`，或者把模型放进挂载目录。

## 方式三：分离部署

ingestion 和 retrieval 可以分开跑在不同机器：

- 两者必须连**同一个 MySQL 与同一个 Qdrant**
- 两边 `RAG_TOKEN` 必须一致
- 跨机时只开在私网（WireGuard / Tailscale / 安全组白名单），不要直接暴露 8100/8101

## 验证

```bash
curl http://127.0.0.1:8100/health

curl http://127.0.0.1:8100/api/v1/index/status \
  -H "X-RAG-Token: your-token"

curl -X POST http://127.0.0.1:8100/api/v1/retrieval/search \
  -H "X-RAG-Token: your-token" -H "Content-Type: application/json" \
  -d '{"query":"许愿接口要传哪些字段","tenant":"public","top_k":5}'
```

`index/status` 里能看到当前 collection、embedder 与 chunk 数；返回 401 说明 token 没对上。

## 开机自启

**Linux（systemd）**

```ini
[Unit]
Description=RAG retrieval
After=network.target mysql.service

[Service]
WorkingDirectory=/opt/qqbot
EnvironmentFile=/opt/qqbot/rag/.env
ExecStart=/usr/bin/python3 -m rag.dev_server
Restart=on-failure

[Install]
WantedBy=multi-user.target
```

**Windows**

用任务计划程序，触发器选“登录时”，操作指向 `pythonw.exe -m rag.dev_server`；仓库里的 `rag/register-autostart.bat` 是一个可参考的模板。

## 备份

- MySQL：`mysqldump qqbot_rag > rag.sql`
- Qdrant 嵌入式：直接打包 `data/rag/qdrant*` 目录
- 模型文件不用备份，可以从源重新下载

## 排错

| 现象 | 排查 |
|---|---|
| 401 invalid rag token | 请求头 `X-RAG-Token` 与 `RAG_TOKEN` 不一致 |
| 检索结果为空 | 文档没入库 / tenant 不匹配 / `RAG_MIN_SCORE` 过高 |
| 精确串搜不到 | MySQL 未建 ngram FTS 索引，或 `recall_mode=vector` |
| 启动报模型不存在 | 没跑 `download_embed_model.py`，或路径不对 |
| 端口被占用 | 8100/8101 已被其他进程占用，改端口或先停旧进程 |
| 内存吃紧 | 换更小模型、关本地重排、把 `RAG_EMBED_THREADS` 调低 |