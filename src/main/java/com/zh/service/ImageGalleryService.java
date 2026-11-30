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
 * 生成图片的落盘与索引。
 *
 * <p>按日期分目录存放，是为了让画廊按天浏览时不必扫描全量文件；
 * 文件名与日期目录都做白名单校验，防止路径穿越。
 */
@Slf4j
@Service
public class ImageGalleryService {

    private static final Pattern DATE_DIR = Pattern.compile("\\d{8}");

    private static final Pattern FILE_NAME = Pattern.compile("[A-Za-z0-9_-]{1,64}\\.(jpg|jpeg|png)", Pattern.CASE_INSENSITIVE);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final QQBotProperties bot;

    public ImageGalleryService(QQBotProperties bot) {
        this.bot = bot;
    }

    public String saveGenerated(byte[] image) {
        if (image == null || image.length == 0) return null;
        try {
            File dir = new File(bot.getImageDir(), "generated" + File.separator + LocalDate.now().format(DAY));
            if (!dir.exists() && !dir.mkdirs()) {
                log.warn("画廊目录创建失败: {}", dir);
                return null;
            }
            String name = "gen_" + System.currentTimeMillis() + ".jpg";
            File out = new File(dir, name);
            java.nio.file.Files.write(out.toPath(), image);
            return out.getAbsolutePath();
        } catch (Exception e) {
            log.warn("生成图落盘失败（忽略，不影响发送）: {}", e.getMessage());
            return null;
        }
    }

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
            log.warn("画廊枚举失败: {}", e.getMessage());
        }
        return out;
    }

    static boolean isValidRelative(String relative) {
        if (relative == null) return false;
        int slash = relative.indexOf('/');
        if (slash <= 0 || slash == relative.length() - 1 || relative.indexOf('/') != relative.lastIndexOf('/')) return false;
        String date = relative.substring(0, slash);
        String name = relative.substring(slash + 1);
        return DATE_DIR.matcher(date).matches() && FILE_NAME.matcher(name).matches();
    }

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
