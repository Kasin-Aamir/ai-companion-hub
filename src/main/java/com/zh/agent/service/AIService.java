package com.zh.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zh.agent.component.PromptAssembler;
import com.zh.agent.component.ResponseParser;
import com.zh.agent.tool.ToolCallLoop;
import com.zh.agent.tool.ToolRegistry;
import com.zh.config.QQBotProperties;
import com.zh.config.TtsProperties;
import com.zh.config.LlmProperties;
import com.zh.entity.BotMemory;
import com.zh.entity.ChatLog;
import com.zh.entity.MemoryItem;
import com.zh.entity.MemorySummary;
import com.zh.mapper.ChatLogMapper;
import com.zh.mapper.MemorySummaryMapper;
import com.zh.state.HistoryStore;
import lombok.extern.slf4j.Slf4j;
import okhttp3.*;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
public class AIService {

    private final LlmProperties llm;
    private final TtsProperties tts;
    private final QQBotProperties bot;
    private final HistoryStore historyStore;
    private final ChatLogMapper chatLogMapper;
    private final MemorySummaryMapper memorySummaryMapper;
    private final PromptAssembler promptAssembler;
    private final ResponseParser responseParser;
    private final MemoryService memoryService;
    private final com.zh.tts.TtsService ttsService;
    private final TavilySearchClient tavilySearch;
    private final RagContextClient ragContext;
    private final ToolRegistry toolRegistry;
    private final TokenUsageRecorder tokenRecorder;
    /** 异步落库线程池（bot-io-*不再占 ForkJoinPool.commonPool） */
    private final java.util.concurrent.ExecutorService ioExecutor;

    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build();
    private final ObjectMapper mapper = new ObjectMapper();
    private final Random random = new Random();

    private static final long MAX_IMAGE_BYTES = 5 * 1024 * 1024;

    private static final String[] ERROR_EXCUSES = {
            "切，网线刚才被本小姐不小心踢掉了，你刚才说什么？",
            "哈？本小姐刚才在发呆，没听清，再给你一次重新组织语言的机会。",
            "哼，突然不想理你了，晾你几秒钟怎么了？",
            "（敲了敲屏幕）喂？信号不好，主人你是不是在什么深山老林里？",
            "别吵，本小姐刚才正在思考人生，被你打断了，快道歉！",
            "笨蛋主人，发消息这么慢，本小姐都等得快睡着了。"
    };

    public AIService(LlmProperties llm,
                     TtsProperties tts,
                     QQBotProperties bot,
                     HistoryStore historyStore,
                     ChatLogMapper chatLogMapper,
                     MemorySummaryMapper memorySummaryMapper,
                     PromptAssembler promptAssembler,
                     ResponseParser responseParser,
                     MemoryService memoryService,
                     com.zh.tts.TtsService ttsService,
                     TavilySearchClient tavilySearch,
                     RagContextClient ragContext,
                     ToolRegistry toolRegistry,
                     com.zh.agent.service.TokenUsageRecorder tokenRecorder,
                     @org.springframework.beans.factory.annotation.Qualifier("ioExecutor") java.util.concurrent.ExecutorService ioExecutor) {
        this.llm = llm;
        this.tts = tts;
        this.bot = bot;
        this.historyStore = historyStore;
        this.chatLogMapper = chatLogMapper;
        this.memorySummaryMapper = memorySummaryMapper;
        this.promptAssembler = promptAssembler;
        this.responseParser = responseParser;
        this.memoryService = memoryService;
        this.ttsService = ttsService;
        this.tavilySearch = tavilySearch;
        this.ragContext = ragContext;
        this.toolRegistry = toolRegistry;
        this.tokenRecorder = tokenRecorder;
        this.ioExecutor = ioExecutor;
    }

    /** 当前调用场景（userId + scene），由各入口 set、callApi 统一读取；ThreadLocal 避免改 8 处签名 */
    private final ThreadLocal<String[]> callScene = new ThreadLocal<>();
    private void scene(long userId, String name) { callScene.set(new String[]{String.valueOf(userId), name}); }
    private void clearScene() { callScene.remove(); }
    /** 兜底：入口没打标记时用 (0, UNKNOWN)，绝不因 ThreadLocal 漏清影响主链 */
    private String[] currentScene() {
        String[] s = callScene.get();
        return s == null ? new String[]{"0", "UNKNOWN"} : s;
    }

