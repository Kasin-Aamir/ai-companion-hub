package com.zh.qzone;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zh.client.QQMessageSender;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * QQ空间说说发表器（PLAN §12）。
 * <p>
 * 走现有 NapCat WS 通道调扩展 action {@code send_qzone_msg}（带图/权限字段预留，
 * 当前只发纯文字），echo 关联拿回包判定成败。要求 NapCat 版本支持该扩展 API
 * （v4.x，旧版会回 unknown action，按失败降级处理）。
 * <p>
 * 降级死命令：任何异常（连接不可用 / 超时 / retcode 非 0）→ 记日志返回 false，
 * 绝不抛出阻塞调用方，更不影响聊天主流程。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class QzonePoster {

    private final QQMessageSender sender;
    private final ObjectMapper mapper = new ObjectMapper();

    /** 通用外呼超时（PLAN §0.2：8s） */
    private static final long ACTION_TIMEOUT_MS = 8_000L;

    /**
     * 发表一条纯文字说说。
     *
     * @return true = NapCat 确认已发表（retcode 0，含 tid）
     */
    public boolean post(String content) {
        return post(content, null);
    }

    /**
     * 发表一条说说（PLAN §14：可带实时生成的自拍图）。
     * image 为 null 时与纯文字版完全一致；带图走 {@code send_qzone_msg} 扩展的
     * images 字段（base64 形态）。NapCat 版本不支持带图时会回非 0，按失败降级，
     * 调用方可自行回退纯文字发表。
     *
     * @param image 生成的图片 PNG 字节；null = 不带图
     * @return true = NapCat 确认已发表（retcode 0，含 tid）
     */
    public boolean post(String content, byte[] image) {
        if (content == null || content.isBlank()) {
            return false;
        }
        try {
            ObjectNode params = mapper.createObjectNode();
            params.put("content", content);
            params.put("ugc_right", 1); // 所有人可见；指定可见范围走扩展字段，仍不启用
            if (image != null && image.length > 0) {
                // PLAN §12 预留的 images 扩展字段：base64 形态，与聊天发图同源
                com.fasterxml.jackson.databind.node.ArrayNode images = params.putArray("images");
                images.add("base64://" + java.util.Base64.getEncoder().encodeToString(image));
            }
            ObjectNode resp = sender.callAction("send_qzone_msg", params, ACTION_TIMEOUT_MS).join();
            int retcode = resp == null ? -1 : resp.path("retcode").asInt(-1);
            if (retcode == 0) {
                log.info("✅ 说说已发表{} tid={} content={}",
                        image != null ? "（带图 " + image.length / 1024 + "KB）" : "",
                        resp.path("data").path("tid").asText(""), content);
                return true;
            }
            log.warn("🚫 说说发表失败 retcode={} resp={}", retcode, resp);
            return false;
        } catch (Exception e) {
            log.warn("🚫 说说发表异常（静默降级）: {}", e.getMessage());
            return false;
        }
    }
}
