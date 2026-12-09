# QQbot

一个跑在 QQ 上的个人 AI 助手：接入 NapCat（OneBot 11）收发消息，用大模型做对话与决策，带长期记忆、好感度、主动消息、语音、生图、空间动态等能力，附一套网页后台做配置热更新。

> 定位是「自托管、单机、可改造」的个人项目，不是多租户 SaaS。默认按一台 2C2G 的廉价云服务器设计（bot 容器 `mem_limit: 512m`）。

## 技术栈

- Java 17 / Spring Boot 3.5.16 / MyBatis-Plus
- MySQL 8（业务与记忆持久化）+ Redis 7（会话状态、限频、缓存）
- NapCat（QQ 协议端，OneBot 11 WebSocket，`ws://127.0.0.1:4100`）
- 大模型：OpenAI 兼容的 Chat Completions 接口（默认智谱 GLM）
- 可选：Python RAG 服务（`rag/`）、GPT-SoVITS / edge-tts 语音、ComfyUI 生图

## 主要能力

| 模块 | 说明 |
|---|---|
| 对话 | 单人/群聊，人设与提示词可配，支持视觉模型读图 |
| 记忆 | 长期记忆入库 + 权重衰减，按相关性注入上下文 |
| 好感度 | 分档位、有每日上限与越界惩罚 |
| 主动消息 | 定时搭话、问候、晚安、纪念日，离线时整轮跳过 |
| 群聊 | 关键词唤醒、概率插话、屏蔽名单 |
| 语音 | 本地 GPT-SoVITS / 云端 TTS / 预设音色，失败自动降级纯文本 |
| 生图 | ComfyUI 工作流，超时或不可用时回退库存图 |
| 空间/宠物 | QQ 空间说说的发布与浏览、宠物互动 |
| 后台 | `/admin.html` 全量配置热更新、记忆管理、画廊、Token 用量统计 |
| RAG | 可选的知识库检索，带「是否需要检索」分类器闸门 |

## 目录结构

```
src/main/java/com/zh/
  agent/      对话编排、提示词组装、回复解析、记忆维护
  client/     NapCat / 大模型 / TTS / ComfyUI 等外部调用
  controller/ 后台与业务 HTTP 接口
  service/    业务服务
  task/       定时任务（主动消息、问候、探活等）
  state/      Redis 状态
  tts/        语音引擎（本地/云端/预设）
  wechat/     微信通道（可选，WeChatPadPro）
  media/      媒体通道（可选）
rag/          Python 检索服务：解析、切块、向量化、召回、重排
sql/          建表脚本
deploy/       部署物料（Dockerfile、compose、安装脚本）
tools/        RAG 评测等辅助工具
data/         ComfyUI 工作流与运行时数据
```

## 本地跑起来

前置：JDK 17、Maven、MySQL 8、Redis 7、已登录的 NapCat。

```bash
# 1. 建库建表
mysql -uroot -p -e "CREATE DATABASE qqbot DEFAULT CHARSET utf8mb4;"
mysql -uroot -p qqbot < schema.sql

# 2. 配置
cp src/main/resources/application.example.yml src/main/resources/application.yml
#    用环境变量或直接填写：MYSQL_URL / DB_USERNAME / DB_PASSWORD / REDIS_HOST / REDIS_PORT
cp deploy/用户交付版/bot-config.template.json bot-config.json
#    至少填：zhipuKey、selfQq（机器人 QQ）、masterQq（主人 QQ）、napcatUrl、adminKey

# 3. 构建
mvn clean package -DskipTests

# 4. 启动
java -javaagent:target/QQbot-0.0.1-SNAPSHOT-encrypted.jar \
     -cp "target/QQbot-0.0.1-SNAPSHOT-encrypted.jar;target/lib/*" \
     com.zh.SpringBootQQbotApplication
# Linux 把 classpath 分隔符 ; 换成 :
```

打开 `http://127.0.0.1:8080/admin.html`，输入 `bot-config.json` 里的 `adminKey`。

## 云端部署

见 `deploy/用户交付版/`：

```bash
# 在服务器上，先把 mvn 打出的加密 jar 与 target/lib 放进 bot/
cp target/QQbot-0.0.1-SNAPSHOT-encrypted.jar deploy/用户交付版/bot/QQbot-encrypted.jar
cp -r target/lib deploy/用户交付版/bot/lib

cd deploy/用户交付版
cp .env.example .env && vi .env      # 改 MYSQL_ROOT_PASSWORD
bash install.sh
```

`install.sh` 会装 Docker、建 2G swap、生成 `bot-config.json`、随机生成后台 `adminKey`，然后 `docker compose up -d --build`。

NapCat 首次登录：`ssh -L 6099:127.0.0.1:6099 root@你的服务器` → 浏览器开 `http://127.0.0.1:6099` 扫码 → 网络配置里新建 WebSocket 服务端 `0.0.0.0:4100`，格式 `array`。

## 安全须知

- **`adminKey` 留空时后台接口不鉴权**，只适合本机调试。公网部署务必设置一个随机长串（`install.sh` 已自动生成）。
- 后台密钥同时支持 `X-Admin-Key` 头和 `?adminKey=` 查询参数（后者是给 `<img>` 这类无法带头的场景用的，会进访问日志）。
- 3306 / 6379 / 4100 / 6099 在 compose 里只绑 `127.0.0.1`，别改。
- `bot-config.json`、`application.yml`、`persona/profile.md` 都已在 `.gitignore` 里，别提交。
- 发现安全问题请按 `SECURITY.md` 的方式反馈，不要开公开 issue。

## 已知限制

- 默认 `mvn package` 会执行 ProGuard 混淆 + ClassFinal 字节码加密（`pom.xml` 的 package 阶段），产物需要 `-javaagent` 启动。如果你想构建普通可读 jar，注释掉 `proguard-maven-plugin`、`maven-antrun-plugin`、`classfinal-maven-plugin` 三段即可。
- 单实例设计，状态放 Redis，未做多副本一致性。
- 未附带默认人设（`persona/profile.md` 被排除），首次启动会走内置兜底人设。

## License

MIT，见 `LICENSE`。第三方依赖与素材授权见 `THIRD-PARTY-NOTICES.md`。