    /**
     * 生成“说说/朋友圈正文”这类不属于对话的内容：
     * 只调模型 + 解析，<b>不写 chat_log、不写对话历史</b>——否则空间文案会以 assistant 身份混进聊天上下文，
     * 让她以为自己在聊天里说过这句话，也会污染“用户最近说过话”的空闲判定。
     */
    public String generateOffline(long userId, String trigger) {
        scene(userId, "OFFLINE");
        try {
            String basePrompt = promptAssembler.buildLiteSystemPrompt(userId);
            basePrompt += promptAssembler.buildEnvironmentContext(userId, false, "");
            List<Map<String, String>> messages = new ArrayList<>();
            messages.add(Map.of("role", "system", "content", basePrompt));
            messages.add(Map.of("role", "user", "content", trigger));
            String reply = callApi(toObjectMessages(messages), llm.getModel());
            if (reply == null || reply.isBlank()) {
                return "";
            }
            com.zh.agent.component.ReplyResult parsed = responseParser.processReply(userId, reply);
            return parsed.isBlank() ? "" : parsed.text();
        } catch (Exception e) {
            log.warn("离线内容生成失败: {}", e.getMessage());
            return "";
        } finally {
            clearScene();
        }
    }

    /**
     * 旧签名（私聊管线）
     */
    public com.zh.agent.component.ReplyResult getAIReply(long userId, String userMessage) {
        return getAIReply(userId, userMessage, false, 0L, "CHAT");
    }

    /**
     * 会话维度重载，增加 actionType
     */
    public com.zh.agent.component.ReplyResult getAIReply(long userId, String userMessage, boolean group, long groupId, String actionType) {
        scene(userId, actionType == null ? "CHAT" : actionType);
        try {
            List<Map<String, String>> messages = group
                    ? buildGroupMessages(userId, userMessage)
                    : promptAssembler.buildMessages(userId, userMessage);

            String sessionKey = HistoryStore.sessionKeyOf(userId, group, groupId);

            // 统一注入环境上下文
            String envContext = promptAssembler.buildEnvironmentContext(userId, group, actionType);
            if (!messages.isEmpty() && "system".equals(messages.get(0).get("role"))) {
                Map<String, String> oldSystem = messages.get(0);
                Map<String, String> newSystemMsg = new HashMap<>();
                newSystemMsg.put("role", "system");
                newSystemMsg.put("content", oldSystem.get("content") + envContext);
                messages.set(0, newSystemMsg);
            }

            String reply;
            try {
                reply = generateReply(userId, messages, userMessage, group);
            } catch (Exception apiException) {
                log.warn("LLM API 崩溃/被风控了！触发影帝级掩饰", apiException);
                String excuse = ERROR_EXCUSES[new Random().nextInt(ERROR_EXCUSES.length)];
                saveErrorToMemory(userId, sessionKey, group, userMessage, excuse);
                return com.zh.agent.component.ReplyResult.of(excuse);
            }

            com.zh.agent.component.ReplyResult parsed = responseParser.processReply(userId, reply);
            String finalReply = maybeLeakDiary(userId, parsed.text(), userMessage, group);

            rememberExchange(sessionKey, messages, finalReply);
            saveToDatabase(userId, userMessage, finalReply);
            return new com.zh.agent.component.ReplyResult(finalReply, parsed.tts());

        } catch (Exception e) {
            log.error("AI 回复失败", e);
            return com.zh.agent.component.ReplyResult.of("（呜...女仆大脑短路了）");
        } finally {
            clearScene();
        }
    }

