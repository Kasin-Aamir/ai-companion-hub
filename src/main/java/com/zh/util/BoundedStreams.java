package com.zh.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * 有界读取工具（2026-12-02）。
 * <p>
 * 背景：图片下载路径原来一律 {@code response.body().bytes()} 读全量，再判断「是否超过 5MB」。
 * 判断发生在<b>读完之</b>后，一张几百 MB 的异常/恶意图片会先整体进堆再被丢弃——
 * 等于给了外部一个 OOM 入口。这里改成边读边计数，超限立即放弃，不再继续占内存。
 * <p>
 * 纯静态工具类，不注册为 Spring Bean。
 */
public final class BoundedStreams {

    private static final int CHUNK = 8 * 1024;

    private BoundedStreams() {
    }

    /**
     * 最多读取 {@code maxBytes} 字节。
     *
     * @param in       输入流（调用方负责关闭）
     * @param maxBytes 上限
     * @return 读到的字节；<b>超过上限返回 null</b>（已读部分直接丢弃，不会继续读剩余内容）
     */
    public static byte[] readAtMost(InputStream in, long maxBytes) throws IOException {
        if (in == null) {
            return null;
        }
        long limit = Math.max(0, maxBytes);
        ByteArrayOutputStream out = new ByteArrayOutputStream(16 * 1024);
        byte[] buf = new byte[CHUNK];
        long total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > limit) {
                return null; // 超限：直接放弃，不把剩余内容读进内存
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}
