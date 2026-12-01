package com.zh.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 媒体类外呼统一线程池（P0 基础设施，PLAN §0.2 / §0.4）
 * <p>
 * TTS 合成 / 图片下载统一跑在 mediaExecutor（<b>单线程</b>），
 * 与 MessageHandler 的 4 线程消息处理池隔离，媒体慢请求不拖垮聊天主流程。
 */
@Slf4j
@Configuration
public class MediaExecutorConfig {

    /**
     * 媒体任务排队上限（2026-12-02）：原来是无界队列，ComfyUI 卡住（单张最长 150s）时
     * 生图请求会无限堆积；有界之后按「显式丢弃 + 日志」降级，不会把堆撑爆。
     */
    private static final int MEDIA_QUEUE_CAPACITY = 64;

    /**
     * 媒体类外呼统一线程池。
     * <p>
     * 2026-11-06 收敛为<b>单线程</b>：ComfyUI 生图与 GPT-SoVITS 推理同挤 6G 显存，
     * 并行会触发 ComfyUI native access violation（实锤一次）。单线程后语音/生图/搜图
     * 全局排队——语音秒级、生图分钟级，排队延迟可接受，换显存不叠加。
     * <p>
     * ⚠️ 这不是「配少了」，是显存约束下的刻意串行，别为了吞吐把它改成多线程。
     * 2026-12-02 只补了有界队列 + 拒绝时显式丢弃，避免卡死时任务无限堆积。
     */
    @Bean(name = "mediaExecutor", destroyMethod = "shutdown")
    public ExecutorService mediaExecutor() {
        AtomicInteger seq = new AtomicInteger(0);
        return new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(MEDIA_QUEUE_CAPACITY),
                r -> {
                    Thread t = new Thread(r, "media-task-" + seq.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                },
                // 队列满：丢弃本次媒体任务并留痕（调用方本来就按「失败降级」设计，不会因此卡住）
                (r, pool) -> log.warn("🚦 媒体任务队列已满（上限 {}），丢弃一次 TTS/生图任务",
                        MEDIA_QUEUE_CAPACITY));
    }

    /**
     * 通用异步 IO 池（2026-11-05 加固）：MySQL 落库 / 记忆强化等后台 IO 统一走这里，
     * 不再默认占用 ForkJoinPool.commonPool（commonPool 被占满会拖垮全 JVM 的 parallel 流与 CompletableFuture）。
     */
    @Bean(name = "ioExecutor", destroyMethod = "shutdown")
    public ExecutorService ioExecutor() {
        AtomicInteger seq = new AtomicInteger(0);
        return Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "bot-io-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }
}
