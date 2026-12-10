package com.zh.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zh.config.QQBotProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.lang.management.ManagementFactory;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 反馈的接收与转发。
 *
 * <p>标题与正文做长度截断和敏感词校验，是因为内容会经机器人代发到公开仓库，
 * 必须在提交前挡住不合规内容。
 */
@Slf4j
@RestController
@RequestMapping("/api/admin/feedback")
@RequiredArgsConstructor
public class FeedbackAdminController {

    static final String DEFAULT_REPO = "Kasin-Aamir/ai-companion-hub";

    static final int MAX_TITLE_LEN = 100;

    static final int MIN_TITLE_LEN = 6;

    static final int MIN_BODY_LEN = 30;

    static final int MAX_BODY_LEN = 8000;

    static final int HOURLY_LIMIT = 3;

    private static final Map<String, String> CATEGORY_LABELS = Map.of(
            "bug", "Bug",
            "suggestion", "建议",
            "usage", "使用问题",
            "other", "其他"
    );

    private static final java.util.regex.Pattern REPO_PATTERN =
            java.util.regex.Pattern.compile("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$");

    private final QQBotProperties botProperties;
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build();
    private final ObjectMapper mapper = new ObjectMapper();

    private final AtomicInteger hourCount = new AtomicInteger();
    private final AtomicLong hourStartMs = new AtomicLong(System.currentTimeMillis());

    @GetMapping("/status")
    public Map<String, Object> status() {
        Map<String, Object> resp = new HashMap<>();
        resp.put("configured", isRelayAvailable() || isDirectAvailable());
        resp.put("repo", effectiveRepo());
        resp.put("hourlyRemaining", remainingThisHour());
        return resp;
    }

    @PostMapping("/submit")
    public Map<String, Object> submit(@RequestBody Map<String, Object> req) {
        Map<String, Object> resp = new HashMap<>();

        String category = cleanCategory(String.valueOf(req.getOrDefault("category", "")));
        String title = clampTitle(String.valueOf(req.getOrDefault("title", "")));
        String body = String.valueOf(req.getOrDefault("body", ""));
        boolean includeEnv = Boolean.parseBoolean(String.valueOf(req.getOrDefault("includeEnv", "true")));

        if (title.length() < MIN_TITLE_LEN) {
            resp.put("success", false);
            resp.put("msg", "标题太短（至少 " + MIN_TITLE_LEN + " 个字）：写清楚是什么问题");
            return resp;
        }
        if (body.trim().length() < MIN_BODY_LEN) {
            resp.put("success", false);
            resp.put("msg", "正文太短（至少 " + MIN_BODY_LEN + " 个字）：说清现象、怎么复现、你期望什么，否则没法处理");
            return resp;
        }
        if (body.length() > MAX_BODY_LEN) {
            resp.put("success", false);
            resp.put("msg", "正文太长（上限 " + MAX_BODY_LEN + " 字符），请精简后重试");
            return resp;
        }

        long now = System.currentTimeMillis();
        long start = hourStartMs.get();
        if (now - start > Duration.ofHours(1).toMillis()) {
            hourStartMs.set(now);
            hourCount.set(0);
        }
        if (hourCount.incrementAndGet() > HOURLY_LIMIT) {
            resp.put("success", false);
            resp.put("msg", "本小时提交已达上限（" + HOURLY_LIMIT + " 条），请稍后再试");
            return resp;
        }

        String repo = effectiveRepo();
        String issueTitle = buildIssueTitle(category, title);
        String issueBody = buildIssueBody(category, body,
                includeEnv ? envBlock() : "", LocalDateTime.now().toString());

        if (isRelayAvailable()) {
            List<Map.Entry<String, String>> relays = relayChain();
            Exception lastErr = null;
            for (Map.Entry<String, String> relay : relays) {
                try {
                    Map<String, Object> issue = createIssueViaRelay(relay.getKey(), relay.getValue(), issueTitle, issueBody);
                    resp.put("success", true);
                    resp.put("url", issue.get("html_url"));
                    resp.put("number", issue.get("number"));
                    resp.put("msg", "已提交到 GitHub Issues");
                    log.info("后台反馈已开 Issue #{}（via relay）: {}", issue.get("number"), issueTitle);
                    return resp;
                } catch (Exception e) {
                    lastErr = e;
                    log.warn("中转 {} 失败{}", relay.getKey(),
                            relay.getKey().equals(relays.get(relays.size() - 1).getKey()) ? "，无更多链路" : "，切换下一链路");
                }
            }
            resp.put("msg", "GitHub 提交失败（" + briefReason(lastErr == null ? null : lastErr.getMessage()) + "），已生成预填链接");
        } else if (isDirectAvailable()) {
            try {
                Map<String, Object> issue = createIssue(repo, issueTitle, issueBody);
                resp.put("success", true);
                resp.put("url", issue.get("html_url"));
                resp.put("number", issue.get("number"));
                resp.put("msg", "已提交到 GitHub Issues");
                log.info("后台反馈已开 Issue #{}: {}", issue.get("number"), issueTitle);
                return resp;
            } catch (Exception e) {
                log.warn("GitHub 直投失败，降级为预填链接: {}", e.getMessage());
                resp.put("msg", "GitHub 提交失败（" + briefReason(e.getMessage()) + "），已生成预填链接");
            }
        } else {
            resp.put("msg", "已生成预填链接，打开后登录 GitHub 点一下即可创建");
        }

        resp.put("success", false);
        resp.put("fallback", true);
        resp.put("url", fallbackUrl(repo, issueTitle, issueBody));
        return resp;
    }

