package com.zh.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 博客留言敏感词过滤器（纯逻辑，单测 {@code SensitiveWordFilterTest}）。
 * <p>
 * 词库：classpath {@code sensitive-words.txt}（一行一词，# 注释行），启动时加载一次；
 * 文件缺失时兜底内置极小默认表（防打包遗漏导致裸奔）。
 * 匹配：文本归一化（小写 + 去所有空白，防"傻 逼"拆字绕过）后 contains 匹配。
 * 词库为 springless 静态可用：{@link #check(String)} 命中返回命中的词，干净返回 null。
 */
@Slf4j
public final class SensitiveWordFilter {

    private static final Set<String> FALLBACK_WORDS = Set.of(
            "法轮功", "儿童色情", "枪支买卖", "冰毒", "约炮", "强奸", "傻逼", "草泥马");

    private static final Set<String> WORDS = loadWords();

    private SensitiveWordFilter() {
    }

    /** 词库加载：classpath 文件优先，异常兜默认表；只启动加载一次 */
    private static Set<String> loadWords() {
        Set<String> out = ConcurrentHashMap.newKeySet();
        try (InputStream in = new ClassPathResource("sensitive-words.txt").getInputStream();
             BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String w = line.trim();
                if (!w.isEmpty() && !w.startsWith("#")) {
                    out.add(normalize(w));
                }
            }
            if (out.isEmpty()) {
                log.warn("[blog-comment] sensitive-words.txt 为空，兜底默认词表");
                out.addAll(FALLBACK_WORDS);
            }
        } catch (IOException e) {
            log.warn("[blog-comment] 敏感词库加载失败，兜底默认词表: {}", e.getMessage());
            out.addAll(FALLBACK_WORDS);
        }
        return out;
    }

    /** 文本归一化：小写 + 去全部空白（防拆字/大小写绕过） */
    public static String normalize(String raw) {
        return raw == null ? "" : raw.toLowerCase().replaceAll("\\s+", "");
    }

    /**
     * 内容安检：命中敏感词返回命中的词（不回传原文给前端），干净返回 null。
     * 拆字绕过在归一化后天然失效。
     */
    public static String check(String content) {
        String n = normalize(content);
        if (n.isEmpty()) {
            return null;
        }
        for (String w : WORDS) {
            if (!w.isEmpty() && n.contains(w)) {
                return w;
            }
        }
        return null;
    }

    /** 词库规模（排查用） */
    public static int size() {
        return WORDS.size();
    }

    /** 供测试注入临时词表（生产勿用） */
    static List<String> snapshotWords() {
        return new ArrayList<>(WORDS);
    }
}
