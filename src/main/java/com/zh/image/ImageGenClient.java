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
 * 图像生成的客户端。
 *
 * <p>请求构造与轮询结果封装在这里，是为了让上层只关心「拿到图或拿到失败」，
 * 不必了解底层工作流的提交细节。
 */
@Slf4j
@Component
public class ImageGenClient {

    private final QQBotProperties bot;
    private final ComfyuiSupervisor supervisor;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Random random = new Random();

    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .build();

    public ImageGenClient(QQBotProperties bot, ComfyuiSupervisor supervisor) {
        this.bot = bot;
        this.supervisor = supervisor;
    }

    public byte[] generate(String templateName, String posPrompt) {
        if (!bot.isImageGenEnabled()) {
            return null;
        }
        try {
            String workflow = renderTemplate(templateName, posPrompt);
            if (workflow == null) {
                return null;
            }

            ObjectNode submitBody = mapper.createObjectNode();
            submitBody.set("prompt", mapper.readTree(workflow));
            Request submit = new Request.Builder()
                    .url(bot.getComfyuiUrl() + "/prompt")
                    .post(RequestBody.create(submitBody.toString(), MediaType.parse("application/json")))
                    .build();
            String promptId;
            try (Response resp = client.newCall(submit).execute()) {
                if (!resp.isSuccessful() || resp.body() == null) {
                    log.warn("ComfyUI 提交失败: HTTP {}（生图降级）", resp.code());
                    return null;
                }
                JsonNode node = mapper.readTree(resp.body().string());
                if (node.has("node_errors") && node.get("node_errors").size() > 0) {
                    log.warn("ComfyUI 工作流校验失败: {}（生图降级）", node.get("node_errors").toString());
                    return null;
                }
                promptId = node.path("prompt_id").asText(null);
            }
            if (promptId == null || promptId.isBlank()) {
                log.warn("ComfyUI 未返回 prompt_id（生图降级）");
                return null;
            }

            long deadline = System.currentTimeMillis() + bot.getImageGenTimeoutMs();
            JsonNode outputs = null;
            // 轮询而不是等回调：ComfyUI 不提供完成通知，两秒一次的代价远小于长连接维护。
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(2000);
                outputs = pollHistory(promptId);
                if (outputs != null) break;
            }
            if (outputs == null) {
                log.warn("生图超时（{}ms），promptId={}（生图降级）", bot.getImageGenTimeoutMs(), promptId);
                return null;
            }

            JsonNode imageMeta = null;
            for (JsonNode nodeOut : outputs) {
                JsonNode imgs = nodeOut.path("images");
                if (imgs.isArray() && imgs.size() > 0) {
                    imageMeta = imgs.get(0);
                    break;
                }
            }
            if (imageMeta == null) {
                log.warn("产出节点没有 images 字段（生图降级）: {}", outputs.toString());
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
                    log.info("生图完成: {} KB（模板 {}）", bytes.length / 1024, templateName);
                    return bytes;
                }
                log.warn("取图失败: HTTP {}（生图降级）", resp.code());
                return null;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {

            log.warn("生图异常: {}（生图降级）", e.getMessage());

            try {
                supervisor.ensureRunning();
            } catch (Exception ignored) {
            }
            return null;
        }
    }

    private String renderTemplate(String templateName, String posPrompt) throws Exception {
        File template = new File(bot.getImageWorkflowDir(), templateName);
        if (!template.exists() || !template.isFile()) {
            log.warn("工作流模板不存在: {}（生图降级）", template.getAbsolutePath());
            return null;
        }
        String workflow = Files.readString(template.toPath());
        workflow = workflow.replace("{{POS}}", posPrompt)
                .replace("{{NEG}}", ImagePrompts.negativeFor(templateName))
                .replace("{{SEED}}", String.valueOf(random.nextLong() & 0x7FFFFFFFFFFFFFFFL));

        mapper.readTree(workflow);
        return workflow;
    }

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

            boolean completed = entry.path("status").path("completed").asBoolean(true);
            return (hasImage && completed) ? outputs : null;
        }
    }
}