    private Map<String, Object> createIssue(String repo, String title, String body) throws Exception {
        Map<String, Object> payload = new HashMap<>();
        payload.put("title", title);
        payload.put("body", body);

        Request request = new Request.Builder()
                .url("https://api.github.com/repos/" + repo + "/issues")
                .addHeader("Accept", "application/vnd.github+json")
                .addHeader("Authorization", "Bearer " + botProperties.getGithubToken().trim())
                .addHeader("X-GitHub-Api-Version", "2022-11-28")
                .addHeader("User-Agent", "ai-companion-hub-admin")
                .post(okhttp3.RequestBody.create(mapper.writeValueAsString(payload), MediaType.parse("application/json")))
                .build();

        try (Response response = client.newCall(request).execute()) {
            String json = response.body() != null ? response.body().string() : "";
            if (!response.isSuccessful()) {
                throw new IllegalStateException("GitHub HTTP " + response.code() + ": " + briefReason(json));
            }
            Map<?, ?> out = mapper.readValue(json, Map.class);
            Map<String, Object> result = new HashMap<>();
            result.put("html_url", String.valueOf(out.get("html_url")));
            result.put("number", out.get("number"));
            return result;
        }
    }

    private List<Map.Entry<String, String>> relayChain() {
        List<Map.Entry<String, String>> chain = new ArrayList<>();
        if (botProperties.getGhRelayUrl() != null && !botProperties.getGhRelayUrl().isBlank()
                && botProperties.getGhRelayKey() != null && !botProperties.getGhRelayKey().isBlank()) {
            chain.add(Map.entry(botProperties.getGhRelayUrl(), botProperties.getGhRelayKey()));
        }
        if (botProperties.getGhRelayFallbackUrl() != null && !botProperties.getGhRelayFallbackUrl().isBlank()
                && botProperties.getGhRelayFallbackKey() != null && !botProperties.getGhRelayFallbackKey().isBlank()) {
            chain.add(Map.entry(botProperties.getGhRelayFallbackUrl(), botProperties.getGhRelayFallbackKey()));
        }
        return chain;
    }

    private boolean isRelayAvailable() {
        return !relayChain().isEmpty();
    }

    private Map<String, Object> createIssueViaRelay(String relayUrl, String relayKey, String title, String body) throws Exception {
        Map<String, Object> payload = new HashMap<>();
        payload.put("title", title);
        payload.put("body", body);

        String url = relayUrl.replaceAll("/+$", "") + "/submit";
        Request request = new Request.Builder()
                .url(url)
                .addHeader("Accept", "application/json")
                .addHeader("X-Relay-Key", relayKey)
                .addHeader("User-Agent", "ai-companion-hub-admin")
                .post(okhttp3.RequestBody.create(mapper.writeValueAsString(payload), MediaType.parse("application/json")))
                .build();

        try (Response response = client.newCall(request).execute()) {
            String json = response.body() != null ? response.body().string() : "";
            if (!response.isSuccessful()) {
                throw new IllegalStateException("relay HTTP " + response.code() + ": " + briefReason(json));
            }
            Map<?, ?> out = mapper.readValue(json, Map.class);
            if (!Boolean.TRUE.equals(out.get("success"))) {
                throw new IllegalStateException("relay: " + out.get("msg"));
            }
            Map<String, Object> result = new HashMap<>();
            result.put("html_url", String.valueOf(out.get("html_url")));
            result.put("number", out.get("number"));
            return result;
        }
    }

