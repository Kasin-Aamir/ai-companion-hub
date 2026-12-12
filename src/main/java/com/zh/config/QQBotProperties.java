package com.zh.config;

import java.util.List;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 机器人主配置。
 *
 * <p>字段与 bot 前缀绑定，覆盖协议端地址、账号与各类功能开关，
 * 是目前运行时行为的唯一配置入口。
 */
@Data
@Component
@ConfigurationProperties(prefix = "bot")
public class QQBotProperties {

    private String napcatUrl = "ws://127.0.0.1:4100";

    // 主人账号：私聊判定、主动消息、成就归属都按它比对。
    private long masterQq;

    // 机器人自己的账号：用来过滤回环消息，避免自问自答。
    private long selfQq;

    // 要屏蔽的 QQ：该账号的消息整条丢弃，0 表示不屏蔽。
    private long blockedQq;

    private String imageDir = "./data/images/memes";

    private String audioDir = "./data/audio";

    // 外部事件回调的 X-Alert-Token 校验值；留空则不校验，只适合内网部署。
    private String alertToken = "";

    private String adminKey = "";

    private boolean groupChatEnabled = true;

    // 群聊唤醒词：消息里出现任一个才接话，配合 @ 使用。
    private List<String> groupTriggerKeywords = List.of("幽幽", "小幽");

    // 免打扰区间，跨零点用 start > end 表示（默认 23 点到次日 8 点）。
    private int quietStart = 23;

    private int quietEnd = 8;

    // 主动消息（随机事件、冷落查岗、问候）每日总条数上限。
    private int proactiveDailyLimit = 6;

    // 用户发言后多久算「还在聊」，这个窗口内不发主动消息。
    private int activeChatTtlSeconds = 300;

    // 主动消息的随机延迟上限：准点发送太像定时任务。
    private int randomDelayMaxMinutes = 20;

    // 首次建档的初始好感度：主人和陌生人分开给，避免陌生人一上来就亲密。
    private int initialAffectionMaster = 2000;

    private int initialAffectionOther = 1000;

    // 单条消息最多改变多少好感度，防止一句话定关系。
    private int affectionStepLimit = 5;

    // 普通增减的当日额度（按净变化计），超额后当天不再涨。
    private int affectionDailyNormalLimit = 100;

    // 正向暴击的随机取值区间与每日可触发次数。
    private int affectionExtremeBonusMin = 300;
    private int affectionExtremeBonusMax = 500;

    // 负向暴击的固定扣分：不跟模型给的增量走。
    private int affectionExtremePenalty = 300;

    private int affectionExtremeBonusDailyMax = 1;

    // 单日最多跳几级（每级 1000 点），防止一次暴击直接拉满。
    private int affectionLevelJumpLimit = 1;

    private boolean fatigueEnabled = true;

    // 心情值每天自然回落的点数。
    private int moodDecayPerDay = 5;

    private boolean petEnabled = true;

    private boolean petScreenWatchEnabled = false;

    // 桌宠看屏幕的采样间隔与两次截图的最小间隔：太勤会被当成录屏工具。
    private int petScreenWatchIntervalMinutes = 10;

    private int petScreenMinIntervalSeconds = 120;

    // 每日截图上限，超出后当天不再看屏幕。
    private int petScreenDailyLimit = 30;

    // 连续触摸间隔小于这个值算一次连击，用于触发不同反应。
    private long petTouchComboEndMs = 2000;

    private boolean qzoneEnabled = true;

    // 说说每日条数，0 表示不主动发。
    private int qzoneDailyLimit = 1;

    private boolean wechatEnabled = false;

    private String wechatApiUrl = "http://127.0.0.1:38849";

    private String wechatAdminKey = "";

    private String wechatToken = "";

    private String wechatSelfWxid = "";

    private String wechatMasterWxid = "";

    private boolean imageGenEnabled = false;

    private String comfyuiUrl = "http://127.0.0.1:8188";

    private String imageWorkflowDir = "./data/workflows";

    // 单张图的生成超时（含排队），默认 150 秒：ComfyUI 冷启动就要几十秒。
    private int imageGenTimeoutMs = 150000;

    private boolean comfyuiAutostart = false;

    // ComfyUI 安装目录，autostart 打开时由本进程拉起。
    private String comfyuiDir = "";

