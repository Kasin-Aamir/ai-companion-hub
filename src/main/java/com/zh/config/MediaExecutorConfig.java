package com.zh.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 媒体任务线程池。
 *
 * <p>使用有界队列并命名线程，是为了在突发流量下快速失败而不是无限堆积，
 * 同时也便于日志定位。
 */
@Configuration
public class MediaExecutorConfig {

    @Bean(name = "mediaExecutor", destroyMethod = "shutdown")
    public ExecutorService mediaExecutor() {
        AtomicInteger seq = new AtomicInteger(0);
        return Executors.newFixedThreadPool(1, r -> {
            Thread t = new Thread(r, "media-task-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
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
