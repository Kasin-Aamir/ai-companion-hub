package com.zh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.zh.entity.BlogWish;
import com.zh.mapper.BlogWishMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 博客许愿墙服务（example.com v2）。
 * 纯逻辑（昵称/内容/颜色清洗校验）为 static 方法便于单测（铁律⑤）；
 * 查询失败（如表未建）向上抛，由 Controller 统一兜成 {success:false}，不影响 bot 主链路。
 * 独立模块：只依赖 blog_wish 表，不碰 blog_post，保持博客易拆分。
 */
@Slf4j
@Service
public class BlogWishService {

    /** 愿望内容长度上限 */
    public static final int CONTENT_MAX = 200;
    /** 昵称长度上限 */
    public static final int NICKNAME_MAX = 40;
    /** 匿名昵称兜底 */
    public static final String NICKNAME_ANONYMOUS = "匿名小纸条";
    /** 合法颜色键（前端配色 CSS 键，白名单校验） */
    public static final Set<String> VALID_COLORS = Set.of("pink", "blue", "lavender", "mint", "cream");
    /** 默认颜色 */
    public static final String DEFAULT_COLOR = "pink";
    /** 单页上限 */
    public static final int PAGE_SIZE_MAX = 100;

    private final BlogWishMapper mapper;

    public BlogWishService(BlogWishMapper mapper) {
        this.mapper = mapper;
    }

    /* ==================== 纯逻辑（static，单测覆盖） ==================== */

    /** 昵称清洗：去首尾空白 + 压内部空白，空白兜"匿名小纸条"，超长截断（留全文感截断补 …） */
    public static String sanitizeNickname(String raw) {
        if (raw == null) return NICKNAME_ANONYMOUS;
        String s = raw.replaceAll("\\s+", " ").trim();
        if (s.isEmpty()) return NICKNAME_ANONYMOUS;
        if (s.length() > NICKNAME_MAX) s = s.substring(0, NICKNAME_MAX) + "…";
        return s;
    }

    /** 愿望内容校验：空白/超长(>CONTENT_MAX)不合法返回 null，合法返回压缩空白后的内容 */
    public static String sanitizeContent(String raw) {
        if (raw == null) return null;
        String s = raw.replaceAll("\\s+", " ").trim();
        if (s.isEmpty() || s.length() > CONTENT_MAX) return null;
        return s;
    }

    /** 颜色键白名单校验：非法/空回退默认 pink */
    public static String sanitizeColor(String raw) {
        if (raw == null) return DEFAULT_COLOR;
        String c = raw.trim().toLowerCase();
        return VALID_COLORS.contains(c) ? c : DEFAULT_COLOR;
    }

    /** 分页参数清洗：page ≥1，size 1~PAGE_SIZE_MAX */
    public static int[] sanitizePage(int page, int size) {
        return new int[]{Math.max(1, page), Math.min(Math.max(1, size), PAGE_SIZE_MAX)};
    }

    /* ==================== DB 操作 ==================== */

    /** 愿望列表（按时间倒序分页），total/page/size/wishes */
    public Map<String, Object> list(int page, int size) {
        int[] ps = sanitizePage(page, size);
        Long total = mapper.selectCount(null);
        List<BlogWish> rows = mapper.selectList(new LambdaQueryWrapper<BlogWish>()
                .orderByDesc(BlogWish::getCreatedAt)
                .orderByDesc(BlogWish::getId)
                .last("LIMIT " + (long) (ps[0] - 1) * ps[1] + "," + ps[1]));
        List<Map<String, Object>> wishes = new ArrayList<>();
        for (BlogWish w : rows) {
            wishes.add(toItem(w));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total == null ? 0 : total);
        result.put("page", ps[0]);
        result.put("size", ps[1]);
        result.put("wishes", wishes);
        return result;
    }

    /** 新增愿望；内容非法返回 null（由 Controller 回 400 语义的 success:false） */
    public BlogWish add(String nickname, String content, String color) {
        String text = sanitizeContent(content);
        if (text == null) return null;
        BlogWish w = new BlogWish();
        w.setNickname(sanitizeNickname(nickname));
        w.setContent(text);
        w.setColor(sanitizeColor(color));
        w.setBlessCount(0);
        w.setCreatedAt(LocalDateTime.now());
        mapper.insert(w);
        return w;
    }

    /** 祝福 +1（原子自增）；返回更新后的祝福数，愿望不存在返回 -1 */
    public long bless(long id) {
        int updated = mapper.update(null, new LambdaUpdateWrapper<BlogWish>()
                .eq(BlogWish::getId, id)
                .setSql("bless_count = bless_count + 1"));
        if (updated == 0) return -1;
        BlogWish w = mapper.selectOne(new LambdaQueryWrapper<BlogWish>()
                .select(BlogWish::getBlessCount)
                .eq(BlogWish::getId, id));
        return w == null || w.getBlessCount() == null ? -1 : w.getBlessCount();
    }

    private Map<String, Object> toItem(BlogWish w) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", w.getId());
        m.put("nickname", w.getNickname());
        m.put("content", w.getContent());
        m.put("color", w.getColor());
        m.put("blessCount", w.getBlessCount());
        m.put("createdAt", w.getCreatedAt() == null ? null
                : w.getCreatedAt().toLocalDate().toString());
        return m;
    }
}
