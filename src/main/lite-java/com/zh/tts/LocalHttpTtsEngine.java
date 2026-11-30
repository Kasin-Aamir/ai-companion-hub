package com.zh.tts;

import com.zh.config.QQBotProperties;
import com.zh.config.TtsProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 【lite 桩】本地 TTS 引擎阉割版（分层构建，PLAN 部署 §产品矩阵）。
 * <p>
 * 本地 GPT-SoVITS 引擎的接入参数（参考音频、prompt_text、音色路由）是
 * 幽幽音色的商业资产，只存在于 full 构建。此桩保持与 full 版相同的构造器
 * 与 {@link TtsEngine} 契约（永不抛异常），任何合成请求返回 {@code null}，
 * 由 {@code TtsService} 统一降级发纯文本。用户即使把 ttsMode 切到 local
 * 也不会向任何地址发起请求。
 */
@Slf4j
@Component
public class LocalHttpTtsEngine implements TtsEngine {

    public LocalHttpTtsEngine(TtsProperties tts, QQBotProperties bot) {
        // 与 full 版构造器签名一致；参数仅用于装配兼容
    }

    /**
     * @return 恒为 {@code null}（lite 版无本地音色能力，走纯文本降级）
     */
    @Override
    public String synthesize(TtsRequest request) {
        log.debug("🎙️ lite 版无本地音色能力，已跳过合成");
        return null;
    }
}