    /**
     * 联网搜索（RAG）生成：闸门命中时优先 Tavily 检索→注入 system→正常生成；
     * Tavily 未配 key/失败回落 LLM web_search 工具（赠品额度）；再失败降级普通对话。
     */
    private String generateReply(long userId, List<Map<String, String>> messages, String userMessage, boolean group) throws Exception {
        if (ragContext.isEnabled()) {
            String block = ragContext.contextBlock(group ? 0L : userId, userMessage);
            if (block != null) {
                injectSystem(messages, "\n【知识库检索结果】\n" + block
                        + "\n回答时优先依据以上资料；资料不足就直说不知道，不要编造。");
                log.info("RAG 知识库上下文注入: user={}", userId);
                return callApi(toObjectMessages(messages), llm.getModel());
            }
        }
        if (llm.isWebSearchEnabled() && com.zh.agent.component.SearchIntentGate.shouldSearch(userMessage)) {
            String block = tavilySearch.searchBlock(userMessage);
            if (block != null) {
                injectSystem(messages, block);
                String reply = callApi(toObjectMessages(messages), llm.getModel());
                log.info("Tavily 联网检索作答: user={}", userId);
                return reply;
            }
            try {
                String reply = callApi(toObjectMessages(messages), llm.getModel(), buildWebSearchTools());
                log.info("web_search 作答: user={}", userId);
                return reply;
            } catch (Exception searchException) {
                log.warn("检索链路失败，降级普通对话: {}", searchException.getMessage());
            }
        }
        if (llm.isToolLoopEnabled()) {
            try {
                ToolCallLoop loop = new ToolCallLoop(toolRegistry, llm.getToolLoopMaxRounds(),
                        llm.getToolLoopToolTimeoutMs(), llm.getToolLoopResultMaxChars(),
                        llm.getToolLoopCircuitCooldownMs(), llm.getToolLoopCircuitFailures());
                String loopReply = loop.run(this::callApiMessage, toObjectMessages(messages),
                        llm.getModel(), group ? 0L : userId, ioExecutor);
                if (loopReply != null && !loopReply.isBlank()) {
                    return loopReply;
                }
            } catch (Exception e) {
                // 工具层失败不阻断主聊天链路，降级为普通对话。
                log.warn("工具循环失败，降级普通对话: {}", e.getMessage());
            }
        }
        return callApi(toObjectMessages(messages), llm.getModel());
    }

    /** 把额外上下文追加到 messages 首条 system 消息（与 envContext 注入同套路） */
    private static void injectSystem(List<Map<String, String>> messages, String extra) {
        if (!messages.isEmpty() && "system".equals(messages.get(0).get("role"))) {
            Map<String, String> sys = messages.get(0);
            Map<String, String> patched = new HashMap<>(sys);
            patched.put("content", sys.get("content") + extra);
            messages.set(0, patched);
        }
    }

    private static String groupModeDeclaration() {
        return "\n【群聊模式】现在不是私聊,你在 QQ 群里。发言对象不是你一个人,不要称呼对方为"
                + "「主人」,不要用情侣/亲密人设说话,语气保持毒舌傲娇(克制的只是长度不是态度),回复控制在 30 字以内。"
                + "这条消息的开头会标注发言者身份,请自然称呼对方的昵称。"
                + "【绝对禁止】：绝对不要重复你上一句说过的话！上一轮发过的日记、抱怨，这一轮绝对不能再发！如果无话可说，就简短地回一句‘切’或者‘嗯’。"
                + "【绝对禁令】：绝对不要连续发送两条以上相同意思的消息！如果不知道说什么，就简短地回一个“切”或者“？”！";
    }

    private List<Map<String, String>> buildGroupMessages(long userId, String userMessage) {
        List<Map<String, String>> messages = new ArrayList<>();
        // 环境信息已在 getAIReply 里统一注入，这里只保留基础人设和群聊约束
        String system = promptAssembler.buildSystemPrompt(userId, "") + groupModeDeclaration();
        messages.add(Map.of("role", "system", "content", system));
        messages.add(Map.of("role", "user", "content", userMessage));
        return messages;
    }

    /**
     * "误发日记"场景修正：只在用户本轮明确提到"日记"时才触发，不再以 1% 概率随机插入任意聊天；
     * 日记原文统一经 {@link DiaryText#clean} 清洗（去标签/竖线/标题前缀）后再拼接。
     */
    private String maybeLeakDiary(long userId, String cleanReply, String userMessage, boolean isGroup) {
        try {
            if (isGroup) {
                return cleanReply;
            }
            if (userMessage == null || !userMessage.contains("日记")) {
                return cleanReply;
            }

            QueryWrapper<MemorySummary> qw = new QueryWrapper<>();
            qw.eq("user_id", userId).orderByDesc("create_time").last("LIMIT 1");
            MemorySummary diary = memorySummaryMapper.selectOne(qw);
            if (diary == null || diary.getSummaryText() == null || diary.getSummaryText().isBlank()) {
                return cleanReply;
            }
            String diaryText = com.zh.agent.component.DiaryText.clean(diary.getSummaryText());
            if (diaryText.isBlank()) {
                return cleanReply;
            }

            String leaked = cleanReply
                    + "\n\n对了对了，本小姐昨天写了日记，勉强给你看一眼好了，反正不许外传！\n"
                    + "—————\n" + diaryText + "\n—————\n"
                    + "（等等？！本小姐好像手滑发错了什么……总之你就当没看见！删掉！快删掉！）";

            MemoryItem item = new MemoryItem();
            item.setType(BotMemory.TYPE_SELF_FLAG);
            item.setImportance(5);
            item.setTags(List.of("社死", "日记"));
            item.setContent("我昨天手滑把日记发给主人了，日记里写的是：" + diaryText + "，我感觉好丢脸。");
            memoryService.saveMemory(userId, item);

            return leaked;
        } catch (Exception e) {
            log.error("日记泄露流程异常，回退为正常回复", e);
            return cleanReply;
        }
    }

