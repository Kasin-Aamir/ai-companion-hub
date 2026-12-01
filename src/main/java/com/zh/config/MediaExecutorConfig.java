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
 * 媒体任务线程池。
 *
 * <p>使用有界队列并命名线程，是为了在突发流量下快速失败而不是无限堆积，
 * 同时也便于日志定位。
 */
@Slf4j
@Configuration
public class MediaExecutorConfig {

    private static final int MEDIA_QUEUE_CAPACITY = 64;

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

                (r, pool) -> log.warn("媒体任务队列已满（上限 {}），丢弃一次 TTS/生图任务",
                        MEDIA_QUEUE_CAPACITY));
    }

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
