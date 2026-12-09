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
 * ComfyUI 崩溃自愈（2026-11-06）：6G 显存与 GPT-SoVITS 共卡，生图执行中偶发
 * native access violation 直接整个进程蒸发。此前只能人工发现+重启。
 * <p>
 * {@link ImageGenClient} 生图连接失败时调 {@link #ensureRunning()}：
 * 探端口 + /queue → 死了且过了冷却期就用 ProcessBuilder 按配置目录拉起
 * （{@code --disable-dynamic-vram --lowvram --cache-none}，跑完即卸模型）。本次请求照旧降级发库存图，
 * 约 1~2 分钟后下次生图恢复。
 * <p>
 * 开关/目录走 bot-config.json（comfyuiAutostart / comfyuiDir，铁律②④）；
 * 都没配 = 维持旧行为只降级不拉起。
 */
@Slf4j
@Component
public class ComfyuiSupervisor {

    private final QQBotProperties bot;
    private volatile long lastStartAt = 0;
    /** 启动冷却：ComfyUI 拉起要 1~2 分钟，期间不重复开进程 */
    private static final long COOLDOWN_MS = 120_000;

    public ComfyuiSupervisor(QQBotProperties bot) {
        this.bot = bot;
    }

    /**
     * ComfyUI 是否<b>真的可用</b>：TCP 端口 + {@code /queue} 双探针。
     * <p>
     * 2026-11-17 实测：新版内核崩在 CUDA 调用里时进程「卡而不死」——端口仍在 LISTENING、
     * 进程还在，但事件循环已停摆，{@code /queue} 永远不返回。只探端口会一直判活，
     * 自愈永不触发，生图则永久静默降级。故先做 500ms 的 TCP 快探排除「根本没起」，
     * 再要求 {@code /queue} 在 1.5s 内返回 2xx。
     */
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
                log.warn("🖼️ ComfyUI 端口活着但 /queue 返回 HTTP {}（判定卡死，触发自愈）", code);
                return false;
            }
            return true;
        } catch (Exception e) {
            log.warn("🖼️ ComfyUI 端口活着但 /queue 无响应: {}（判定卡死，触发自愈）",
                    e.getClass().getSimpleName());
            return false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /** 死了且冷却期已过就拉起；返回是否已发起启动（或本就活着） */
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
                log.warn("🖼️ ComfyUI 自愈目录无效: {}（检查 bot-config comfyuiDir）", workdir);
                return false;
            }
            int port = port();
            String cmd = "..\\python\\python.exe main.py --disable-dynamic-vram --lowvram --port " + port
                    + " --cache-none >> comfyui_api.log 2>&1";
            ProcessBuilder pb = new ProcessBuilder("cmd", "/c", cmd);
            pb.directory(workdir);
            pb.start();
            log.warn("🖼️ ComfyUI 无响应，已自动拉起（端口 {}，约 1~2 分钟后恢复生图）", port);
            return true;
        } catch (Exception e) {
            log.warn("🖼️ ComfyUI 自动拉起失败: {}", e.getMessage());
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

    /** 去掉尾部斜杠，统一拼 /queue 与解析 host/port */
    private String base() {
        String u = bot.getComfyuiUrl() == null ? "" : bot.getComfyuiUrl().trim();
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }
}