    public com.zh.agent.component.ReplyResult generateProactiveMessage(long userId, String triggerEvent) {
        return generateProactiveMessage(userId, triggerEvent, false, 0L);
    }

    public com.zh.agent.component.ReplyResult generateProactiveMessage(long userId, String triggerEvent, boolean group, long groupId) {
        scene(userId, "PROACTIVE");
        try {
            List<Map<String, String>> messages = new ArrayList<>();

            String basePrompt = promptAssembler.buildLiteSystemPrompt(userId);
            if (group) {
                basePrompt += groupModeDeclaration();
            }

            // 主动消息也要注入环境（比如时间）
            String envContext = promptAssembler.buildEnvironmentContext(userId, group, "PROACTIVE");
            basePrompt += envContext;

            messages.add(Map.of("role", "system", "content", basePrompt));
            messages.add(Map.of("role", "user", "content", "【系统突发事件】：" + triggerEvent + "。请根据此事件，主动给主人发一条消息。"));

            String reply = callApi(toObjectMessages(messages), llm.getModel());
            if (reply == null || reply.isBlank()) {
                return com.zh.agent.component.ReplyResult.EMPTY;
            }

            com.zh.agent.component.ReplyResult parsed = responseParser.processReply(userId, reply);
            if (parsed.isBlank()) {
                return com.zh.agent.component.ReplyResult.EMPTY;
            }
            String cleanReply = parsed.text();

            saveAssistantOnlyToDatabase(userId, cleanReply);

            historyStore.appendAssistant(HistoryStore.sessionKeyOf(userId, group, groupId), cleanReply);
            return parsed;
        } catch (Exception e) {
            log.error("主动消息生成失败", e);
            return com.zh.agent.component.ReplyResult.EMPTY;
        } finally {
            clearScene();
        }
    }

//    public String getVisionReply(long userId, String userMessage, String imageUrl) {
//        return getVisionReply(userId, userMessage, imageUrl, false, 0L);
//    }

    public com.zh.agent.component.ReplyResult getVisionReply(long userId, String userMessage, String imageUrl, boolean group, long groupId) {
        scene(userId, "VISION");
        try {
            String base64Image = downloadImageAsBase64(imageUrl);
            if (base64Image == null) {
                return com.zh.agent.component.ReplyResult.of("（呜...本小姐加载不了这张图）");
            }

            Map<String, Object> visionUserMsg = new HashMap<>();
            visionUserMsg.put("role", "user");
            List<Map<String, Object>> contentList = new ArrayList<>();

            Map<String, Object> textPart = new HashMap<>();
            textPart.put("type", "text");
            textPart.put("text", "这是一个QQ聊天中的图片或表情包。请详细描述图片里的角色、物体、文字，并重点判断这个表情包传达的【情绪】" +
                    "（比如：开心、无语、流泪、鄙视、震惊、色眯眯等）。客观描述即可。");
            contentList.add(textPart);

            Map<String, Object> imagePart = new HashMap<>();
            imagePart.put("type", "image_url");
            imagePart.put("image_url", Map.of("url", base64Image));
            contentList.add(imagePart);

            visionUserMsg.put("content", contentList);
            String imageDescription = callApi(List.of(visionUserMsg), llm.getVisionModel());

            log.info("视觉模型读图结果: {}", imageDescription);

            // 第二段主模型生成归到 CHAT 场景，视觉模型单独记 VISION
            scene(userId, "CHAT");
            return replyToImage(userId, userMessage, imageDescription, group, groupId);
        } catch (Exception e) {
            log.error("视觉回复失败", e);
            return com.zh.agent.component.ReplyResult.of("（呜...本小姐看不懂这张破图）");
        } finally {
            clearScene();
        }
    }

