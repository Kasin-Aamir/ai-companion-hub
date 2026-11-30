package com.zh.config;

import java.util.List;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * QQ 机器人全局配置（替代散落在代码里的硬编码常量）
 * 所有值均支持环境变量覆盖，详见 application.yml
 */
@Data
@Component
@ConfigurationProperties(prefix = "bot")
public class QQBotProperties {

    /** NapCat WebSocket 地址（默认与 application.yml 一致=4100；本机调试由 bot-config.json 覆盖为 6100） */
    private String napcatUrl = "ws://127.0.0.1:4100";

    /** 主人大号 QQ */
    private long masterQq;

    /** 机器人自身 QQ（戳一戳目标校验用；0 表示不校验，向后兼容） */
    private long selfQq;

    /** 需要忽略的 QQ（小号） */
    private long blockedQq;

    /** 图片根目录（selfie 子目录存放自拍 jpg/png） */
    private String imageDir = "./data/images/memes";

    /** 语音缓存目录 */
    private String audioDir = "./data/audio";

    /** /api/alert 鉴权 token；留空表示不校验 */
    private String alertToken = "";

    /** 后台管理鉴权密钥（/api/admin/**、/api/wechat/**）；留空表示不校验（仅限本机调试用，公网部署必须设置） */
    private String adminKey = "";

    /** 群聊功能总开关 */
    private boolean groupChatEnabled = true;

    /** 群聊唤醒词:消息包含任一关键词才回应(被 @ 的消息无条件回应) */
    private List<String> groupTriggerKeywords = List.of("幽幽", "小幽");

    // ===== 主动消息闸门（P0 基础设施 / P3 接入，PLAN §3.5）=====
    /** 免打扰开始时刻（24h 制，含），默认 23 点 */
    private int quietStart = 23;

    /** 免打扰结束时刻（24h 制，不含），默认次日 8 点 */
    private int quietEnd = 8;

    /** 单用户每日主动消息上限 */
    private int proactiveDailyLimit = 6;

    /** 用户发言后的活跃锁时长（秒），锁内不发主动消息 */
    private int activeChatTtlSeconds = 300;

    /** 主动消息随机延迟上限（分钟），0 表示立即发送 */
    private int randomDelayMaxMinutes = 20;

    // ===== 万级好感度状态机（P1，PLAN §1.8，三条限制独立结算）=====
    /** 初始好感度：主人 */
    private int initialAffectionMaster = 2000;

    /** 初始好感度：其他所有人（好友/群友） */
    private int initialAffectionOther = 1000;

    /** R1 单次日常幅度上限 */
    private int affectionStepLimit = 5;

    /** R2 日常每日死锁（当天日常净累计上限） */
    private int affectionDailyNormalLimit = 100;

    /** R3 正向暴击区间下/上限 */
    private int affectionExtremeBonusMin = 300;
    private int affectionExtremeBonusMax = 500;

    /** R3 负向暴击绝对值（不限次数，靠 R4 兜底） */
    private int affectionExtremePenalty = 300;

    /** R3 正向防刷次数（bonus_date 单日期标记，>1 需计数器，定稿按 1 实现） */
    private int affectionExtremeBonusDailyMax = 1;

    /** R4 每日越级锁（等级线数） */
    private int affectionLevelJumpLimit = 1;

    /** 疲劳度开关 */
    private boolean fatigueEnabled = true;

    /** 心情值跨天衰减 */
    private int moodDecayPerDay = 5;

    // ===== 桌宠联动（PLAN §11）=====
    /** 桌宠 WebSocket 推送总开关；关闭时 /ws/pet 拒绝新连接且不再广播 */
    private boolean petEnabled = true;

    /** 桌宠自动偷看屏幕（默认关：截图要上云视觉模型，隐私与 token 由主人自己开） */
    private boolean petScreenWatchEnabled = false;

    /** 自动偷看间隔（分钟） */
    private int petScreenWatchIntervalMinutes = 10;

    /** 两次屏幕吐槽最小间隔（秒）；手动触发可越过，自动不可 */
    private int petScreenMinIntervalSeconds = 120;

    /** 屏幕吐槽每日上限 */
    private int petScreenDailyLimit = 30;

    /** 桌宠触摸连击结束判定（毫秒）：连击期间每次点击重置计时，到点无新点击才回复 */
    private long petTouchComboEndMs = 2000;

