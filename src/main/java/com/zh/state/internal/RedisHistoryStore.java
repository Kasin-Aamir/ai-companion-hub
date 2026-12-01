package com.zh.state.internal;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zh.state.HistoryStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 对话历史 Redis 实现（解耦方案 S2，逻辑自 AIService / PromptAssembler 平移，行为零变化）。
 */
@Slf4j
@Service
public class RedisHistoryStore implements HistoryStore {

    private static final String KEY_PREFIX = "chat:history:";
    private static final TypeReference<List<Map<String, String>>> TYPE =
            new TypeReference<>() {
            };

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper = new ObjectMapper();

    /**
     * 会话级写锁（2026-12-02）：所有写方法都是「读全量 → 改 → 覆盖写」，
     * 同一 session 并发写（用户连发两条 / 提醒 append 撞上主链路 save）会互相覆盖，
     * 直接丢一轮对话。这里按 key 哈希分 64 段串行化，段数固定不随用户增长。
     */
    private static final Object[] SESSION_LOCKS = new Object[64];

    static {
        for (int i = 0; i < SESSION_LOCKS.length; i++) {
            SESSION_LOCKS[i] = new Object();
        }
    }

    private Object lockOf(String sessionKey) {
        return SESSION_LOCKS[Math.floorMod(String.valueOf(sessionKey).hashCode(), SESSION_LOCKS.length)];
    }

    public RedisHistoryStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public String key(String sessionKey) {
        return KEY_PREFIX + sessionKey;
    }

    @Override
    public List<Map<String, String>> read(String sessionKey) {
        try {
            String cached = redis.opsForValue().get(key(sessionKey));
            if (cached == null || cached.isBlank()) {
                return new ArrayList<>();
            }
            return mapper.readValue(cached, TYPE);
        } catch (Exception e) {
            log.warn("读取对话历史失败 session={}: {}", sessionKey, e.getMessage());
            return new ArrayList<>();
        }
    }

    @Override
    public void save(String sessionKey, List<Map<String, String>> messages) {
        synchronized (lockOf(sessionKey)) {
            try {
                redis.opsForValue().set(key(sessionKey), mapper.writeValueAsString(messages), TTL_DAYS, TimeUnit.DAYS);
            } catch (Exception e) {
                log.error("写对话历史失败 session={}: {}", sessionKey, e.getMessage());
            }
        }
    }

    @Override
    public void trimToCapacity(List<Map<String, String>> messages) {
        while (messages.size() > CAPACITY) {
            messages.remove(0);
        }
        if (!messages.isEmpty() && !"system".equals(messages.get(0).get("role"))) {
            Map<String, String> system = null;
            for (Map<String, String> m : messages) {
                if ("system".equals(m.get("role"))) {
                    system = m;
                    break;
                }
            }
            if (system != null) {
                messages.remove(system);
                messages.add(0, system);
            }
        }
    }

    @Override
    public boolean appendAssistant(String sessionKey, String content) {
        synchronized (lockOf(sessionKey)) {
            try {
                List<Map<String, String>> history = read(sessionKey);
                if (history.isEmpty()) {
                    return false; // 原语义：主动消息只在已有历史时追加
                }
                history.add(Map.of("role", "assistant", "content", content));
                trimToCapacity(history);
                save(sessionKey, history);
                return true;
            } catch (Exception e) {
                log.warn("追加 assistant 历史失败 session={}: {}", sessionKey, e.getMessage());
                return false;
            }
        }
    }

    @Override
    public boolean overwriteLastAssistant(String sessionKey, String newContent) {
        synchronized (lockOf(sessionKey)) {
            try {
                List<Map<String, String>> history = read(sessionKey);
                if (history.isEmpty()) {
                    return false;
                }
                history.remove(history.size() - 1);
                history.add(Map.of("role", "assistant", "content", newContent));
                save(sessionKey, history);
                return true;
            } catch (Exception e) {
                log.error("❌ 篡改记忆失败 session={}: {}", sessionKey, e.getMessage());
                return false;
            }
        }
    }