    // 3D 自拍通道：走桌宠渲染而不是出图模型。
    private boolean imageSelfie3dEnabled = false;

    private boolean mediaEnabled = false;

    // 抖音监听 agent 上报事件时的口令。
    private String mediaAgentToken = "";

    // 主人的抖音号：评论与私信只对这个人。
    private String mediaMasterDouyinId = "";

    // 私信白名单，逗号分隔；不在名单里的私信不自动回复。
    private String mediaDmWhitelist = "";

    // 允许刷视频的时段，超出时段不看。
    private int mediaFeedStartHour = 10;

    private int mediaFeedEndHour = 23;

    // 每日观看总时长（分钟）与条数双预算，谁先耗尽就先停。
    private int mediaWatchDailyMinutes = 60;

    private int mediaWatchDailyCount = 30;

    private int mediaShareDailyLimit = 5;

    // 每日评论上限，0 表示不自动评论。
    private int mediaCommentDailyLimit = 0;

    // 两次转发之间的最小间隔，避免刷屏式搬运。
    private int mediaShareIntervalMinutes = 30;

    // 模拟阅读的随机延迟区间（秒）。
    private int mediaReadDelayMinSec = 4;

    private int mediaReadDelayMaxSec = 12;

    // 命中这些关键词的视频直接跳过，不做观看与转述。
    private String mediaSkipKeywords = "";

    // 短于这个时长的视频不计入观看，过滤掉划过去的片段。
    private int mediaWatchMinDurationSec = 8;

    // 记忆权重：新建初始值、被召回一次的加分、封顶值。
    private int memoryWeightInit = 50;

    private int memoryBoost = 10;

    private int memoryWeightMax = 100;

    // 每 memoryDecayDays 天未召回扣 memoryDecay 分，归零后归档。
    private int memoryDecay = 5;

    private int memoryDecayDays = 7;

    private boolean reminderEnabled = true;

    // 每人最多几条未完成提醒，防止被当成待办清单刷爆。
    private int reminderMaxPerUser = 10;

    private boolean gamificationEnabled = true;

    // 搜图接口与伪装用的 UA/Referer：图库会校验来源，缺了直接 403。
    private String imageSearchApiUrl = "https://image.so.com/j";

    private String imageSearchUserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36";

    private String imageSearchReferer = "https://image.so.com/";

    // 触发「发张自拍」的关键词，逗号分隔。
    private String selfieRequestKeywords = "自拍,照片,看看你,你的样子,发张图,发个图,长什么样,美照";

    // true 用 file:// 直接读本地文件发给协议端（同机部署）；
    // false 转 base64 走消息体，跨机部署时用这种。
    private boolean napcatFileProtocol = false;

    private boolean fortuneEnabled = false;

    // 「吃什么」的候选列表，为空时该功能不可用。
    private List<String> foodList = new java.util.ArrayList<>();

    private boolean flashbackEnabled = false;

    // 回忆杀的候选范围：几天前的聊天，按天数列表取样。
    private List<Integer> flashbackDays = new java.util.ArrayList<>();

    // 可回味的消息长度区间与最多挑几条；留空用内置默认值。
    private Integer flashbackMinLength;

    private Integer flashbackMaxLength;

    private Integer flashbackMaxPick;

    private String blogSiteUrl = "https://example.com";

    private boolean blogWishEnabled = false;

    private String blogWishApiUrl = "http://127.0.0.1:8080/api/blog";

    // 许愿每日条数，超过后只回执不投递。
    private int blogWishDailyLimit = 3;

    private boolean greetingEnabled = false;

    // 定时问候的对象（逗号分隔的 QQ）与时间点，格式形如 "09:00|21:30"。
    private String greetingTargets = "";

    private String greetingSchedule = "";

    // 反馈功能代发 Issue 的仓库与令牌，令牌留空则反馈通道关闭。
    private String githubRepo = "Kasin-Aamir/ai-companion-hub";

    private String githubToken = "";

    // 直连 GitHub 不通时先走中继，fallback 为第二备用。
    private String ghRelayUrl = "";

    private String ghRelayKey = "";

    private String ghRelayFallbackUrl = "";

    private String ghRelayFallbackKey = "";
}
