# 接口说明

默认监听 `http://127.0.0.1:8080`。除特别说明外，请求与响应均为 JSON（UTF-8）。

> 改造接口前请先读文末「设计说明与已知不足」，其中记录了当前契约的已知问题与连带影响。

## 鉴权约定

| 范围 | 方式 |
|---|---|
| `/api/admin/**`、`/api/wechat/**` | 请求头 `X-Admin-Key: <adminKey>`；个别无法自定义头的场景（如 `<img>`）可用查询参数 `?adminKey=` |
| `/api/event` | 请求头 `X-Alert-Token: <alertToken>`（未配置 `alertToken` 时不校验） |
| 其余接口 | 无鉴权（建议只在内网 / 反代后暴露） |

`adminKey`、`alertToken` 留空时对应校验被跳过，仅适合本机调试。两者都在后台热更新，改完立即生效。

通用返回形如 `{"success": true, ...}`，失败为 `{"success": false, "msg": "..."}`；鉴权失败返回 `401` 与 `{"needAuth": true, "msg": "后台密钥缺失或错误"}`。

## 后台接口（`/api/admin/**`）

| 方法 | 路径 | 参数 | 说明 |
|---|---|---|---|
| GET | `/api/admin/load` | — | 读取全量配置（`bot-config.json` 的键值） |
| POST | `/api/admin/save` | body：`{key: "value", ...}` | 全量写回配置并热生效（必须先 `load` 再合并，`save` 是整份覆盖） |
| GET | `/api/admin/healthcheck` | — | 依赖健康检查：`ok`、`totalMs`、`items[]{name,ok,detail,ms,optional}` |
| GET | `/api/admin/gamification/list` | `userId` | 成就 / 任务进度 |
| GET | `/api/admin/memory/list` | `userId`、`type?`、`archived?` | 记忆列表，可按类型与归档状态筛选 |
| POST | `/api/admin/memory/update` | body：`{id, content?, tags?, importance?(1-10), memType?}` | 修改单条记忆 |
| POST | `/api/admin/memory/archive` | body：`{id, archived?}`（`archived` 默认 `1`） | 归档 / 取消归档记忆 |
| GET | `/api/admin/memory/tree` | `userId` | 记忆星图数据（按权重/关联） |
| GET | `/api/admin/state/history` | `userId`、`days?`（默认 7，限 1-90） | 状态变更历史 |
| GET | `/api/admin/gallery/list` | — | 最近 60 张生成图 |
| GET | `/api/admin/gallery/file` | `path`、`adminKey` | 返回图片字节（`image/jpeg` / `image/png`），供 `<img>` 直接引用 |
| GET | `/api/admin/chatlog/list` | `userId`、`date?`、`keyword?`、`limit?`（默认 200，限 10-500） | 聊天记录查询 |
| GET | `/api/admin/dashboard/summary` | `userId` | 仪表盘汇总（总数、今日等） |
| GET | `/api/admin/token/usage` | `userId?`（默认 0）、`days?`（默认 7，限 1-90）、`limit?`（默认 200，限 10-500） | LLM Token 消耗流水 |
| POST | `/api/admin/tts/preview` | `text`、`emotion?` | 试听合成，直接返回音频字节 |
| GET | `/api/admin/tts/presets/check` | — | 校验本地预设音色映射是否可用 |
| GET | `/api/admin/feedback/status` | — | 反馈入口状态：`configured`（可代发）、`repo`、`hourlyRemaining` |
| POST | `/api/admin/feedback/submit` | body：`{category, title, body, includeEnv?}` | 机器人代发 GitHub Issue：代发服务主备 → 本机 Token 兜底 → 预填链接 |

> 注意：`/save` 是全量覆盖写。只改部分键时，务必先 `load` 取最新全量，合并后再 `save`，否则会清掉其他键。

## 微信登录触发（`/api/wechat/**`）

| 方法 | 路径 | 参数 | 说明 |
|---|---|---|---|
| POST | `/api/wechat/login/start` | — | 触发微信登录流程 |
| POST | `/api/wechat/login/check` | — | 查询登录状态 |

微信通道需自备 WeChatPadPro 协议端（`wechatApiUrl`，默认 `http://127.0.0.1:38849`）。

## 外部事件（`/api/event`）

`POST /api/event`，请求头 `X-Alert-Token`，body：

```json
{ "type": "sleep", "info": "可选补充信息", "id": "可选幂等 ID" }
```

- 已接入的 `type` 示例：`sleep`（熬夜）、`weather`（天气突变）、`away`（离开）、`clipboard`（剪贴板）、`mouse`（抓老鼠）、`coding`（久坐）。
- 幂等：优先用 `id` 作为幂等键；缺失时用 `type` + 内容指纹，10 分钟窗口内重复事件直接跳过。
- 该通道只计入主动消息「日上限」，刻意为深夜类事件跳过免打扰时段与活跃锁。

## WebSocket

### `/ws/pet` — 桌面宠物

握手时按 `petEnabled` 判定，关闭则拒绝连接。消息均为 `{"type": ...}` JSON。