    // ===== QQ空间说说 / 朋友圈（PLAN §12）=====
    /** 说说/朋友圈功能总开关；关闭时定时任务、[zone] 自决、主人指令全部短路 */
    private boolean qzoneEnabled = true;

    /** 自决发表日上限（定时任务 + [zone] 标签共用；主人指令不过闸不受限） */
    private int qzoneDailyLimit = 1;

    // ===== 微信接入（WeChatPadPro，PLAN §13；Gewechat 因框架方设备库失效已弃用）=====
    /** 微信通道总开关；关闭时轮询/发送/朋友圈全部短路 */
    private boolean wechatEnabled = false;

    /** WeChatPadPro 服务地址（外部地址可配，铁律④；默认简化版 Docker 映射端口） */
    private String wechatApiUrl = "http://127.0.0.1:38849";

    /** 管理密钥（setting.json 的 adminKey），用于生成设备 token */
    private String wechatAdminKey = "";

    /** 设备授权 token（GenAuthKey1 生成，一台设备一个）；留空时自动生成并回填 */
    private String wechatToken = "";

    /** bot 微信自身 wxid（扫码登录后回填；用于过滤自己发的消息） */
    private String wechatSelfWxid = "";

    /** 主人微信 wxid（微信侧指令「发朋友圈」只认这个） */
    private String wechatMasterWxid = "";

    // ===== 实时生图（幽幽自拍/表情包，PLAN §14）=====
    /** 生图功能总开关；关闭时 [img:selfie] 走静态库存图、[meme] 标签解析为纯文本 */
    private boolean imageGenEnabled = false;

    /** ComfyUI API 地址（铁律④ 外部地址可配；启动需 --lowvram，6G 显存与 TTS 共卡） */
    private String comfyuiUrl = "http://127.0.0.1:8188";

    /** 工作流模板目录（selfie.json / meme.json，含 {{POS}}/{{NEG}}/{{SEED}} 占位符） */
    private String imageWorkflowDir = "./data/workflows";

    /** 生图超时（毫秒）。PLAN §0.2 超时特例：SD 生成+排队实测约 60s，低显存档放宽到 150s */
    private int imageGenTimeoutMs = 150000;

    /**
     * ComfyUI 崩溃自愈开关（2026-11-06）：生图连接失败时自动拉起 ComfyUI 进程
     * （带 2 分钟冷却防风暴）；关=维持旧行为只降级不拉起。默认关，本机开。
     */
    private boolean comfyuiAutostart = false;

    /** ComfyUI 工作目录（main.py 所在目录，自愈拉起用）；空=不启用自愈 */
    private String comfyuiDir = "";

    /**
     * 3D 自拍开关（2026-11-05 youyou_3d LoRA 接入）：开启后自拍走 selfie_3d.json +
     * composeSelfie3D 配方（youyou_3d LoRA @0.7、无 chibi、结构化头饰词、压精灵耳负面词）。
     * 默认关闭：线上默认仍是 youyou_v3 2D（用户验收基准）；表情包场景恒为 2D
     * （3D 大脸特写 512px 必崩，2026-11-05 用户判定）。
     */
    private boolean imageSelfie3dEnabled = false;

    // ===== 媒体接入（media-agent，抖音/B站"眼睛和手"；P0 观看摘要起步）=====
    /** 媒体通道总开关；关闭时 /ws/media 拒绝新连接、摘要转述整体短路 */
    private boolean mediaEnabled = false;

    /** media-agent 握手鉴权 token（URL 参数 ?token=...）；留空表示不校验（同机调试） */
    private String mediaAgentToken = "";

    /** 主人抖音号 id（sec_uid）：主动分享/@ 的目标；留空=不主动发 */
    private String mediaMasterDouyinId = "";

    /** 抖音私信回复白名单（逗号分隔 sec_uid，含主人号）；留空=只回 mediaMasterDouyinId；两者都空=只记日志不回复 */
    private String mediaDmWhitelist = "";

    // ===== 媒体额度体系（P2）：时段/配额全部可配，热更后经 WS limits 事件推给 agent =====
    /** 允许刷视频的起始时刻（24h 制，含）；agent 侧闸门用 */
    private int mediaFeedStartHour = 10;

    /** 允许刷视频的结束时刻（24h 制，不含）；起>止视为跨零点时段 */
    private int mediaFeedEndHour = 23;