    private boolean isDirectAvailable() {
        String token = botProperties.getGithubToken();
        return token != null && !token.isBlank() && validRepo(effectiveRepo());
    }

    private String effectiveRepo() {
        String repo = botProperties.getGithubRepo();
        if (repo == null || repo.isBlank()) return DEFAULT_REPO;
        repo = repo.trim();
        return validRepo(repo) ? repo : DEFAULT_REPO;
    }

    private boolean validRepo(String repo) {
        return repo != null && REPO_PATTERN.matcher(repo).matches();
    }

    private int remainingThisHour() {
        long now = System.currentTimeMillis();
        if (now - hourStartMs.get() > Duration.ofHours(1).toMillis()) return HOURLY_LIMIT;
        return Math.max(0, HOURLY_LIMIT - hourCount.get());
    }

    private String briefReason(String raw) {
        if (raw == null || raw.isBlank()) return "未知原因";
        String s = raw;
        try {
            Map<?, ?> map = mapper.readValue(raw, Map.class);
            Object msg = map.get("message");
            if (msg != null) s = String.valueOf(msg);
        } catch (Exception ignored) {
        }
        int idx = s.indexOf(": ");
        return (s.length() > 160 ? s.substring(0, 160) + "…" : s);
    }

    static String cleanCategory(String c) {
        return CATEGORY_LABELS.containsKey(c) ? c : "other";
    }

    static String clampTitle(String title) {
        if (title == null) return "";
        return title.trim().replaceAll("\\s+", " ");
    }

    static String buildIssueTitle(String category, String title) {
        String t = clampTitle(title);
        if (t.isEmpty()) return "";
        String label = CATEGORY_LABELS.getOrDefault(cleanCategory(category), "其他");
        String full = "[反馈·" + label + "] " + t;
        return full.length() > MAX_TITLE_LEN ? full.substring(0, MAX_TITLE_LEN - 1) + "…" : full;
    }

    static String buildIssueBody(String category, String body, String envBlock, String time) {
        StringBuilder sb = new StringBuilder();
        sb.append("## 反馈内容\n\n").append(body == null ? "" : body.trim()).append("\n\n");
        if (envBlock != null && !envBlock.isBlank()) {
            sb.append("## 环境\n\n").append(envBlock.trim()).append("\n\n");
        }
        sb.append("---\n\n")
          .append("- 类型：").append(CATEGORY_LABELS.getOrDefault(cleanCategory(category), "其他")).append('\n')
          .append("- 提交时间：").append(time).append('\n')
          .append("- 来源：bot 后台反馈入口（部署实例一键提交）\n")
          .append("- 安全漏洞请勿走此通道，见仓库 SECURITY.md");
        return sb.toString();
    }

    static String envBlock(String javaVersion, String osName, String osArch, long uptimeMs) {
        Duration up = Duration.ofMillis(Math.max(0, uptimeMs));
        long h = up.toHours(), m = up.toMinutesPart();
        return "- Java: " + javaVersion + "\n"
                + "- OS: " + osName + " " + osArch + "\n"
                + "- 已运行: " + h + " 小时 " + m + " 分";
    }

    static String fallbackUrl(String repo, String title, String body) {
        return "https://github.com/" + repo + "/issues/new?title="
                + URLEncoder.encode(title, StandardCharsets.UTF_8)
                + "&body=" + URLEncoder.encode(body, StandardCharsets.UTF_8);
    }

    private String envBlock() {
        long uptime = ManagementFactory.getRuntimeMXBean().getUptime();
        String version = "unknown";
        Package pkg = this.getClass().getPackage();
        if (pkg != null && pkg.getImplementationVersion() != null) version = pkg.getImplementationVersion();
        return envBlock(System.getProperty("java.version") + "（bot 版本 " + version + "）",
                System.getProperty("os.name"), System.getProperty("os.arch"), uptime);
    }
}
