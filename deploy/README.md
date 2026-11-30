# 部署

单机 Docker Compose 示例：bot + MySQL 8 + Redis 7 + NapCat。适用于一台 2C2G 以上的云服务器，也适用于本机。

## 一、准备构建产物

```bash
# 仓库根目录
mvn clean package -DskipTests

mkdir -p deploy/app
cp target/QQbot-0.0.1-SNAPSHOT-encrypted.jar deploy/app/QQbot.jar
cp -r target/lib deploy/app/lib
```

`deploy/app/` 与 `deploy/runtime/` 都在 `.gitignore` 里，不会被提交。

## 二、准备配置

```bash
mkdir -p deploy/runtime
cp bot-config.template.json deploy/runtime/bot-config.json
cp deploy/.env.example deploy/.env

# 改这两个文件：
#   deploy/.env                      -> MYSQL_ROOT_PASSWORD
#   deploy/runtime/bot-config.json   -> apiKey / apiUrl / model / selfQq / masterQq / adminKey / napcatUrl
```

`apiKey` 填任意 OpenAI 兼容服务的 Key，`apiUrl` 填对应的 `/v1/chat/completions` 地址。

## 三、启动

```bash
cd deploy
docker compose up -d --build
docker compose logs -f bot
```

首次启动 MySQL 会自动执行 `../schema.sql` 建表。

## 四、登录 QQ（NapCat）

```bash
# 在本地开隧道
ssh -L 6099:127.0.0.1:6099 root@你的服务器

# 浏览器打开 http://127.0.0.1:6099 扫码
```

登录后进「网络配置」，新建 WebSocket 服务端：监听 `0.0.0.0:4100`，格式 `array`。

然后访问 `http://你的服务器:8080/admin.html`，输入 `bot-config.json` 里的 `adminKey`。

## 说明

- `3306 / 6379 / 4100 / 6099` 都只绑 `127.0.0.1`，不要为省事放开安全组；需要远程访问走 SSH 隧道。
- 8080 建议只对可信 IP 开放，或放到 Nginx 后面加一层 Basic Auth。
- 默认镜像入口带 `-javaagent`（对应 ProGuard + ClassFinal 构建）；若你构建的是普通 jar，改 `deploy/Dockerfile` 的 ENTRYPOINT。
- 微信 / 抖音通道依赖外部协议端（WeChatPadPro、media-agent），不在本仓库内。