    /** 每日观看分钟配额（当日实际观看秒数累计，agent 落盘防重启洗额度）；0=今日不看 */
    private int mediaWatchDailyMinutes = 60;

    /** 每日观看条数配额（三把闸之三：时段+时长+条数，2026-11-05 主人要求）；0=今日不看 */
    private int mediaWatchDailyCount = 30;

    /** 每日主动分享次数配额（bot 侧闸门）；0=禁用分享 */
    private int mediaShareDailyLimit = 5;

    /** 每日评论次数配额（P3 评论功能预留，bot 侧闸门）；0=禁用评论 */
    private int mediaCommentDailyLimit = 0;

    /** 两次主动分享的最小间隔（分钟）；原 30 分钟硬编码配置化 */
    private int mediaShareIntervalMinutes = 30;

    /** 已读拟人化：检测到新私信后、打开会话前的最小随机延迟（秒） */
    private int mediaReadDelayMinSec = 4;

    /** 已读拟人化：检测到新私信后、打开会话前的最大随机延迟（秒） */
    private int mediaReadDelayMaxSec = 12;

    /** 内容闸：标题/文案命中任一关键词（逗号分隔）即快滑不看不记；留空=只按时长筛 */
    private String mediaSkipKeywords = "";

    /** 内容闸：时长短于该值（秒）视为垃圾快滑；0=不按时长筛 */
    private int mediaWatchMinDurationSec = 8;

    // ===== 树状长期记忆：用进废退（P2，PLAN §2.5）=====
    /** 新记忆初始权重 */
    private int memoryWeightInit = 50;

    /** 关键词召回一次强化的步长 */
    private int memoryBoost = 10;

    /** 权重上限（强化封顶） */
    private int memoryWeightMax = 100;

    /** 每日衰减步长 */
    private int memoryDecay = 5;

    /** 衰减触发阈值：N 天未访问才衰减 */
    private int memoryDecayDays = 7;

    // ===== 日程提醒（主人说"明早八点叫我起床"→ 到点主动消息）=====
    /** 提醒总开关；关闭时指令不识别、扫描不发送 */
    private boolean reminderEnabled = true;

    /** 单用户同时挂起的提醒上限（防刷） */
    private int reminderMaxPerUser = 10;

    // ===== 游戏化：成就 + 每日任务 =====
    /** 总开关；关闭时聊天后不再评估成就/任务 */
    private boolean gamificationEnabled = true;

    // ===== 搜图 / 自拍（铁律④：外部 API 地址一律可配，2026-11-05 自 MessageHandler 硬编码迁入）=====
    /** 360 图片搜索 JSON 接口地址 */
    private String imageSearchApiUrl = "https://image.so.com/j";

    /** 搜图请求 User-Agent（部分图站校验浏览器 UA） */
    private String imageSearchUserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36";

    /** 搜图请求 Referer */
    private String imageSearchReferer = "https://image.so.com/";

    /** 主人请求自拍的关键词（逗号分隔，命中即触发自拍链路） */
    private String selfieRequestKeywords = "自拍,照片,看看你,你的样子,发张图,发个图,长什么样,美照";

    /** 群聊随机接茬概率（百分比 0-100，未命中 @/唤醒词时仍有此概率开口） */
    private int groupProactiveChance = 20;

    // ===== 大内存优化（2026-11-05）：base64 → file:// =====
    /**
     * NapCat 与本程序共享文件系统时置 true：发图/发语音直接给 NapCat file:// 路径，
     * 免掉 byte[]→base64→JSON 的 3~4 倍瞬时内存拷贝（5MB 图约省 30MB+ 堆峰值，
     * 2026-11-05 曾两次 native OOM）。本机开发默认开；服务器若 bot 与 NapCat 不在同一
     * 文件系统（异容器且未挂同一 volume）必须关，否则 NapCat 读不到文件。
     */
    private boolean napcatFileProtocol = false;

    // ===== 趣味小指令（§15）：今日运势 / 今天吃什么 =====
    /** 今日运势指令开关；关闭时消息不消费、自然走 AI 聊天回复（降级死命令） */
    private boolean fortuneEnabled = false;

    /** 「今天吃什么」候选名单（配置里逗号/顿号分隔）；空名单 = 指令不触发，回落 AI */
    private List<String> foodList = new java.util.ArrayList<>();

    // ===== 回忆杀（§16 时光回忆）：从历史聊天挖旧消息 =====
    /** 回忆杀指令开关；关闭时消息不消费、自然走 AI 聊天回复（降级死命令） */
    private boolean flashbackEnabled = false;

