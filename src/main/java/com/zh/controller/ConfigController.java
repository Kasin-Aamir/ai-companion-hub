package com.zh.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zh.config.QQBotProperties;
import com.zh.config.TtsProperties;
import com.zh.config.LlmProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class ConfigController {

    // 注入所有需要的配置类
    private final LlmProperties llmProperties;
    private final QQBotProperties botProperties;
    private final TtsProperties ttsProperties;
    private final com.zh.media.MediaPushService mediaPushService;

    private static final String CONFIG_FILE = "bot-config.json";
    private final ObjectMapper mapper = new ObjectMapper();

    @GetMapping("/load")
    public Map<String, Object> loadConfig() {
        Map<String, Object> result = new HashMap<>();
        try {
            File file = new File(CONFIG_FILE);
            if (file.exists()) {
                result = mapper.readValue(file, Map.class);
            }
        } catch (Exception e) {
            log.error("读取配置失败", e);
        }
        return result;
    }

    @PostMapping("/save")
    public Map<String, Object> saveConfig(@RequestBody Map<String, String> newConfig) {
        Map<String, Object> result = new HashMap<>();
        try {
            // 2026-11-16 修复：页面只提交它认识的字段，直接整文件覆盖会把 greeting/blogFeed/qzone
            // 等未暴露在 UI 的配置抹掉。先读旧文件再合并，UI 提交的键覆盖，其余原样保留。
            File file = new File(CONFIG_FILE);
            Map<String, Object> merged = new HashMap<>();
            if (file.exists()) {
                try {
                    merged.putAll(mapper.readValue(file, Map.class));
                } catch (Exception e) {
                    log.warn("读取旧配置失败，按本次提交写入: {}", e.getMessage());
                }
            }
            merged.putAll(newConfig);
            // 新键统一为 apiKey；旧文件里的 zhipuKey 在保存时清掉，避免两份值并存
            if (merged.containsKey("apiKey")) {
                merged.remove("zhipuKey");
            }
            writeConfigAtomically(file, merged);

            // applyConfig 仍按字符串键值处理（与原行为一致），null 值跳过避免 NPE
            Map<String, String> effective = new HashMap<>();
            for (Map.Entry<String, Object> e : merged.entrySet()) {
                if (e.getValue() != null) {
                    effective.put(e.getKey(), String.valueOf(e.getValue()));
                }
            }
            applyConfig(effective);

            result.put("success", true);
            result.put("msg", "配置保存成功！且已即时生效。");
            // 只记字段名不记值：bot-config.json 里有各类密钥，打全量值会泄漏进日志（2026-11-04 加固）
            log.info("✅ 后台配置已更新并应用: submitted={} merged={}", newConfig.size(), merged.size());
        } catch (Exception e) {
            result.put("success", false);
            result.put("msg", "保存失败：" + e.getMessage());
        }
        return result;
    }

    /**
     * 原子写配置（2026-12-02 修复）。
     * <p>
     * 原实现 {@code mapper.writeValue(file, merged)} 直接覆盖 bot-config.json：
     * 写到一半进程崩溃/断电 → 文件是半截 JSON，下次启动 initConfig 解析失败，
     * <b>整份配置（含密钥、QQ 号、TTS 地址）静默回落默认值</b>，机器人直接失联。
     * <p>
     * 现在写同目录 .tmp，再 ATOMIC_MOVE 覆盖。失败时清理临时文件，原文件保持不变。
     */
    private void writeConfigAtomically(File target, Object content) throws java.io.IOException {
        java.nio.file.Path targetPath = target.toPath().toAbsolutePath();
        java.nio.file.Path tmp = targetPath.resolveSibling(targetPath.getFileName() + ".tmp");
        try {
            mapper.writeValue(tmp.toFile(), content);
            try {
                java.nio.file.Files.move(tmp, targetPath,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                // 极少数文件系统不支持原子移动（如部分网络盘）：退化为普通替换
                java.nio.file.Files.move(tmp, targetPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (java.io.IOException e) {
            java.nio.file.Files.deleteIfExists(tmp);
            throw e;
        }
    }

    @jakarta.annotation.PostConstruct
    public void initConfig() {
        try {
            File file = new File(CONFIG_FILE);
            if (file.exists()) {
                Map<String, String> config = mapper.readValue(file, Map.class);
                applyConfig(config);
                log.info("✅ 启动时成功从后台加载了配置文件");
            }
        } catch (Exception e) {
            log.error("❌ 启动时加载后台配置失败", e);
        }
    }

    // 🚨 抽离出来的应用配置逻辑，启动和保存共用！
    private void applyConfig(Map<String, String> config) {
        // 如果前端传来的 model 不是空的，才覆盖
        if (config.containsKey("model") && !config.get("model").isBlank()) {
            llmProperties.setModel(config.get("model"));
        }
        // 新键 apiKey；旧配置里的 zhipuKey 继续兼容读取
        String llmKey = config.get("apiKey");
        if (llmKey == null || llmKey.isBlank()) {
            llmKey = config.get("zhipuKey");
        }
        if (llmKey != null && !llmKey.isBlank()) {
            llmProperties.setApiKey(llmKey);
        }
        if (config.containsKey("apiUrl") && !config.get("apiUrl").isBlank()) {
            llmProperties.setApiUrl(config.get("apiUrl"));
        }
        if (config.containsKey("model") && !config.get("model").isBlank()) {
            llmProperties.setModel(config.get("model"));
        }

        // 🚨 核心修复：TTS 语音配置的注入！！！
        if (config.containsKey("ttsKey") && !config.get("ttsKey").isBlank()) {
            ttsProperties.setApiKey(config.get("ttsKey"));
        }
        // TTS 三引擎（P5，PLAN §5.7）：ttsMode 热切换 + 各引擎地址/音色，全部可配、非法值静默忽略
        if (config.containsKey("ttsMode") && !config.get("ttsMode").isBlank()) {
            String mode = config.get("ttsMode").trim().toLowerCase();
            if ("cloud".equals(mode) || "local".equals(mode) || "preset".equals(mode)) {
                ttsProperties.setMode(mode);
            }
        }
        // 🚨 P5 恢复：原被注释掉的 ttsUrl 注入（PLAN §5.4 明确要求恢复）
        if (config.containsKey("ttsUrl") && !config.get("ttsUrl").isBlank()) {
            ttsProperties.setApiUrl(config.get("ttsUrl").trim());
        }
        if (config.containsKey("ttsVoice") && !config.get("ttsVoice").isBlank()) {
            ttsProperties.setVoice(config.get("ttsVoice").trim());
        }
        if (config.containsKey("ttsModel") && !config.get("ttsModel").isBlank()) {
            ttsProperties.setModel(config.get("ttsModel").trim());
        }
        if (config.containsKey("ttsLocalUrl") && !config.get("ttsLocalUrl").isBlank()) {
            ttsProperties.setLocalUrl(config.get("ttsLocalUrl").trim());
        }
        if (config.containsKey("ttsLocalVoice") && !config.get("ttsLocalVoice").isBlank()) {
            ttsProperties.setLocalVoice(config.get("ttsLocalVoice").trim());
        }
        // 本地参考文本（GPT-SoVITS prompt_text）：换参考音频后可直接在后台改，无需改代码
        // 2026-12-02 修复：只判 containsKey 不判 null，配置里写成 "ttsLocalPrompt": null 时
        // .trim() 直接 NPE（启动期 initConfig 会整段失败）
        if (config.containsKey("ttsLocalPrompt") && config.get("ttsLocalPrompt") != null) {
            ttsProperties.setLocalPromptText(config.get("ttsLocalPrompt").trim());
        }
        // 参考音频预设池（2026-11-06）：字符串原样透传，解析在 LocalHttpTtsEngine/TtsLocalPresets 里做
        if (config.containsKey("ttsLocalPresets")) {
            String presets = config.get("ttsLocalPresets");
            ttsProperties.setLocalPresets(presets == null ? "" : presets.trim());
        }
        if (config.containsKey("ttsPresetDelegate") && !config.get("ttsPresetDelegate").isBlank()) {
            String delegate = config.get("ttsPresetDelegate").trim().toLowerCase();
            if ("cloud".equals(delegate) || "local".equals(delegate)) {
                ttsProperties.setPresetDelegate(delegate);
            }
        }
        applyInt(config, "ttsTimeoutMs", ttsProperties::setTimeoutMs);

        // NapCat WS 地址（铁律④ 外部地址可配；2026-11-03 3001 落入系统保留端口区间后改 4100）
        if (config.containsKey("napcatUrl") && !config.get("napcatUrl").isBlank()) {
            botProperties.setNapcatUrl(config.get("napcatUrl").trim());
        }

        // 后台管理鉴权密钥（AdminAuthInterceptor 热生效；公网部署必须设置）
        if (config.containsKey("adminKey")) {
            botProperties.setAdminKey(config.get("adminKey").trim());
        }

        // 处理 QQ 号的数字转换
        if (config.containsKey("selfQq") && !config.get("selfQq").isBlank()) {
            try {
                botProperties.setSelfQq(Long.parseLong(config.get("selfQq").trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        if (config.containsKey("masterQq") && !config.get("masterQq").isBlank()) {
            try {
                botProperties.setMasterQq(Long.parseLong(config.get("masterQq").trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        // 屏蔽 QQ（小号）：各消息入口实时读取，热更即时生效
        if (config.containsKey("blockedQq") && !config.get("blockedQq").isBlank()) {
            try {
                botProperties.setBlockedQq(Long.parseLong(config.get("blockedQq").trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        // 群聊开关 + 唤醒词（铁律②：开关只走 bot-config.json，2026-11-05 自 application.yml 迁入）
        if (config.containsKey("groupChatEnabled") && !config.get("groupChatEnabled").isBlank()) {
            botProperties.setGroupChatEnabled(Boolean.parseBoolean(config.get("groupChatEnabled").trim()));
        }
        if (config.containsKey("groupTriggerKeywords") && !config.get("groupTriggerKeywords").isBlank()) {
            botProperties.setGroupTriggerKeywords(java.util.Arrays.stream(config.get("groupTriggerKeywords").split("[,，]"))
                    .map(String::trim).filter(s -> !s.isEmpty()).toList());
        }
        // 搜图 API / 自拍关键词 / 群聊随机接茬概率（铁律④：外部地址可配，2026-11-05 迁入）
        if (config.containsKey("imageSearchApiUrl") && !config.get("imageSearchApiUrl").isBlank()) {
            botProperties.setImageSearchApiUrl(config.get("imageSearchApiUrl").trim());
        }
        if (config.containsKey("imageSearchUserAgent") && !config.get("imageSearchUserAgent").isBlank()) {
            botProperties.setImageSearchUserAgent(config.get("imageSearchUserAgent").trim());
        }
        if (config.containsKey("imageSearchReferer") && !config.get("imageSearchReferer").isBlank()) {
            botProperties.setImageSearchReferer(config.get("imageSearchReferer").trim());
        }
        if (config.containsKey("selfieRequestKeywords") && !config.get("selfieRequestKeywords").isBlank()) {
            botProperties.setSelfieRequestKeywords(config.get("selfieRequestKeywords").trim());
        }
        applyInt(config, "groupProactiveChance", botProperties::setGroupProactiveChance);
        // NapCat 共享文件系统（发图/语音走 file://，省 base64 内存拷贝）；异容器部署须关
        if (config.containsKey("napcatFileProtocol") && !config.get("napcatFileProtocol").isBlank()) {
            botProperties.setNapcatFileProtocol(Boolean.parseBoolean(config.get("napcatFileProtocol").trim()));
        }

        // 主动消息闸门配置（P0 基础设施，PLAN §3.5）：非法值静默忽略
        applyInt(config, "quietStart", botProperties::setQuietStart);
        applyInt(config, "quietEnd", botProperties::setQuietEnd);
        applyInt(config, "proactiveDailyLimit", botProperties::setProactiveDailyLimit);
        applyInt(config, "activeChatTtlSeconds", botProperties::setActiveChatTtlSeconds);
        applyInt(config, "randomDelayMaxMinutes", botProperties::setRandomDelayMaxMinutes);

        // 万级好感度状态机配置（P1，PLAN §1.8）：三条限制独立结算，互不混用
        applyInt(config, "initialAffectionMaster", botProperties::setInitialAffectionMaster);
        applyInt(config, "initialAffectionOther", botProperties::setInitialAffectionOther);
        applyInt(config, "affectionStepLimit", botProperties::setAffectionStepLimit);
        applyInt(config, "affectionDailyNormalLimit", botProperties::setAffectionDailyNormalLimit);
        applyInt(config, "affectionExtremeBonusMin", botProperties::setAffectionExtremeBonusMin);
        applyInt(config, "affectionExtremeBonusMax", botProperties::setAffectionExtremeBonusMax);
        applyInt(config, "affectionExtremePenalty", botProperties::setAffectionExtremePenalty);
        applyInt(config, "affectionExtremeBonusDailyMax", botProperties::setAffectionExtremeBonusDailyMax);
        applyInt(config, "affectionLevelJumpLimit", botProperties::setAffectionLevelJumpLimit);
        applyInt(config, "moodDecayPerDay", botProperties::setMoodDecayPerDay);
        if (config.containsKey("fatigueEnabled") && !config.get("fatigueEnabled").isBlank()) {
            botProperties.setFatigueEnabled(Boolean.parseBoolean(config.get("fatigueEnabled").trim()));
        }

        // 桌宠联动开关（PLAN §11）：非法值静默忽略
        if (config.containsKey("petEnabled") && !config.get("petEnabled").isBlank()) {
            botProperties.setPetEnabled(Boolean.parseBoolean(config.get("petEnabled").trim()));
        }
        // 屏幕偷看（PLAN §11.8）：自动开关 + 间隔 + 限流
        if (config.containsKey("petScreenWatchEnabled") && !config.get("petScreenWatchEnabled").isBlank()) {
            botProperties.setPetScreenWatchEnabled(Boolean.parseBoolean(config.get("petScreenWatchEnabled").trim()));
        }
        applyInt(config, "petScreenWatchIntervalMinutes", botProperties::setPetScreenWatchIntervalMinutes);
        applyInt(config, "petScreenMinIntervalSeconds", botProperties::setPetScreenMinIntervalSeconds);
        applyInt(config, "petScreenDailyLimit", botProperties::setPetScreenDailyLimit);
        // 视觉模型（屏幕吐槽/看图表情包都靠它）：空值会让 getVisionReply 直接失败，必须可配
        if (config.containsKey("visionModel") && !config.get("visionModel").isBlank()) {
            llmProperties.setVisionModel(config.get("visionModel").trim());
        }

        // 联网搜索（RAG，新增）：开关 + Tavily key/端点 + 智谱 web_search 回落引擎
        if (config.containsKey("webSearchEnabled") && !config.get("webSearchEnabled").isBlank()) {
            llmProperties.setWebSearchEnabled(Boolean.parseBoolean(config.get("webSearchEnabled").trim()));
        }
        if (config.containsKey("tavilyKey")) {
            llmProperties.setTavilyKey(config.get("tavilyKey").trim());
        }
        if (config.containsKey("tavilyApiUrl") && !config.get("tavilyApiUrl").isBlank()) {
            llmProperties.setTavilyApiUrl(config.get("tavilyApiUrl").trim());
        }
        if (config.containsKey("webSearchEngine") && !config.get("webSearchEngine").isBlank()) {
            llmProperties.setWebSearchEngine(config.get("webSearchEngine").trim());
        }

        // 说说/朋友圈开关（PLAN §12）：非法值静默忽略；自决日上限共用 applyInt
        if (config.containsKey("qzoneEnabled") && !config.get("qzoneEnabled").isBlank()) {
            botProperties.setQzoneEnabled(Boolean.parseBoolean(config.get("qzoneEnabled").trim()));
        }
        applyInt(config, "qzoneDailyLimit", botProperties::setQzoneDailyLimit);

        // 微信接入（WeChatPadPro，PLAN §13）：开关 + 外部地址可配（铁律④）+ adminKey/token 登录流程回填
        if (config.containsKey("wechatEnabled") && !config.get("wechatEnabled").isBlank()) {
            botProperties.setWechatEnabled(Boolean.parseBoolean(config.get("wechatEnabled").trim()));
        }
        if (config.containsKey("wechatApiUrl") && !config.get("wechatApiUrl").isBlank()) {
            botProperties.setWechatApiUrl(config.get("wechatApiUrl").trim());
        }
        if (config.containsKey("wechatAdminKey") && !config.get("wechatAdminKey").isBlank()) {
            botProperties.setWechatAdminKey(config.get("wechatAdminKey").trim());
        }
        if (config.containsKey("wechatToken") && !config.get("wechatToken").isBlank()) {
            botProperties.setWechatToken(config.get("wechatToken").trim());
        }
        if (config.containsKey("wechatSelfWxid")) {
            botProperties.setWechatSelfWxid(config.get("wechatSelfWxid").trim());
        }
        if (config.containsKey("wechatMasterWxid")) {
            botProperties.setWechatMasterWxid(config.get("wechatMasterWxid").trim());
        }

        // 实时生图（PLAN §14）：开关 + ComfyUI 地址（铁律④）+ 模板目录 + 超时特例
        if (config.containsKey("imageGenEnabled") && !config.get("imageGenEnabled").isBlank()) {
            botProperties.setImageGenEnabled(Boolean.parseBoolean(config.get("imageGenEnabled").trim()));
        }
        if (config.containsKey("comfyuiUrl") && !config.get("comfyuiUrl").isBlank()) {
            botProperties.setComfyuiUrl(config.get("comfyuiUrl").trim());
        }
        if (config.containsKey("imageWorkflowDir") && !config.get("imageWorkflowDir").isBlank()) {
            botProperties.setImageWorkflowDir(config.get("imageWorkflowDir").trim());
        }
        applyInt(config, "imageGenTimeoutMs", botProperties::setImageGenTimeoutMs);
        // ComfyUI 崩溃自愈（2026-11-06）：开关 + 工作目录
        if (config.containsKey("comfyuiAutostart") && !config.get("comfyuiAutostart").isBlank()) {
            botProperties.setComfyuiAutostart(Boolean.parseBoolean(config.get("comfyuiAutostart").trim()));
        }
        if (config.containsKey("comfyuiDir")) {
            botProperties.setComfyuiDir(config.get("comfyuiDir").trim());
        }

        // 媒体接入（media-agent，P0）：开关 + 握手鉴权 token
        if (config.containsKey("mediaEnabled") && !config.get("mediaEnabled").isBlank()) {
            botProperties.setMediaEnabled(Boolean.parseBoolean(config.get("mediaEnabled").trim()));
        }
        if (config.containsKey("mediaAgentToken")) {
            botProperties.setMediaAgentToken(config.get("mediaAgentToken").trim());
        }
        if (config.containsKey("mediaMasterDouyinId")) {
            botProperties.setMediaMasterDouyinId(config.get("mediaMasterDouyinId").trim());
        }
        if (config.containsKey("mediaDmWhitelist")) {
            botProperties.setMediaDmWhitelist(config.get("mediaDmWhitelist").trim());
        }
        // 媒体额度体系（P2）：时段/配额/已读延迟，热更后经 WS limits 事件推给 agent
        applyInt(config, "mediaFeedStartHour", botProperties::setMediaFeedStartHour);
        applyInt(config, "mediaFeedEndHour", botProperties::setMediaFeedEndHour);
        applyInt(config, "mediaWatchDailyMinutes", botProperties::setMediaWatchDailyMinutes);
        applyInt(config, "mediaWatchDailyCount", botProperties::setMediaWatchDailyCount);
        applyInt(config, "mediaShareDailyLimit", botProperties::setMediaShareDailyLimit);
        applyInt(config, "mediaCommentDailyLimit", botProperties::setMediaCommentDailyLimit);
        applyInt(config, "mediaShareIntervalMinutes", botProperties::setMediaShareIntervalMinutes);
        applyInt(config, "mediaReadDelayMinSec", botProperties::setMediaReadDelayMinSec);
        applyInt(config, "mediaReadDelayMaxSec", botProperties::setMediaReadDelayMaxSec);
        // 内容闸：跳过关键词 + 最短时长（P2.5 垃圾视频快滑，随 limits 一起推给 agent）
        if (config.containsKey("mediaSkipKeywords")) {
            botProperties.setMediaSkipKeywords(config.get("mediaSkipKeywords").trim());
        }
        applyInt(config, "mediaWatchMinDurationSec", botProperties::setMediaWatchMinDurationSec);
        // 推给在线 agent（启动时无连接则自然空转；agent 接入时也会收到一份）
        try {
            mediaPushService.sendLimits();
        } catch (Exception e) {
            log.warn("📺 limits 推送失败（agent 未连接属正常）: {}", e.getMessage());
        }

        // 树状长期记忆：用进废退（P2，PLAN §2.5）
        applyInt(config, "memoryWeightInit", botProperties::setMemoryWeightInit);
        applyInt(config, "memoryBoost", botProperties::setMemoryBoost);
        applyInt(config, "memoryWeightMax", botProperties::setMemoryWeightMax);
        applyInt(config, "memoryDecay", botProperties::setMemoryDecay);
        applyInt(config, "memoryDecayDays", botProperties::setMemoryDecayDays);

        // 日程提醒（新增）：开关 + 单用户挂起上限
        if (config.containsKey("reminderEnabled") && !config.get("reminderEnabled").isBlank()) {
            botProperties.setReminderEnabled(Boolean.parseBoolean(config.get("reminderEnabled").trim()));
        }
        applyInt(config, "reminderMaxPerUser", botProperties::setReminderMaxPerUser);

        // 游戏化：成就 + 每日任务
        if (config.containsKey("gamificationEnabled") && !config.get("gamificationEnabled").isBlank()) {
            botProperties.setGamificationEnabled(Boolean.parseBoolean(config.get("gamificationEnabled").trim()));
        }

        // 趣味小指令（§15）：今日运势开关 + 吃什么候选名单（逗号/顿号/分号/空白分隔）
        if (config.containsKey("fortuneEnabled") && !config.get("fortuneEnabled").isBlank()) {
            botProperties.setFortuneEnabled(Boolean.parseBoolean(config.get("fortuneEnabled").trim()));
        }
        if (config.containsKey("foodList")) {
            String raw = config.get("foodList");
            if (raw != null && !raw.isBlank()) {
                java.util.List<String> foods = java.util.Arrays.stream(raw.trim().split("[,，、;；\\s]+"))
                        .map(String::trim).filter(s -> !s.isEmpty()).toList();
                botProperties.setFoodList(foods);
            }
        }

        // 回忆杀（§16 时光回忆）：开关 + 回看天数（逗号分隔，非法值忽略）
        if (config.containsKey("flashbackEnabled") && !config.get("flashbackEnabled").isBlank()) {
            botProperties.setFlashbackEnabled(Boolean.parseBoolean(config.get("flashbackEnabled").trim()));
        }
        if (config.containsKey("flashbackDays")) {
            String raw = config.get("flashbackDays");
            if (raw != null && !raw.isBlank()) {
                java.util.List<Integer> days = java.util.Arrays.stream(raw.trim().split("[,，、;；\\s]+"))
                        .map(s -> {
                            try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return null; }
                        })
                        .filter(java.util.Objects::nonNull).toList();
                botProperties.setFlashbackDays(days);
            }
        }
        applyInt(config, "flashbackMinLength", botProperties::setFlashbackMinLength);
        applyInt(config, "flashbackMaxLength", botProperties::setFlashbackMaxLength);
        applyInt(config, "flashbackMaxPick", botProperties::setFlashbackMaxPick);

        // 博客情报指令（B3）：开关 + 博客 API/站点地址 + 返回条数（铁律②④）
        if (config.containsKey("blogInfoEnabled") && !config.get("blogInfoEnabled").isBlank()) {
            botProperties.setBlogInfoEnabled(Boolean.parseBoolean(config.get("blogInfoEnabled").trim()));
        }
        if (config.containsKey("blogApiUrl") && !config.get("blogApiUrl").isBlank()) {
            botProperties.setBlogApiUrl(config.get("blogApiUrl").trim());
        }
        if (config.containsKey("blogSiteUrl") && !config.get("blogSiteUrl").isBlank()) {
            botProperties.setBlogSiteUrl(config.get("blogSiteUrl").trim());
        }
        applyInt(config, "blogInfoCount", botProperties::setBlogInfoCount);

        // 博客新文章播报（B1）：开关 + 推送目标 + 轮询间隔（铁律②④）
        if (config.containsKey("blogFeedEnabled") && !config.get("blogFeedEnabled").isBlank()) {
            botProperties.setBlogFeedEnabled(Boolean.parseBoolean(config.get("blogFeedEnabled").trim()));
        }
        if (config.containsKey("blogFeedTargets")) {
            String raw = config.get("blogFeedTargets");
            botProperties.setBlogFeedTargets(raw == null ? "" : raw.trim());
        }
        applyInt(config, "blogFeedIntervalMinutes", botProperties::setBlogFeedIntervalMinutes);

        // QQ 许愿直达（B2）：开关 + 许愿墙 API 地址 + 每日上限（铁律②④）
        if (config.containsKey("blogWishEnabled") && !config.get("blogWishEnabled").isBlank()) {
            botProperties.setBlogWishEnabled(Boolean.parseBoolean(config.get("blogWishEnabled").trim()));
        }
        if (config.containsKey("blogWishApiUrl") && !config.get("blogWishApiUrl").isBlank()) {
            botProperties.setBlogWishApiUrl(config.get("blogWishApiUrl").trim());
        }
        applyInt(config, "blogWishDailyLimit", botProperties::setBlogWishDailyLimit);

        // 许愿墙新愿望播报（B7）：开关 + 推送目标 + 轮询间隔（铁律②④）
        if (config.containsKey("blogWishFeedEnabled") && !config.get("blogWishFeedEnabled").isBlank()) {
            botProperties.setBlogWishFeedEnabled(Boolean.parseBoolean(config.get("blogWishFeedEnabled").trim()));
        }
        if (config.containsKey("blogWishFeedTargets")) {
            botProperties.setBlogWishFeedTargets(config.get("blogWishFeedTargets") == null
                    ? "" : config.get("blogWishFeedTargets").trim());
        }
        applyInt(config, "blogWishFeedIntervalMinutes", botProperties::setBlogWishFeedIntervalMinutes);

        // 定时晨昏问候（B6）：开关 + 推送目标 + 时刻文案表（铁律②④；默认关防打扰）
        if (config.containsKey("greetingEnabled") && !config.get("greetingEnabled").isBlank()) {
            botProperties.setGreetingEnabled(Boolean.parseBoolean(config.get("greetingEnabled").trim()));
        }
        if (config.containsKey("greetingTargets")) {
            botProperties.setGreetingTargets(config.get("greetingTargets") == null
                    ? "" : config.get("greetingTargets").trim());
        }
        if (config.containsKey("greetingSchedule")) {
            botProperties.setGreetingSchedule(config.get("greetingSchedule") == null
                    ? "" : config.get("greetingSchedule").trim());
        }

        // 幽幽周报（B9）：开关 + 推送目标 + 周日时刻（铁律②④；默认关）
        if (config.containsKey("blogWeeklyEnabled") && !config.get("blogWeeklyEnabled").isBlank()) {
            botProperties.setBlogWeeklyEnabled(Boolean.parseBoolean(config.get("blogWeeklyEnabled").trim()));
        }
        if (config.containsKey("blogWeeklyTargets")) {
            botProperties.setBlogWeeklyTargets(config.get("blogWeeklyTargets") == null
                    ? "" : config.get("blogWeeklyTargets").trim());
        }
        if (config.containsKey("blogWeeklyCron")) {
            botProperties.setBlogWeeklyCron(config.get("blogWeeklyCron") == null
                    ? "" : config.get("blogWeeklyCron").trim());
        }
    }

    private void applyInt(Map<String, String> config, String key, java.util.function.IntConsumer setter) {
        String value = config.get(key);
        if (value == null || value.isBlank()) return;
        try {
            setter.accept(Integer.parseInt(value.trim()));
        } catch (NumberFormatException ignored) {
        }
    }
}