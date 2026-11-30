package com.zh.qzone;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zh.client.QQMessageSender;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 空间说说的发布执行。
 *
 * <p>带超时等待协议端回执，是为了让上层能区分「已发布」与「发出但结果未知」，
 * 避免重复发布。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class QzonePoster {

    private final QQMessageSender sender;
    private final ObjectMapper mapper = new ObjectMapper();

    private static final long ACTION_TIMEOUT_MS = 8_000L;

    public boolean post(String content) {
        return post(content, null);
    }

    public boolean post(String content, byte[] image) {
        if (content == null || content.isBlank()) {
            return false;
        }
        try {
            ObjectNode params = mapper.createObjectNode();
            params.put("content", content);
            params.put("ugc_right", 1);
            if (image != null && image.length > 0) {

                com.fasterxml.jackson.databind.node.ArrayNode images = params.putArray("images");
                images.add("base64://" + java.util.Base64.getEncoder().encodeToString(image));
            }
            ObjectNode resp = sender.callAction("send_qzone_msg", params, ACTION_TIMEOUT_MS).join();
            int retcode = resp == null ? -1 : resp.path("retcode").asInt(-1);
            if (retcode == 0) {
                log.info("说说已发表{} tid={} content={}",
                        image != null ? "（带图 " + image.length / 1024 + "KB）" : "",
                        resp.path("data").path("tid").asText(""), content);
                return true;
            }
            log.warn("说说发表失败 retcode={} resp={}", retcode, resp);
            return false;
        } catch (Exception e) {
            log.warn("说说发表异常（静默降级）: {}", e.getMessage());
            return false;
        }
    }
}