    @Override
    public boolean markLastAssistantAsVoice(String sessionKey) {
        if (sessionKey == null || sessionKey.isBlank()) {
            return false;
        }
        synchronized (lockOf(sessionKey)) {
            try {
                List<Map<String, String>> history = read(sessionKey);
                for (int i = history.size() - 1; i >= 0; i--) {
                    Map<String, String> msg = history.get(i);
                    if (!"assistant".equals(msg.get("role"))) {
                        continue;
                    }
                    String content = msg.get("content");
                    if (content == null) {
                        content = "";
                    }
                    if (content.startsWith(VOICE_HISTORY_MARK)) {
                        return false; // 已标记过（幂等）
                    }
                    // 反序列化出来的 Map 是可变 LinkedHashMap，但统一用新 Map 替换更稳妥
                    history.set(i, Map.of("role", "assistant", "content", VOICE_HISTORY_MARK + content));
                    save(sessionKey, history);
                    log.info("🎙️ 已标记本轮 assistant 回复为语音 session={}", sessionKey);
                    return true;
                }
                return false;
            } catch (Exception e) {
                log.warn("🎙️ 语音历史标记失败（不影响发送）: {}", e.getMessage());
                return false;
            }
        }
    }

    @Override
    public boolean removeLastAssistantIfMatches(String sessionKey, String content) {
        if (sessionKey == null || sessionKey.isBlank() || content == null) {
            return false;
        }
        synchronized (lockOf(sessionKey)) {
            try {
                List<Map<String, String>> history = read(sessionKey);
                if (history.isEmpty()) {
                    return false;
                }
                Map<String, String> last = history.get(history.size() - 1);
                if (!"assistant".equals(last.get("role"))) {
                    return false;
                }
                String text = last.get("content");
                // 主动消息写入历史的是 cleanText（保留 |），sendWithRetry 会把 | 换成逗号，两种形态都认
                if (text == null || !(text.equals(content) || text.equals(content.replace("|", "，")))) {
                    return false;
                }
                history.remove(history.size() - 1);
                save(sessionKey, history);
                log.info("🧹 主动消息未送达，已回滚历史 session={} content={}", sessionKey, content);
                return true;
            } catch (Exception e) {
                log.warn("🧹 回滚历史失败（不影响主流程） session={}: {}", sessionKey, e.getMessage());
                return false;
            }
        }
    }

    @Override
    public boolean overwriteLastAssistantIfMatches(String sessionKey, String expected, String newContent) {
        if (sessionKey == null || sessionKey.isBlank() || expected == null) {
            return false;
        }
        synchronized (lockOf(sessionKey)) {
            try {
                List<Map<String, String>> history = read(sessionKey);
                if (history.isEmpty()) {
                    return false;
                }
                int last = history.size() - 1;
                Map<String, String> msg = history.get(last);
                if (!"assistant".equals(msg.get("role"))) {
                    return false;
                }
                String content = msg.get("content");
                if (content == null || !(content.equals(expected) || content.equals(expected.replace("|", "，")))) {
                    return false;
                }
                history.set(last, Map.of("role", "assistant", "content", newContent));
                save(sessionKey, history);
                return true;
            } catch (Exception e) {
                log.warn("部分送达回写失败 session={}: {}", sessionKey, e.getMessage());
                return false;
            }
        }
    }

    @Override
    public List<Map<String, String>> readRecent(String sessionKey, int maxTurns, int itemMax) {
        try {
            List<Map<String, String>> all = read(sessionKey);
            // 2026-12-02 修复（真 Bug）：原实现从 index 0 正向遍历取 maxTurns 条。
            // CAPACITY=40 / RECENT_TURNS=20 时，历史一旦超过 20 条，返回的就是**最旧**的 20 条，
            // 最近几轮对话永远进不了 Prompt（表现为「刚说过的话她就忘」）。
            // 改为跳过 system 后从尾部倒取，再反转回时间正序。
            List<Map<String, String>> picked = new ArrayList<>(Math.min(maxTurns, all.size()));
            for (int i = all.size() - 1; i >= 0 && picked.size() < maxTurns; i--) {
                Map<String, String> msg = all.get(i);
                if (msg == null || "system".equals(msg.get("role"))) {
                    continue; // 旧 system 已被新 system 取代，跳过防重复
                }
                String content = msg.get("content");
                if (content != null && content.length() > itemMax) {
                    content = content.substring(0, itemMax) + "…";
                }
                // 用 LinkedHashMap 而非 Map.of：Map.of 不接受 null 值，content 为 null 时会 NPE
                Map<String, String> out = new java.util.LinkedHashMap<>(2);
                out.put("role", msg.get("role"));
                out.put("content", content);
                picked.add(out);
            }
            java.util.Collections.reverse(picked); // 倒取后恢复时间正序
            return picked;
        } catch (Exception e) {
            log.warn("读取最近历史失败 session={}: {}", sessionKey, e.getMessage());
            return List.of();
        }
    }
}
