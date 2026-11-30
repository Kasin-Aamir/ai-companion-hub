package com.zh.media;

import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

/**
 * 外部平台 ID 到内部长整型的映射。
 *
 * <p>用 CRC32 做稳定映射，是因为内部状态按 long 型用户键存储，
 * 而平台侧是字符串 ID，需要可复现的转换且不引入额外查询。
 */
public final class MediaIds {

    private MediaIds() {
    }

    public static long toLong(String douyinId) {
        if (douyinId == null || douyinId.isBlank()) {
            return 0L;
        }
        CRC32 crc = new CRC32();
        crc.update(douyinId.trim().getBytes(StandardCharsets.UTF_8));
        return crc.getValue();
    }
}
