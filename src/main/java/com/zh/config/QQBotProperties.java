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

    private long masterQq;

    private long selfQq;

    private long blockedQq;

    private String imageDir = "./data/images/memes";

    private String audioDir = "./data/audio";

    private String alertToken = "";

    private String adminKey = "";

    private boolean groupChatEnabled = true;

    private List<String> groupTriggerKeywords = List.of("幽幽", "小幽");

    private int quietStart = 23;

    private int quietEnd = 8;

    private int proactiveDailyLimit = 6;

    private int activeChatTtlSeconds = 300;

    private int randomDelayMaxMinutes = 20;

    private int initialAffectionMaster = 2000;

    private int initialAffectionOther = 1000;

    private int affectionStepLimit = 5;

    private int affectionDailyNormalLimit = 100;

    private int affectionExtremeBonusMin = 300;
    private int affectionExtremeBonusMax = 500;

    private int affectionExtremePenalty = 300;

    private int affectionExtremeBonusDailyMax = 1;

    private int affectionLevelJumpLimit = 1;

    private boolean fatigueEnabled = true;

    private int moodDecayPerDay = 5;

    private boolean petEnabled = true;

    private boolean petScreenWatchEnabled = false;

    private int petScreenWatchIntervalMinutes = 10;

    private int petScreenMinIntervalSeconds = 120;

    private int petScreenDailyLimit = 30;

    private long petTouchComboEndMs = 2000;

    private boolean qzoneEnabled = true;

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

    private int imageGenTimeoutMs = 150000;

    private boolean comfyuiAutostart = false;

    private String comfyuiDir = "";

    private boolean imageSelfie3dEnabled = false;

    private boolean mediaEnabled = false;

    private String mediaAgentToken = "";

    private String mediaMasterDouyinId = "";

    private String mediaDmWhitelist = "";

    private int mediaFeedStartHour = 10;

    private int mediaFeedEndHour = 23;

    private int mediaWatchDailyMinutes = 60;

    private int mediaWatchDailyCount = 30;

    private int mediaShareDailyLimit = 5;

    private int mediaCommentDailyLimit = 0;

    private int mediaShareIntervalMinutes = 30;

    private int mediaReadDelayMinSec = 4;

    private int mediaReadDelayMaxSec = 12;

    private String mediaSkipKeywords = "";

    private int mediaWatchMinDurationSec = 8;

    private int memoryWeightInit = 50;

    private int memoryBoost = 10;

    private int memoryWeightMax = 100;

    private int memoryDecay = 5;

    private int memoryDecayDays = 7;

    private boolean reminderEnabled = true;

    private int reminderMaxPerUser = 10;

    private boolean gamificationEnabled = true;

    private String imageSearchApiUrl = "https://image.so.com/j";

    private String imageSearchUserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36";

    private String imageSearchReferer = "https://image.so.com/";

    private String selfieRequestKeywords = "自拍,照片,看看你,你的样子,发张图,发个图,长什么样,美照";

    private int groupProactiveChance = 20;

    private boolean napcatFileProtocol = false;

    private boolean fortuneEnabled = false;

    private List<String> foodList = new java.util.ArrayList<>();

    private boolean flashbackEnabled = false;

    private List<Integer> flashbackDays = new java.util.ArrayList<>();

    private Integer flashbackMinLength;

    private Integer flashbackMaxLength;

    private Integer flashbackMaxPick;

    private boolean blogInfoEnabled = false;

    private String blogApiUrl = "http://127.0.0.1:8080/api/blog";

    private String blogSiteUrl = "https://example.com";

    private int blogInfoCount = 5;

    private boolean blogFeedEnabled = false;

    private String blogFeedTargets = "";

    private int blogFeedIntervalMinutes = 15;

    private boolean blogWishEnabled = false;

    private String blogWishApiUrl = "http://127.0.0.1:8080/api/blog";

    private int blogWishDailyLimit = 3;

    private boolean blogWishFeedEnabled = false;

    private String blogWishFeedTargets = "";

    private int blogWishFeedIntervalMinutes = 30;

    private boolean greetingEnabled = false;

    private String greetingTargets = "";

    private String greetingSchedule = "";

    private boolean blogWeeklyEnabled = false;

    private String blogWeeklyTargets = "";

    private String blogWeeklyCron = "";
}
