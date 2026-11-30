package com.zh.wechat;

import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

/**
 * 微信 ID 到内部长整型的稳定映射。
 *
 * <p>与媒体侧同理：内部状态按 long 键存储，字符串 ID 需要可复现的转换。
 */
public final class WeChatIds {

    private WeChatIds() {
    }

    public static long toLong(String wxid) {
        if (wxid == null || wxid.isBlank()) {
            return 0L;
        }
        CRC32 crc = new CRC32();
        crc.update(wxid.trim().getBytes(StandardCharsets.UTF_8));
        return crc.getValue();
    }
}
