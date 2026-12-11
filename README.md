<div align="center">

# AI Companion Hub

![Java 17](https://img.shields.io/badge/Java-17-orange?style=flat-square&logo=openjdk&logoColor=white) ![Spring Boot 3.5](https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F?style=flat-square&logo=springboot&logoColor=white) ![MySQL 8](https://img.shields.io/badge/MySQL-8-4479A1?style=flat-square&logo=mysql&logoColor=white) ![Redis 7](https://img.shields.io/badge/Redis-7-DC382D?style=flat-square&logo=redis&logoColor=white) ![Python 3](https://img.shields.io/badge/Python-3.10-3776AB?style=flat-square&logo=python&logoColor=white) ![RAG](https://img.shields.io/badge/RAG-Qdrant%20%2B%20BGE-2F6F6F?style=flat-square) ![LLM](https://img.shields.io/badge/LLM-OpenAI%20Compatible-412991?style=flat-square) ![Docker](https://img.shields.io/badge/Docker-compose-2496ED?style=flat-square&logo=docker&logoColor=white) ![License](https://img.shields.io/badge/License-MIT-blue?style=flat-square)

![Stars](https://img.shields.io/github/stars/Kasin-Aamir/ai-companion-hub?style=flat-square) ![Last commit](https://img.shields.io/github/last-commit/Kasin-Aamir/ai-companion-hub?style=flat-square)

</div>


一套**多平台**的自托管 AI 伴侣：同一份人设、记忆与好感度，同时跑在 QQ、微信、抖音、QQ 空间和桌面宠物上；内置**可插拔 RAG 知识库**，让回复能引用你自己的文档，而不是只靠模型记忆。

> 定位是「自托管、单机、可改造」的个人项目，不是多租户 SaaS。默认按一台 2C2G 的廉价云服务器设计（bot 容器 `mem_limit: 512m`），也支持 Windows 本机直跑。

> 项目始于 2026.10，仓库自 2026.11.30 起纳入版本管理（更早的开发在本地进行，未进入提交历史）。

## 截图

**后台仪表盘** — 消息统计、好感度档位、记忆与成就计数、活跃时段分布

![后台仪表盘](docs/images/admin.png)

**本地服务管家** — 启停本机的 RAG / TTS / ComfyUI / frpc / 桌宠 / NapCat，5 秒轮询端口与进程（该工具不在本仓库内，截图示意）

![本地服务管家](docs/images/services.png)

## 为什么不是又一个 QQ 机器人

大部分 QQ bot 止步于「接消息 → 调模型 → 回消息」。这个项目多做两件事：

1. **多渠道统一人格**：QQ、微信、抖音、空间、桌面宠物共用一套状态机（历史、好感度、记忆、限频、静默时段），在哪个平台说话都是同一个「她」，而不是五个各自为政的机器人。
2. **RAG 知识库**：文档入库后混合检索（向量 + 词面 + RRF + 重排），由分类器决定这轮要不要查；检索超时或服务挂掉自动降级为纯对话，不阻塞聊天。

## 渠道矩阵

| 渠道 | 接入方式 | 能做什么 | 默认 |
|---|---|---|---|
| **QQ** | NapCat / OneBot 11 WebSocket | 私聊、群聊、关键词唤醒、主动消息、戳一戳 | 开 |
| **微信** | WeChatPadPro HTTP | 私聊、群聊（需 @）、朋友圈发布 | 关 |
| **抖音** | media-agent（Playwright 驱动浏览器）WebSocket | 私信、刷 feed、评论、分享视频 | 关 |
| **QQ 空间** | NapCat + qzone 模块 | 说说发布、浏览与互动 | 关 |
| **桌面宠物** | 自定义 WebSocket | 触摸互动、投屏观察、主动推送 | 关 |

所有渠道共用同一套会话与状态模型（`ChatSession` + 记忆/好感度/限频），新增渠道只需实现「收消息 / 发消息」两端，调度与人格不用改。

## RAG 知识库

`rag/` 是独立的 Python 服务，同一套服务可同机跑单进程，也可拆开分离部署（例如检索跑在本机显卡/CPU，bot 跑在云服务器，中间走内网 VPN）：

```
文档 (md/txt/pdf/docx)
   │
   ▼
rag-ingestion :8101        解析 → 分块 → 去重 → BGE Embedding → 入库
   │                       MySQL 存文档/版本/任务元数据
   │                       Qdrant 存向量（默认嵌入式，零 Docker）
   ▼
rag-retrieval :8100        查询向量化
   ├─ 向量召回 top-k
   ├─ MySQL ngram FTS 词面召回（专名/编号/精确串）
   ├─ RRF 融合两路结果
   ├─ 可选重排（bge-reranker ONNX INT8 / 外部 API）
   ├─ 分类器闸门（闲聊直答，不查库）
   └─ 上下文拼装 + token 预算
   │
   ▼
bot (RagContextClient) ── 超时/故障 60s 熔断 → 退回纯对话
```

设计取舍：

- **不迷信向量**：专有名词、编号、配置键名靠向量召回经常漏，所以保留 MySQL ngram FTS 做第二路，再用 RRF 合并。
- **能省则省**：分类器用 embedding 质心判断「这轮像不像闲聊」，高置信度直接跳过检索，省一次往返。
- **失败不阻塞**：检索有硬超时，RAG 挂掉时 bot 正常聊天，只是没有引用。
- **租户隔离**：检索接口带 `X-RAG-Token`，文档按租户过滤，`public` 与私有知识库分开。

## 技术栈

- Java 17 / Spring Boot 3.5.16 / MyBatis-Plus
- MySQL 8（业务、记忆、RAG 元数据与 FTS）+ Redis 7（会话状态、限频、缓存）
- NapCat（QQ 协议端，OneBot 11 WebSocket，`ws://127.0.0.1:4100`）
- 大模型：任意 OpenAI 兼容 Chat Completions 接口（OpenAI / 智谱 / DeepSeek / 本地 vLLM 均可），支持视觉模型读图
- 可选：Python RAG 服务（`rag/`）、GPT-SoVITS / edge-tts 语音、ComfyUI 生图

## 主要能力

| 模块 | 说明 |
|---|---|
| 对话 | 单人/群聊，人设与提示词可配（人设文件外置），支持视觉模型读图 |
| 记忆 | 长期记忆入库 + 权重衰减，按相关性注入上下文 |
| 好感度 | 分档位、有每日上限与越界惩罚 |
| 主动消息 | 定时搭话、问候、晚安、纪念日，离线时整轮跳过 |
| 群聊 | 关键词唤醒、@ 回应、屏蔽名单 |
| 语音 | 本地 GPT-SoVITS / 云端 TTS / 预设音色，失败自动降级纯文本 |
| 生图 | ComfyUI 工作流（需自备角色 LoRA，本仓库不含模型权重），超时或不可用时回退库存图 |
| RAG | 文档入库、混合检索、重排、检索闸门与熔断降级 |
| 许愿 | 「许愿 xxx」发到你的博客许愿墙 API（地址可配，失败自动降级为聊天） |
| 后台 | `/admin.html` 全量配置热更新、记忆管理、画廊、Token 用量统计、GitHub 反馈入口（全程匿名投递，机器人代发 Issue，不用登录 GitHub，见 `docs/FEEDBACK.md`） |

## 目录结构

```
src/main/java/com/zh/
  agent/      对话编排、提示词组装、回复解析、记忆维护、RAG 客户端
  client/     NapCat / 大模型 / TTS / ComfyUI 等外部调用
  controller/ 后台与业务 HTTP 接口
  service/    业务服务
  task/       定时任务（主动消息、问候、探活等）
  state/      Redis 状态与限频
  tts/        语音引擎（本地/云端/预设）
  wechat/     微信通道（WeChatPadPro）
  media/      抖音通道（media-agent）
  qzone/      QQ 空间
  pet/        桌面宠物
rag/          Python 检索服务：解析、切块、向量化、混合召回、重排
sql/          建表脚本
deploy/       部署物料（Dockerfile、compose、安装脚本）
tools/        RAG 评测等辅助工具
data/         ComfyUI 工作流与运行时数据
docs/         架构说明（ARCHITECTURE.md）、接口文档（API.md）、反馈入口（FEEDBACK.md）
```

架构分层、消息主链路与 RAG 链路见 [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)；HTTP 与 WebSocket 接口见 [`docs/API.md`](docs/API.md)；反馈入口的用法与配置见 [`docs/FEEDBACK.md`](docs/FEEDBACK.md)。

## 本地跑起来

前置：JDK 17、Maven、MySQL 8、Redis 7、已登录的 NapCat。RAG 是可选的，不装也能聊天。

```bash
# 1. 建库建表
mysql -uroot -p -e "CREATE DATABASE qqbot DEFAULT CHARSET utf8mb4;"
mysql -uroot -p qqbot < schema.sql

# 2. 配置
cp src/main/resources/application.example.yml src/main/resources/application.yml
#    用环境变量或直接填写：MYSQL_URL / DB_USERNAME / DB_PASSWORD / REDIS_HOST / REDIS_PORT
cp bot-config.template.json bot-config.json
#    至少填：apiKey、selfQq（机器人 QQ）、masterQq（对方 QQ）、napcatUrl、adminKey

# 3. 构建
mvn clean package -DskipTests

# 4. 启动
java -javaagent:target/QQbot-0.0.1-SNAPSHOT-encrypted.jar \
     -cp "target/QQbot-0.0.1-SNAPSHOT-encrypted.jar;target/lib/*" \
     com.zh.SpringBootQQbotApplication
# Linux 把 classpath 分隔符 ; 换成 :
```

打开 `http://127.0.0.1:8080/admin.html`，输入 `bot-config.json` 里的 `adminKey`。

### 可选：把 RAG 跑起来

```bash
pip install -r rag/requirements.txt
python rag/scripts/download_embed_model.py     # 首次下载 bge-small-zh
cp rag/.env.b.example rag/.env.b               # 填 DB 与 RAG_TOKEN
rag/start-home-b.bat                           # 或 python -m rag.dev_server
```

然后在后台把 `ragBaseUrl` 指到 `http://127.0.0.1:8100`，`ragToken` 与 `.env.b` 里的 `RAG_TOKEN` 一致。

## 云端部署

见 [`deploy/README.md`](deploy/README.md)：一份 Docker Compose，bot + MySQL + Redis + NapCat，四步跑起来。

```bash
mvn clean package -DskipTests
mkdir -p deploy/app
cp target/QQbot-0.0.1-SNAPSHOT-encrypted.jar deploy/app/QQbot.jar
cp -r target/lib deploy/app/lib

mkdir -p deploy/runtime
cp bot-config.template.json deploy/runtime/bot-config.json
cp deploy/.env.example deploy/.env      # 改 MYSQL_ROOT_PASSWORD

cd deploy && docker compose up -d --build
```

NapCat 首次登录：`ssh -L 6099:127.0.0.1:6099 root@你的服务器` → 浏览器开 `http://127.0.0.1:6099` 扫码 → 网络配置里新建 WebSocket 服务端 `0.0.0.0:4100`，格式 `array`。

## 安全须知

- **`adminKey` 留空时后台接口不鉴权**，只适合本机调试。公网部署务必设置一个随机长串（自己设一个随机长串）。
- 后台密钥同时支持 `X-Admin-Key` 头和 `?adminKey=` 查询参数（后者是给 `<img>` 这类无法带头的场景用的，会进访问日志）。
- 3306 / 6379 / 4100 / 6099 在 compose 里只绑 `127.0.0.1`，别改。
- RAG 的 `:8100` 若跨机暴露，必须带 `X-RAG-Token`，并只开在内网 VPN 等私网。
- `bot-config.json`、`application.yml`、`persona/profile.md`、`rag/.env*` 都已在 `.gitignore` 里，别提交。
- 发现安全问题请按 `SECURITY.md` 的方式反馈，不要开公开 issue。

## 已知限制

- 默认 `mvn package` 会执行 ProGuard 混淆 + ClassFinal 字节码加密（`pom.xml` 的 package 阶段），产物需要 `-javaagent` 启动。想构建普通可读 jar，注释掉 `proguard-maven-plugin`、`maven-antrun-plugin`、`classfinal-maven-plugin` 三段即可。
- 单实例设计，状态放 Redis，未做多副本一致性。
- 微信与抖音通道依赖第三方协议端（WeChatPadPro、media-agent），它们不在本仓库内，需自行部署；平台风控可能导致掉线。
- 默认人设「幽幽」内置在 `PersonaLibrary`（与 UI 角色名统一）；想换人设时外置覆盖：
  参考 `src/main/resources/persona/profile.example.md`，复制为 `persona/custom.md`（运行时热生效）
  或 `src/main/resources/persona/profile.md`（打包内置）后修改。

## License

MIT，见 `LICENSE`。第三方依赖与素材授权见 `THIRD-PARTY-NOTICES.md`。