    /**
     * 图片消息回复 修复）：走正常对话管线，而不是“主动消息”管线。
     * <p>
     * 旧实现复用 generateProactiveMessage：用户发图被记成 user=[系统触发]、Redis 历史只追加 assistant 单边，
     * 模型以为自己在“主动搭话”，对话记录也看不出是谁发的图。现在：
     * <ul>
     *   <li>图片描述注入 system，不污染 user 历史；</li>
     *   <li>chat_log 记为 [图片] + 用户原话；</li>
     *   <li>环境上下文按 CHAT 注入（不写“触发动作：主动找用户搭话”）。</li>
     * </ul>
     */
    private com.zh.agent.component.ReplyResult replyToImage(long userId, String userMessage, String imageDescription,
                                                          boolean group, long groupId) throws Exception {
        //  userMessage 已被 CqCodeParser 转成 "[图片]"，
        // 这里再拼一次 "[图片] " 会变成 "[图片] [图片]"，模型以为用户发了两张图。
        String loggedUser = (userMessage == null || userMessage.isBlank())
                ? "[图片]"
                : (userMessage.contains("[图片]") ? userMessage.trim() : "[图片] " + userMessage.trim());
        String sessionKey = HistoryStore.sessionKeyOf(userId, group, groupId);
        List<Map<String, String>> messages = group
                ? buildGroupMessages(userId, loggedUser)
                : promptAssembler.buildMessages(userId, loggedUser);

        String envContext = promptAssembler.buildEnvironmentContext(userId, group, "CHAT");
        injectSystem(messages, envContext);

        // 图片描述放在最后一条 user 消息里——比 system 末尾更靠近生成位置，模型才会真的用它。
        // 存 Redis 历史前会还原成 loggedUser，描述不进历史、不污染后续对话。
        String imageNote = "\n【图片内容】" + imageDescription
                + "\n针对图里画的东西回应，别只说“发了图片”，也别用“我看到一张图”开头。";
        for (int i = messages.size() - 1; i >= 0; i--) {
            Map<String, String> m = messages.get(i);
            if ("user".equals(m.get("role"))) {
                Map<String, String> patched = new HashMap<>(m);
                patched.put("content", m.get("content") + imageNote);
                messages.set(i, patched);
                break;
            }
        }

        String reply = generateReply(userId, messages, loggedUser, group);
        com.zh.agent.component.ReplyResult parsed = responseParser.processReply(userId, reply);
        if (parsed.isBlank()) {
            return com.zh.agent.component.ReplyResult.of("（呜...本小姐看不懂这张破图）");
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            if ("user".equals(messages.get(i).get("role"))) {
                messages.set(i, Map.of("role", "user", "content", loggedUser));
                break;
            }
        }
        rememberExchange(sessionKey, messages, parsed.text());
        saveToDatabase(userId, loggedUser, parsed.text());
        return new com.zh.agent.component.ReplyResult(parsed.text(), parsed.tts());
    }

