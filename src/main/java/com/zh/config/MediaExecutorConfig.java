package com.zh.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 媒体类外呼统一线程池（P0 基础设施，PLAN §0.2 / §0.4）
 * <p>
 * TTS 合成 / 图片下载统一跑在 mediaExecutor（固定 2 线程），
 * 与 MessageHandler 的 4 线程消息处理池隔离，媒体慢请求不拖垮聊天主流程。
 */
@Configuration
public class MediaExecutorConfig {

    /**
     * 媒体类外呼统一线程池。
     * <p>
     * 2026-11-06 收敛为<b>单线程</b>：ComfyUI 生图与 GPT-SoVITS 推理同挤 6G 显存，
     * 并行会触发 ComfyUI native access violation（实锤一次）。单线程后语音/生图/搜图
     * 全局排队——语音秒级、生图分钟级，排队延迟可接受，换显存不叠加。
     */
    @Bean(name = "mediaExecutor", destroyMethod = "shutdown")
    public ExecutorService mediaExecutor() {
        AtomicInteger seq = new AtomicInteger(0);
        return Executors.newFixedThreadPool(1, r -> {
            Thread t = new Thread(r, "media-task-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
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
