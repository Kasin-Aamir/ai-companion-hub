package com.zh.media;

import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

/**
 * 抖音 sec_uid/会话 id ↔ 内部数字 ID 映射（学 {@link com.zh.wechat.WeChatIds}，纯逻辑类）。
 * <p>
 * 状态层（Redis 历史/好感度/记忆/MySQL chat_log）的键都是 long，抖音 id 是字符串
 * （sec_uid，如 {@code MS4wLjABAAAA...}），用 CRC32 确定性映射成正 long：
 * 同一 id 重启后映射不变，历史/记忆天然延续；抖音身份与 QQ 身份是两个独立画像
 * （与微信渠道同约定：好感度/记忆各自成长）。
 */
public final class MediaIds {

    private MediaIds() {
    }

    /** 抖音 id → 稳定正 long（CRC32 取正段）。null/空返回 0（调用方按无效处理） */
    public static long toLong(String douyinId) {
        if (douyinId == null || douyinId.isBlank()) {
            return 0L;
        }
        CRC32 crc = new CRC32();
        crc.update(douyinId.trim().getBytes(StandardCharsets.UTF_8));
        return crc.getValue();
    }
}
