package com.zh.image;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zh.config.QQBotProperties;
import lombok.extern.slf4j.Slf4j;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.MediaType;
import okhttp3.Response;
import org.springframework.stereotype.Component;

import java.io.File;
import java.nio.file.Files;
import java.util.Random;

/**
 * ComfyUI 生图客户端（PLAN §14）：自拍/表情包的<b>唯一</b>生成出口。
 * <p>
 * 契约（PLAN §0.2 生图特例）：
 * <ul>
 *   <li>地址只走 {@code comfyuiUrl}（bot-config.json，铁律④）；</li>
 *   <li>超时用 {@code imageGenTimeoutMs} 特例（150s，SD 低显存生成约 60s）；</li>
 *   <li><b>任何失败静默降级返回 null</b>，调用方回退静态库存图 —— 聊天永不因生图卡死；</li>
 *   <li>提交 → 轮询 /history → /view 取图三步，工作流模板放 imageWorkflowDir，改模板不改代码。</li>
 * </ul>
 * 线程约定：由调用方保证在 mediaExecutor（或其链）上执行，本类不做自己的线程池。
 */
@Slf4j
@Component
public class ImageGenClient {

    private final QQBotProperties bot;
    private final ComfyuiSupervisor supervisor;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Random random = new Random();

    /** 独立 client：POST/GET 单次请求不能继承全局 10s 读超时，但也不宜过长 */
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .build();

    public ImageGenClient(QQBotProperties bot, ComfyuiSupervisor supervisor) {
        this.bot = bot;
        this.supervisor = supervisor;
    }

    /**
     * 按模板生成一张图。
     *
     * @param templateName 模板文件名，如 {@code selfie.json} / {@code meme.json}
     * @param posPrompt    完整正向提示词（{@link ImagePrompts} 组装好的）
     * @return PNG 字节；开关关闭 / 模板缺失 / ComfyUI 不可达 / 超时 一律返回 null
     */
    public byte[] generate(String templateName, String posPrompt) {
        if (!bot.isImageGenEnabled()) {
            return null;
        }
        try {
            String workflow = renderTemplate(templateName, posPrompt);
            if (workflow == null) {
                return null;
            }

            // 1. 提交到 ComfyUI 队列（/prompt 要求 {"prompt": ...} 包一层）
            ObjectNode submitBody = mapper.createObjectNode();
            submitBody.set("prompt", mapper.readTree(workflow));
            Request submit = new Request.Builder()
                    .url(bot.getComfyuiUrl() + "/prompt")
                    .post(RequestBody.create(submitBody.toString(), MediaType.parse("application/json")))
                    .build();
            String promptId;
            try (Response resp = client.newCall(submit).execute()) {
                if (!resp.isSuccessful() || resp.body() == null) {
                    log.warn("🖼️ ComfyUI 提交失败: HTTP {}（生图降级）", resp.code());
                    return null;
                }
                JsonNode node = mapper.readTree(resp.body().string());
                if (node.has("node_errors") && node.get("node_errors").size() > 0) {
                    log.warn("🖼️ ComfyUI 工作流校验失败: {}（生图降级）", node.get("node_errors").toString());
                    return null;
                }
                promptId = node.path("prompt_id").asText(null);
            }
            if (promptId == null || promptId.isBlank()) {
                log.warn("🖼️ ComfyUI 未返回 prompt_id（生图降级）");
                return null;
            }

            // 2. 轮询 /history/{id}，deadline 由 imageGenTimeoutMs 控制
            long deadline = System.currentTimeMillis() + bot.getImageGenTimeoutMs();
            JsonNode outputs = null;
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(2000);
                outputs = pollHistory(promptId);
                if (outputs != null) break;
            }
            if (outputs == null) {
                log.warn("🖼️ 生图超时（{}ms），promptId={}（生图降级）", bot.getImageGenTimeoutMs(), promptId);
                return null;
            }

            // 3. outputs 按「节点ID → 该节点产出」组织（如 {"8":{"images":[...]}}），
            //    遍历找第一个带 images 的节点，/view 拉回字节
            JsonNode imageMeta = null;
            for (JsonNode nodeOut : outputs) {
                JsonNode imgs = nodeOut.path("images");
                if (imgs.isArray() && imgs.size() > 0) {
                    imageMeta = imgs.get(0);
                    break;
                }
            }
            if (imageMeta == null) {
                log.warn("🖼️ 产出节点没有 images 字段（生图降级）: {}", outputs.toString());
                return null;
            }
            String url = bot.getComfyuiUrl() + "/view?filename="
                    + java.net.URLEncoder.encode(imageMeta.path("filename").asText(), "UTF-8")
                    + "&subfolder=" + java.net.URLEncoder.encode(imageMeta.path("subfolder").asText(""), "UTF-8")
                    + "&type=" + java.net.URLEncoder.encode(imageMeta.path("type").asText("output"), "UTF-8");
            Request fetch = new Request.Builder().url(url).get().build();
            try (Response resp = client.newCall(fetch).execute()) {
                if (resp.isSuccessful() && resp.body() != null) {
                    byte[] bytes = resp.body().bytes();
                    log.info("🖼️ 生图完成: {} KB（模板 {}）", bytes.length / 1024, templateName);
                    return bytes;
                }
                log.warn("🖼️ 取图失败: HTTP {}（生图降级）", resp.code());
                return null;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            // ComfyUI 没启动 / 连接拒绝是最常见路径，warn 一条即可，别打堆栈刷屏
            log.warn("🖼️ 生图异常: {}（生图降级）", e.getMessage());
            // 崩溃自愈（2026-11-06）：ComfyUI 偶发 access violation 蒸发，这里拉起，
            // 本次请求照旧降级，约 1~2 分钟后下次生图恢复
            try {
                supervisor.ensureRunning();
            } catch (Exception ignored) {
            }
            return null;
        }
    }