| 方向 | type | 字段 | 说明 |
|---|---|---|---|
| 入站 | `poke` / `touch` | `text?` | 戳一戳 / 触摸 |
| 入站 | `ping` | — | 心跳 |
| 入站 | `call_start` | — | 开始语音通话 |
| 入站 | `call_text` | `text` | 通话中输入文字 |
| 入站 | `call_end` | — | 结束通话 |
| 出站 | `message` | `userId,nickname,isGroup,text` | 新消息提醒 |
| 出站 | `reply` | `userId,text` | 回复 |
| 出站 | `proactive` | `userId,text` | 主动消息 |
| 出站 | `state` | `userId,affection,level,levelWord,mood,daysKnown` | 状态同步 |
| 出站 | `pong` | — | 心跳应答 |
| 出站 | `call_reply` | `text` | 通话文字回复 |
| 出站 | `call_voice` | `path,emotion` | 通话语音 |
| 出站 | `screen_watch` | `enabled` | 屏幕观察开关状态 |

帧上限 2MB（屏幕截图走 base64 文本帧）。

### `/ws/media` — 媒体 agent（抖音 / B 站）

连接示例：`ws://127.0.0.1:8080/ws/media?token=<mediaAgentToken>`。握手后按 `mediaEnabled` 与 `token` 判定。

| 方向 | type | 说明 |
|---|---|---|
| 入站 | `ping` / `status` / `watch_summary` / `dm_message` / `share_done` / `comment_event` | 心跳、状态、观看摘要、私信、分享完成、评论事件 |
| 出站 | `pong` | 心跳应答 |
| 出站 | `action` | `dm_send`、`dm_share_video`、`comment_request`、`comment_send` |
| 出站 | `limits` | 观看 / 分享 / 评论的时段与日上限下发 |

## 出站依赖

| 依赖 | 默认地址 | 说明 |
|---|---|---|
| NapCat（OneBot 11） | `ws://127.0.0.1:4100` | QQ 协议端 |
| LLM | 任意 OpenAI 兼容 `/v1/chat/completions` | 主对话模型，可配视觉模型 |
| TTS | 本地 `:9880` / 云端 API | GPT-SoVITS / edge-tts / 预设音色 |
| ComfyUI | `http://127.0.0.1:8188` | 生图工作流 |
| RAG | `http://127.0.0.1:8100` | 检索增强，带 `X-RAG-Token` |
| 微信协议端 | `http://127.0.0.1:38849` | WeChatPadPro |
| media-agent | WebSocket 反连 | 抖音浏览器驱动 |

## 设计说明与已知不足

### 为什么读接口多用 GET

全仓共 19 个 HTTP 端点：**12 个 GET、7 个 POST**。逐个方法体核对过，**12 个 GET 全部只读**（查询配置、记忆、聊天记录、用量、画廊、健康检查），没有一处在 GET 里写库。写操作同样全部是 POST：`/save`、`/memory/update`、`/memory/archive`、`/tts/preview`、`/api/event`、`/api/wechat/login/*`。

所以「读用 GET、写用 POST」是有意遵循的 HTTP 语义，不是随手写的；本项目是查询远多于写入的后台型 API，GET 占比高是结果而非缺陷。

### 已知不足

以下问题真实存在，开源版本暂未改动（改动会破坏现有调用方），在此如实标注：

| # | 问题 | 影响 | 建议 |
|---|---|---|---|
| 1 | `POST /api/admin/tts/preview` 用 POST 但把 `text`、`emotion` 放在 query | 长文本进 URL，会被反代/访问日志记录，且受 URL 长度限制 | 改为请求体传参 |
| 2 | `adminKey` 允许通过 `?adminKey=` 传递 | 密钥进入访问日志、浏览器历史、`Referer` | 仅 `gallery/file` 这类 `<img>` 场景保留，其余强制走请求头 |
| 3 | `POST /api/wechat/login/check` 无请求体，本质是查询 | 语义不一致 | 改为 `GET` |
| 4 | 路径为 RPC 风格（`/load`、`/save`、`/usage`、`/login/start`），且无版本前缀 | 不利于演进与缓存语义 | 引入 `/v1`，逐步资源化 |
| 5 | controller 中没有任何 `@Valid` / `@Validated` | 入参靠手工 `Math.max/min` 夹取，越界时才兜底 | 加 Bean Validation 与统一异常 |
| 6 | CORS 为 `allowedOriginPatterns("*")` + `allowCredentials(true)` | 默认过于宽松 | 生产改为具体域名白名单 |
| 7 | `/ws/pet` 握手不鉴权，仅靠 `petEnabled` 开关；`allowedOrigins` 为 `*` | 同机部署下风险低，跨机暴露则等于无鉴权 | 增加 token 校验，与 `/ws/media` 对齐 |
| 8 | 响应只有 `success` / `msg`，无统一错误码 | 客户端难以区分失败原因 | 引入错误码枚举 |

### 改动的连带影响

若要修正上述接口契约，需要同步修改的调用方：

- **前端静态页**：`/api/admin/load`、`/api/admin/save`、`/api/admin/tts/preview`、`/api/wechat/login/check`、`/api/admin/gallery/file` 各在 `admin.html` / `admin/pages-config.js` / `admin/pages-data.js` 中被引用，改一处要跟着改前端。
- **仓库外客户端**：桌宠（`/ws/pet`）、media-agent（`/ws/media`）均为独立进程，协议改动需同步升级。

因此本版本只做文档标注，不改动当前接口契约。