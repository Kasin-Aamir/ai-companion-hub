# 架构说明

本文描述 AI Companion Hub 的模块分层、消息主链路、RAG 检索链路与部署形态。接口清单见 [`API.md`](API.md)。

## 1. 分层总览

```mermaid
flowchart TB
  subgraph CH["渠道层（收 / 发消息）"]
    QQ["QQ · NapCat / OneBot 11<br/>WebSocket"]
    WX["微信 · WeChatPadPro<br/>HTTP"]
    DY["抖音 · media-agent<br/>WebSocket"]
    QZ["QQ 空间 · qzone"]
    PET["桌面宠物<br/>WebSocket /ws/pet"]
  end

  subgraph ORCH["编排层（策略与人设）"]
    MH["MessageHandler<br/>统一消息入口"]
    GATE["GroupChatGate / @ 点名 / 唤醒词"]
    SWF["SensitiveWordFilter"]
    PA["PromptAssembler<br/>提示词拼装"]
    RP["ResponseParser / ReplyTagParser<br/>分条 · 情绪 · 图片标签"]
    PG["ProactiveGate<br/>主动消息闸门"]
    DG["DedupGuard<br/>幂等去重"]
  end

  subgraph CAP["能力层"]
    AI["AIService<br/>LLM 调用 + Token 计量"]
    MEM["MemoryService<br/>长期记忆"]
    AFF["AffectionPolicy<br/>好感度"]
    TTS["TtsService<br/>本地 / 云端"]
    IMG["ImageGenClient<br/>ComfyUI"]
    RAG["RagContextClient<br/>检索增强"]
    WISH["WishApiClient"]
    SRH["Tavily / Baidu<br/>联网搜索"]
  end

  subgraph TASK["定时任务"]
    T1["主动搭话 / 问候 / 晚安"]
    T2["提醒 · 闪回 · 空间随想"]
    T3["成就 · 每日进度"]
    T4["健康探活"]
  end

  subgraph STORE["存储层"]
    DB[("MySQL 8<br/>记忆 · 聊天 · 状态 · 用量")]
    RD[("Redis 7<br/>会话 · 限频 · 去重 · 状态")]
    FS[("本地文件<br/>图片 · 语音 · 工作流")]
  end

  QQ --> MH
  WX --> MH
  DY --> MH
  PET --> MH
  MH --> GATE
  GATE --> SWF
  SWF --> PA
  PA --> MEM
  PA --> RAG
  PA --> AI
  AI --> RP
  MEM --> DB
  AFF --> RD
  TASK --> PG
  PG --> MH
  RP --> QQ
  RP --> WX
  RP --> DY
  TTS --> FS
  IMG --> FS
```

要点：

- **渠道只做「收 / 发」两端**，人格、记忆、好感度、限频都在编排层，因此新增渠道不用改调度与人格。
- **所有渠道共用一个 `ChatSession` 状态模型**：历史、好感度、记忆、限频、静默时段。
- **AIService 是唯一的 LLM 出口**，统一做超时、重试、降级与 Token 流水落库。

## 2. 消息主链路

```mermaid
sequenceDiagram
  autonumber
  participant C as 渠道（QQ/微信/抖音/桌宠）
  participant H as MessageHandler
  participant G as GroupChatGate
  participant P as PromptAssembler
  participant M as MemoryService
  participant R as RagContextClient
  participant A as AIService(LLM)
  participant X as ResponseParser
  participant T as TtsService / ImageGen

  C->>H: 入站消息（统一 ChatSession）
  H->>H: DedupGuard 幂等判定
  H->>G: 群聊是否需要回应？
  G-->>H: 唤醒词命中 / 静默时段
  H->>M: 读取记忆 + 历史
  H->>R: 分类器闸门（闲聊则跳过）
  R-->>H: 检索片段（失败/超时降级为空）
  H->>P: 拼装提示词（人设 + 记忆 + 检索 + 状态）
  P->>A: Chat Completions
  A-->>H: 文本 + 情绪标签 + 图片标签
  H->>X: 解析分段 / 情绪 / 图片意图
  X->>T: 需要语音 / 生图时
  T-->>C: 文本 / 语音 / 图片
  H->>M: 异步沉淀记忆、好感度、Token 用量
```