    /** 回看「N 天前」的天数列表（逗号分隔，clamp 1~3650）；空列表 = 指令不触发，回落 AI */
    private List<Integer> flashbackDays = new java.util.ArrayList<>();

    /** 回忆消息最短长度（clamp 1~500） */
    private Integer flashbackMinLength;

    /** 回忆消息最长长度（clamp 1~500，且 ≥ 最短） */
    private Integer flashbackMaxLength;

    /** 每次最多挑几条回忆（clamp 1~10） */
    private Integer flashbackMaxPick;

    // ===== 博客情报指令（B3 博客联动）：「博客/最新文章」→ 拉博客公开 API =====
    /** 博客情报指令开关；关闭或博客不可达时消息不消费、自然走 AI 聊天回复（降级死命令） */
    private boolean blogInfoEnabled = false;

    /** 博客公开 API 地址（bot 自身 serve /api/blog；铁律④可配，博客拆分后改指向独立服务） */
    private String blogApiUrl = "http://127.0.0.1:8080/api/blog";

    /** 博客前台站点地址（拼文章链接用，末尾斜杠内部归一；空落 https://example.com） */
    private String blogSiteUrl = "https://example.com";

    /** 「博客」指令返回最新文章条数（clamp 1~10） */
    private int blogInfoCount = 5;

    // ===== 博客新文章 QQ 播报（B1 博客联动）：定时轮询博客 API，新文章推送到指定群/好友 =====
    /** 博客播报开关；关闭或未配推送目标时不轮询不推送（降级死命令） */
    private boolean blogFeedEnabled = false;

    /** 推送目标，逗号分隔，格式 group:群号 / friend:QQ号；空 = 功能不生效（死命令降级） */
    private String blogFeedTargets = "";

    /** 轮询间隔分钟（clamp 15~1440，15 起步防打爆博客接口） */
    private int blogFeedIntervalMinutes = 15;

    // ===== QQ 许愿直达（B2 博客联动）：「许愿 xxx」→ 博客许愿墙 API =====
    /** 许愿直达开关；关闭或许愿墙接口不可用时不消费、自然走 AI 聊天回复（降级死命令） */
    private boolean blogWishEnabled = false;

    /** 许愿墙 API 地址（与 blogApiUrl 分开可配；T3 上线后指向许愿接口所在 base，铁律④） */
    private String blogWishApiUrl = "http://127.0.0.1:8080/api/blog";

    /** 同一用户每日许愿上限（clamp 1~10，防刷） */
    private int blogWishDailyLimit = 3;

    // ===== 许愿墙新愿望播报（B7 博客联动）：轮询 /api/blog/wishes 推新愿望 =====
    /** 新愿望播报开关；关闭或接口不可用时不推送（降级死命令，铁律①） */
    private boolean blogWishFeedEnabled = false;

    /** 新愿望推送目标（"group:群号,friend:QQ号"，空 = 死命令永不推送） */
    private String blogWishFeedTargets = "";

    /** 轮询间隔分钟数（clamp 15~1440，改配置热生效不用重启） */
    private int blogWishFeedIntervalMinutes = 30;

    // ===== 定时晨昏问候（B6）：每天固定时刻推一句问候（默认关防打扰） =====
    /** 晨昏问候开关；关闭/未配目标/未配时刻时永不推送（降级死命令，铁律①） */
    private boolean greetingEnabled = false;

    /** 问候推送目标（"group:群号,friend:QQ号"，空 = 死命令永不推送） */
    private String greetingTargets = "";

    /** 时刻+文案配置："HH:mm=文案[|HH:mm=文案]" 多档任意（空 = 死命令永不推送；改配置热生效） */
    private String greetingSchedule = "";

    // ===== 幽幽周报（B9 博客联动）：每周日推上周博客小结（默认关） =====
    /** 周报开关；关闭/未配目标/未配时刻时永不推送（降级死命令，铁律①） */
    private boolean blogWeeklyEnabled = false;

    /** 周报推送目标（"group:群号,friend:QQ号"，空 = 死命令永不推送） */
    private String blogWeeklyTargets = "";

    /** 周报触发时刻 "HH:mm"（固定每周日该时刻；空 = 死命令永不推送；改配置热生效） */
    private String blogWeeklyCron = "";
}