    /** 读模板 → 占位符替换。模板缺失/非法返回 null */
    private String renderTemplate(String templateName, String posPrompt) throws Exception {
        File template = new File(bot.getImageWorkflowDir(), templateName);
        if (!template.exists() || !template.isFile()) {
            log.warn("🖼️ 工作流模板不存在: {}（生图降级）", template.getAbsolutePath());
            return null;
        }
        String workflow = Files.readString(template.toPath());
        workflow = workflow.replace("{{POS}}", posPrompt)
                .replace("{{NEG}}", ImagePrompts.negativeFor(templateName))
                .replace("{{SEED}}", String.valueOf(random.nextLong() & 0x7FFFFFFFFFFFFFFFL));
        // 模板本身必须是合法 JSON（防止手改模板时留了占位符没替换干净）
        mapper.readTree(workflow);
        return workflow;
    }

    /** 轮询 /history/{id}：完成返回 outputs 节点，未完成/出错返回 null */
    private JsonNode pollHistory(String promptId) throws Exception {
        Request req = new Request.Builder().url(bot.getComfyuiUrl() + "/history/" + promptId).get().build();
        try (Response resp = client.newCall(req).execute()) {
            if (!resp.isSuccessful() || resp.body() == null) {
                return null;
            }
            JsonNode root = mapper.readTree(resp.body().string());
            JsonNode entry = root.path(promptId);
            if (entry.isMissingNode() || !entry.has("outputs")) {
                return null;
            }
            JsonNode outputs = entry.get("outputs");
            boolean hasImage = false;
            for (JsonNode nodeOut : outputs) {
                if (nodeOut.path("images").isArray() && nodeOut.path("images").size() > 0) {
                    hasImage = true;
                    break;
                }
            }
            // status 里 completed 为 false 时 outputs 也可能先出现，稳妥起见同时看 completed
            boolean completed = entry.path("status").path("completed").asBoolean(true);
            return (hasImage && completed) ? outputs : null;
        }
    }
}