关键设计取舍：

| 取舍 | 原因 |
|---|---|
| RAG 有硬超时，失败退回纯对话 | 检索挂掉不能阻塞聊天 |
| 分类器先判断「像不像闲聊」 | 高置信闲聊直接跳过检索，省一次往返 |
| 幂等键优先用事件 `id`，缺失时用内容指纹 | 上位机重试会原样重发 |
| 主动消息在 QQ 离线时整轮跳过 | 避免状态错乱与无效推送 |

## 3. RAG 检索链路

```mermaid
flowchart LR
  DOC["文档<br/>md / txt / pdf / docx"] --> ING["rag-ingestion :8101<br/>解析 → 分块 → 去重 → 向量化"]
  ING --> MYS[("MySQL<br/>文档 / 版本 / 任务")]
  ING --> QD[("Qdrant<br/>向量")]
  Q["用户问题"] --> CLS{"分类器<br/>像闲聊吗？"}
  CLS -->|是| SKIP["直接对话"]
  CLS -->|否| RET["rag-retrieval :8100"]
  RET --> V["向量召回 top-k"]
  RET --> F["MySQL ngram FTS 词面召回"]
  V --> RRF["RRF 融合"]
  F --> RRF
  RRF --> RR["可选重排<br/>bge-reranker ONNX INT8 / 外部 API"]
  RR --> CTX["上下文拼装 + Token 预算"]
  CTX --> LLM["LLM"]
  RET -.超时 / 故障 60s 熔断.-> SKIP
```

租户隔离：检索请求带 `X-RAG-Token`，文档按租户过滤，`public` 与私有知识库分开。

## 4. 存储模型

**MySQL（业务与记忆）**：`bot_memory`、`chat_log`、`bot_state`、`bot_state_log`、`bot_reminder`、`bot_achievement`、`bot_token_usage` 等，见 `sql/`。

**Redis（热状态）**：

| 用途 | 说明 |
|---|---|
| 会话历史 | 按会话裁剪的近期消息 |
| 限频 | 主动消息日上限、群聊发言限频（3 次 / 60s） |
| 去重 | `DedupGuard` 的幂等键，带 TTL |
| 状态 | 好感度、情绪、静默时段、在线标记 |

**本地文件**：生成的图片、语音、ComfyUI 工作流（`data/`，模型权重不入库）。

## 5. 部署形态

**单机（默认）**：一台 2C2G 云主机跑 bot + MySQL + Redis + NapCat，bot 容器限内存 512M。

**分离部署**：RAG 检索跑在有显卡/大内存的本机，bot 跑云服务器，中间走内网 VPN；RAG 仅暴露 `:8100` 且强制 `X-RAG-Token`。

```mermaid
flowchart LR
  subgraph CLOUD["云服务器"]
    BOT["bot :8080"]
    MY[("MySQL")]
    RE[("Redis")]
    NC["NapCat<br/>:4100 / :6099"]
  end
  subgraph HOME["本机 / 内网"]
    RAGS["rag-retrieval :8100<br/>rag-ingestion :8101"]
    QD2[("Qdrant")]
    TTSL["GPT-SoVITS :9880"]
    CF["ComfyUI :8188"]
  end
  BOT --> MY
  BOT --> RE
  BOT <--> NC
  BOT <-->|"内网 VPN · X-RAG-Token"| RAGS
  RAGS --> QD2
  BOT <--> TTSL
  BOT <--> CF
```

## 6. 扩展点

- **新增渠道**：实现「收消息 → `MessageHandler`」「`ResponseParser` 结果 → 发消息」两端即可，人格与调度复用。
- **新增模型 / TTS / 生图后端**：走 `AIService`、`TtsEngine`、`ComfyUI 工作流` 的现有抽象，不改编排层。
- **人设**：`PersonaLibrary` 内置默认；`persona/custom.md`（运行目录，热生效）或 `persona/profile.md`（打包内置）可覆盖。

## 工具调用循环
模型可通过 tool_calls 发起有界工具调用，注册表统一暴露检索、状态查询与联网搜索；超时或预算耗尽时降级为普通对话，不阻断主聊天链路。