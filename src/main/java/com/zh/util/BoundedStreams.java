package com.zh.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * 有界读取工具。
 *
 * <p>边读边计数，是为了在响应体异常巨大时及时停止，
 * 避免先把整个流读进内存再判断大小导致 OOM。
 */
public final class BoundedStreams {

    private static final int CHUNK = 8 * 1024;

    private BoundedStreams() {
    }

    public static byte[] readAtMost(InputStream in, long maxBytes) throws IOException {
        if (in == null) {
            return null;
        }
        long limit = Math.max(0, maxBytes);
        ByteArrayOutputStream out = new ByteArrayOutputStream(16 * 1024);
        byte[] buf = new byte[CHUNK];
        long total = 0;
        int n;

        // 边读边计数：超限即停，避免异常大响应先整体进堆造成 OOM。
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > limit) {
                return null;
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}
