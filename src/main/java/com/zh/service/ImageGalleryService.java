package com.zh.service;

import com.zh.config.QQBotProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.File;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 生图画廊：实时生图成功后落盘 imageDir/generated/yyyyMMdd/xxx.jpg，
 * WebUI 枚举 + 安全读取。落盘失败只记日志，绝不影响发图主流程（降级铁律）。
 */
@Slf4j
@Service
public class ImageGalleryService {

    /** 日期目录名：8 位数字 */
    private static final Pattern DATE_DIR = Pattern.compile("\\d{8}");
    /** 文件名白名单：字母数字下划线连字符 + 图片扩展名（防路径穿越） */
    private static final Pattern FILE_NAME = Pattern.compile("[A-Za-z0-9_-]{1,64}\\.(jpg|jpeg|png)", Pattern.CASE_INSENSITIVE);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final QQBotProperties bot;

    public ImageGalleryService(QQBotProperties bot) {
        this.bot = bot;
    }

    /**
     * 生成图落盘（新图入口都走这里）；失败静默。
     * @return 落盘文件的绝对路径（供 napcatFileProtocol 走 file:// 发送）；失败/入参为空返回 null
     */
    public String saveGenerated(byte[] image) {
        if (image == null || image.length == 0) return null;
        try {
            File dir = new File(bot.getImageDir(), "generated" + File.separator + LocalDate.now().format(DAY));
            if (!dir.exists() && !dir.mkdirs()) {
                log.warn("🖼️ 画廊目录创建失败: {}", dir);
                return null;
            }
            String name = "gen_" + System.currentTimeMillis() + ".jpg";
            File out = new File(dir, name);
            java.nio.file.Files.write(out.toPath(), image);
            return out.getAbsolutePath();
        } catch (Exception e) {
            log.warn("🖼️ 生成图落盘失败（忽略，不影响发送）: {}", e.getMessage());
            return null;
        }
    }

    /** 最近生成的图片列表（新→旧），元素为 dateDir/name（相对 generated/ 的路径），限量 */
    public List<String> listRecent(int limit) {
        List<String> out = new ArrayList<>();
        try {
            File root = new File(bot.getImageDir(), "generated");
            File[] days = root.listFiles(File::isDirectory);
            if (days == null) return out;
            Arrays.sort(days, Comparator.comparing(File::getName).reversed());
            for (File day : days) {
                if (!DATE_DIR.matcher(day.getName()).matches()) continue;
                File[] files = day.listFiles(f -> FILE_NAME.matcher(f.getName()).matches());
                if (files == null) continue;
                Arrays.sort(files, Comparator.comparing(File::getName).reversed());
                for (File f : files) {
                    out.add(day.getName() + "/" + f.getName());
                    if (out.size() >= limit) return out;
                }
            }
        } catch (Exception e) {
            log.warn("🖼️ 画廊枚举失败: {}", e.getMessage());
        }
        return out;
    }

    /** 白名单校验（纯函数，单测覆盖）：dateDir/name 合法返回 true，非法/穿越一律 false */
    static boolean isValidRelative(String relative) {
        if (relative == null) return false;
        int slash = relative.indexOf('/');
        if (slash <= 0 || slash == relative.length() - 1 || relative.indexOf('/') != relative.lastIndexOf('/')) return false;
        String date = relative.substring(0, slash);
        String name = relative.substring(slash + 1);
        return DATE_DIR.matcher(date).matches() && FILE_NAME.matcher(name).matches();
    }

    /** 安全解析 dateDir/name → 文件；白名单外的路径一律拒绝（防 ../ 穿越） */
    public File resolve(String relative) {
        if (!isValidRelative(relative)) return null;
        int slash = relative.indexOf('/');
        String date = relative.substring(0, slash);
        String name = relative.substring(slash + 1);
        File f = new File(new File(bot.getImageDir(), "generated" + File.separator + date), name);
        try {
            if (!f.getCanonicalPath().startsWith(new File(bot.getImageDir(), "generated").getCanonicalPath())) return null;
        } catch (Exception e) {
            return null;
        }
        return f.isFile() ? f : null;
    }
}
