package com.zh.image;

import com.zh.config.QQBotProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 【lite 桩】生图客户端阉割版（分层构建，PLAN 部署 §产品矩阵）。
 * <p>
 * lite 档不出售本地 ComfyUI 生图能力（幽幽 LoRA / 工作流 / 提示词均为商业资产，
 * 只存在于 full 构建的 {@code src/main/java}）。此桩保持与 full 版完全相同的
 * 构造器与方法签名，任何调用一律返回 {@code null}，调用方按既有降级路径回退
 * 库存表情图（铁律①：降级是死命令）。用户即使把 imageGenEnabled 开到 true
 * 也不会有任何生图请求发出。
 */
@Slf4j
@Service
public class ImageGenClient {

    public ImageGenClient(QQBotProperties bot) {
        // 与 full 版构造器签名一致；bot 参数仅用于装配兼容
    }

    /**
     * 与 full 版签名一致：模板名 + 完整正向提示词。
     *
     * @return 恒为 {@code null}（lite 版无生图能力，走库存图降级）
     */
    public byte[] generate(String templateName, String posPrompt) {
        log.debug("🎨 lite 版无生图能力，已跳过: {}", templateName);
        return null;
    }
}