    private String downloadImageAsBase64(String imageUrl) throws Exception {
        // 桌宠屏幕截图直传 data URI，无需下载
        if (imageUrl != null && imageUrl.startsWith("data:image/")) {
            return imageUrl;
        }
        try (Response imgResp = client.newCall(new Request.Builder().url(imageUrl).build()).execute()) {
            if (!imgResp.isSuccessful() || imgResp.body() == null) {
                return null;
            }
            //  先看 Content-Length，再用有界读兜住 chunked 响应，
            // 避免「先读全量再判大小」把超大图整个吃进堆
            if (imgResp.body().contentLength() > MAX_IMAGE_BYTES) {
                log.warn("图片超过 {} 字节，放弃识别", MAX_IMAGE_BYTES);
                return null;
            }
            byte[] bytes = com.zh.util.BoundedStreams.readAtMost(imgResp.body().byteStream(), MAX_IMAGE_BYTES);
            if (bytes == null) {
                log.warn("图片超过 {} 字节，放弃识别", MAX_IMAGE_BYTES);
                return null;
            }

            java.awt.image.BufferedImage bufferedImage = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(bytes));
            if (bufferedImage == null) {
                return null;
            }

            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(bufferedImage, "png", baos);
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(baos.toByteArray());
        }
    }

    private List<Map<String, Object>> toObjectMessages(List<Map<String, String>> messages) {
        List<Map<String, Object>> result = new ArrayList<>(messages.size());
        for (Map<String, String> msg : messages) {
            result.add(new HashMap<>(msg));
        }
        return result;
    }

    private String callApi(List<Map<String, Object>> messages, String modelName) throws Exception {
        return callApi(messages, modelName, null);
    }

    /** web_search 请求体（tools 字段），见 docs.bigmodel.cn/guide/tools/web-search */
    private List<Map<String, Object>> buildWebSearchTools() {
        Map<String, Object> ws = new HashMap<>();
        ws.put("enable", true);
        ws.put("search_engine", llm.getWebSearchEngine());
        ws.put("count", 5);
        Map<String, Object> tool = new HashMap<>();
        tool.put("type", "web_search");
        tool.put("web_search", ws);
        List<Map<String, Object>> tools = new ArrayList<>();
        tools.add(tool);
        return tools;
    }

    private String callApi(List<Map<String, Object>> messages, String modelName,
                           List<Map<String, Object>> tools) throws Exception {
        return extractContent(callApiMessage(messages, modelName, tools));
    }

    /**
     * 发请求并返回完整 message Map（含 content 与 tool_calls）。
     * 工具循环需要 tool_calls 才能判断是否继续调工具，普通对话只需 content，故分两层。
     */
    private Map<String, Object> callApiMessage(List<Map<String, Object>> messages, String modelName,
                                                List<Map<String, Object>> tools) throws Exception {
        long startedMs = System.currentTimeMillis();
        String[] sc = currentScene();
        // token 流水：成功/失败都记；usage 在异常路径下可能为 null，记 0
        int[] usage = {0, 0, 0};   // prompt / completion / total
        int[] detail = {0, 0};      // reasoning_tokens / cached_tokens
        boolean ok = false;
        String err = "";
        try {
            List<Map<String, Object>> sanitized = new ArrayList<>(messages.size());
            for (Map<String, Object> msg : messages) {
                Map<String, Object> copy = new HashMap<>(msg);
                Object content = copy.get("content");
                if (content instanceof String s) {
                    copy.put("content", sanitize(s));
                }
                sanitized.add(copy);
            }

            Map<String, Object> body = new HashMap<>();
            body.put("model", modelName);
            body.put("messages", sanitized);
            body.put("temperature", 0.95);
            if (tools != null) {
                body.put("tools", tools);
            }

            Request request = new Request.Builder()
                    .url(llm.getApiUrl())
                    .addHeader("Authorization", "Bearer " + llm.getApiKey())
                    .addHeader("Content-Type", "application/json")
                    .post(RequestBody.create(mapper.writeValueAsString(body), MediaType.parse("application/json")))
                    .build();

            try (Response response = client.newCall(request).execute()) {
                String json = response.body() != null ? response.body().string() : "";
                Map<?, ?> map = mapper.readValue(json, Map.class);

                Object usageObj = map.get("usage");
                if (usageObj instanceof Map<?, ?> u) {
                    usage[0] = TokenUsageRecorder.usageInt(u, "prompt_tokens");
                    usage[1] = TokenUsageRecorder.usageInt(u, "completion_tokens");
                    usage[2] = TokenUsageRecorder.usageInt(u, "total_tokens");
                    // completion 大头是推理链，不拆开看会误判「输出很长」
                    detail[0] = TokenUsageRecorder.usageDetail(u, "completion_tokens_details", "reasoning_tokens");
                    detail[1] = TokenUsageRecorder.usageDetail(u, "prompt_tokens_details", "cached_tokens");
                    log.info("tokens prompt={} completion={} total={} (reasoning={} cached={})",
                            usage[0], usage[1], usage[2], detail[0], detail[1]);
                }

                if (map.get("choices") == null) {
                    err = "HTTP " + response.code() + " " + json;
                    log.error("API 报错 (HTTP {}): {}", response.code(), json);
                    throw new IllegalStateException("API 返回异常: " + err);
                }

                List<?> choices = (List<?>) map.get("choices");
                if (choices.isEmpty()) {
                    err = "API 返回空 choices";
                    throw new IllegalStateException(err);
                }
                Map<?, ?> firstChoice = (Map<?, ?>) choices.get(0);
                Map<?, ?> message = (Map<?, ?>) firstChoice.get("message");
                ok = true;
                @SuppressWarnings("unchecked")
                Map<String, Object> result = message != null ? new HashMap<>((Map<String, Object>) message) : new HashMap<>();
                return result;
            }
        } catch (Exception e) {
            if (err.isEmpty()) err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            throw e;
        } finally {
            try {
                long userId = Long.parseLong(sc[0]);
                tokenRecorder.record(userId, sc[1], modelName, usage[0], usage[1], detail[0], detail[1],
                        usage[2], (int) Math.min(Integer.MAX_VALUE, System.currentTimeMillis() - startedMs),
                        TokenUsageRecorder.preview(messages), ok, err);
            } catch (Exception ignored) {
                // token 统计是增益项，绝不因为埋点失败影响回复
            }
        }
    }

    /** 从 message Map 取 content 字符串；tool_calls 场景 content 可能为 null */
    private static String extractContent(Map<String, Object> message) {
        Object content = message.get("content");
        return content != null ? String.valueOf(content) : "";
    }

    private String sanitize(String content) {
        return content.replace("照片", "图片").replace("偷拍", "看").replace("偷偷传", "分享").replace("私密", "普通").replace("死", "晕倒");
    }

    private void saveToDatabase(long userId, String userMsg, String aiMsg) {
        CompletableFuture.runAsync(() -> {
            try {
                ChatLog userLog = new ChatLog();
                userLog.setUserId(userId);
                userLog.setRole("user");
                userLog.setContent(userMsg);
                userLog.setCreateTime(LocalDateTime.now());
                chatLogMapper.insert(userLog);

                ChatLog aiLog = new ChatLog();
                aiLog.setUserId(userId);
                aiLog.setRole("assistant");
                aiLog.setContent(aiMsg);
                aiLog.setCreateTime(LocalDateTime.now());
                chatLogMapper.insert(aiLog);
            } catch (Exception e) {
                log.error("聊天记录入库失败", e);
            }
        }, ioExecutor);
    }

    /**
     * 语音合成（P5：委托 {@link com.zh.tts.TtsService}，按 {@code ttsMode} 路由三引擎）
     * 保留原签名以兼容既有调用点。
     *
     * @return 本地音频绝对路径；任何失败返回 null（调用方降级发纯文本）
     */
    public String generateVoice(String text) {
        return ttsService.synthesize(text);
    }

    /**
     * 带语音参数的重载：模型显式值 > 情绪预设 > 引擎默认。
     *
     * @param text     待合成文本
     * @param ttsParam 模型显式语音参数，可为 null
     * @param emotion  情绪标签（来自回复标签或 mood_today），可为 null
     */
    public String generateVoice(String text, com.zh.tts.TtsParam ttsParam, String emotion) {
        return ttsService.synthesize(text, ttsParam, emotion);
    }


    private void saveErrorToMemory(long userId, String sessionKey, boolean group, String userMessage, String excuse) {
        try {
            List<Map<String, String>> messages = historyStore.read(sessionKey);

            if (messages.isEmpty()) {
                String fallbackSystem = promptAssembler.buildSystemPrompt(userId, userMessage);
                if (group) {
                    fallbackSystem += groupModeDeclaration();
                }
                messages.add(Map.of("role", "system", "content", fallbackSystem));
            }

            messages.add(Map.of("role", "user", "content", userMessage));
            messages.add(Map.of("role", "assistant", "content", excuse));
            historyStore.trimToCapacity(messages);
            historyStore.save(sessionKey, messages);
            saveToDatabase(userId, userMessage, excuse);
        } catch (Exception e) {
            log.error("存借口失败", e);
        }
    }

    /**
     * 只落 assistant 行：主动消息没有真实 user 输入，不再伪造一条 user "[系统触发]"
     * 污染 chat_log / 日记素材。
     */
    private void saveAssistantOnlyToDatabase(long userId, String aiMsg) {
        CompletableFuture.runAsync(() -> {
            try {
                ChatLog aiLog = new ChatLog();
                aiLog.setUserId(userId);
                aiLog.setRole("assistant");
                aiLog.setContent(aiMsg);
                aiLog.setCreateTime(LocalDateTime.now());
                chatLogMapper.insert(aiLog);
            } catch (Exception e) {
                log.error("主动消息入库失败", e);
            }
        }, ioExecutor);
    }

    private void rememberExchange(String sessionKey, List<Map<String, String>> messages, String reply) {
        messages.add(Map.of("role", "assistant", "content", reply));
        historyStore.trimToCapacity(messages);
        historyStore.save(sessionKey, messages);
    }
}