package com.zh.image;

import com.zh.config.QQBotProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.File;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;

/**
 * 图像生成服务的拉起与冷却。
 *
 * <p>首次请求前按需启动服务并加冷却窗口，是为了避免并发请求同时触发多次拉起，
 * 把机器压垮。
 */
@Slf4j
@Component
public class ComfyuiSupervisor {

    private final QQBotProperties bot;
    private volatile long lastStartAt = 0;

    private static final long COOLDOWN_MS = 120_000;

    public ComfyuiSupervisor(QQBotProperties bot) {
        this.bot = bot;
    }

    public boolean isAlive() {
        int port = port();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host(), port), 500);
        } catch (Exception e) {
            return false;
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) URI.create(base() + "/queue").toURL().openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(800);
            conn.setReadTimeout(1500);
            conn.setUseCaches(false);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                log.warn("ComfyUI 端口活着但 /queue 返回 HTTP {}（判定卡死，触发自愈）", code);
                return false;
            }
            return true;
        } catch (Exception e) {
            log.warn("ComfyUI 端口活着但 /queue 无响应: {}（判定卡死，触发自愈）",
                    e.getClass().getSimpleName());
            return false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    public boolean ensureRunning() {
        if (!bot.isComfyuiAutostart() || bot.getComfyuiDir() == null || bot.getComfyuiDir().isBlank()) {
            return false;
        }
        if (isAlive()) {
            return true;
        }
        long now = System.currentTimeMillis();
        if (now - lastStartAt < COOLDOWN_MS) {
            return false;
        }
        synchronized (this) {
            if (System.currentTimeMillis() - lastStartAt < COOLDOWN_MS) {
                return false;
            }
            lastStartAt = System.currentTimeMillis();
        }
        try {
            File workdir = new File(bot.getComfyuiDir());
            if (!workdir.isDirectory()) {
                log.warn("ComfyUI 自愈目录无效: {}（检查 bot-config comfyuiDir）", workdir);
                return false;
            }
            int port = port();
            String cmd = "..\\python\\python.exe main.py --disable-dynamic-vram --lowvram --port " + port
                    + " --cache-none >> comfyui_api.log 2>&1";
            ProcessBuilder pb = new ProcessBuilder("cmd", "/c", cmd);
            pb.directory(workdir);
            pb.start();
            log.warn("ComfyUI 无响应，已自动拉起（端口 {}，约 1~2 分钟后恢复生图）", port);
            return true;
        } catch (Exception e) {
            log.warn("ComfyUI 自动拉起失败: {}", e.getMessage());
            return false;
        }
    }

    private int port() {
        URI uri = URI.create(base());
        return uri.getPort() > 0 ? uri.getPort() : 8188;
    }

    private String host() {
        String h = URI.create(base()).getHost();
        return (h == null || h.isBlank()) ? "127.0.0.1" : h;
    }

    private String base() {
        String u = bot.getComfyuiUrl() == null ? "" : bot.getComfyuiUrl().trim();
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }
}
