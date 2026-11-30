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
 * 敏感词过滤。
 *
 * <p>词表从资源文件加载并以内置词兜底，是为了在词表缺失时仍有一层基本防护；
 * 匹配前统一做归一化，减少变体写法绕过。
 */
@Slf4j
public final class SensitiveWordFilter {

    private static final Set<String> FALLBACK_WORDS = Set.of(
            "法轮功", "儿童色情", "枪支买卖", "冰毒", "约炮", "强奸", "傻逼", "草泥马");

    private static final Set<String> WORDS = loadWords();

    private SensitiveWordFilter() {
    }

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

    public static String normalize(String raw) {
        return raw == null ? "" : raw.toLowerCase().replaceAll("\\s+", "");
    }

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

    public static int size() {
        return WORDS.size();
    }

    static List<String> snapshotWords() {
        return new ArrayList<>(WORDS);
    }
}
