package com.zh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.zh.entity.BlogComment;
import com.zh.mapper.BlogCommentMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 博客访客留言服务（example.com v2：文章评论 target=slug + 留言板 target=''）。
 * 纯逻辑（清洗校验/IP 解析）为 static 方法便于单测（铁律⑤）；
 * 查询失败（如表未建）向上抛，由 Controller 统一兜成 {success:false}，不影响 bot 主链路。
 * 独立模块：只依赖 blog_comment 表，不碰 blog_post，保持博客易拆分。
 */
@Slf4j
@Service
public class BlogCommentService {

    /** 留言内容长度上限 */
    public static final int CONTENT_MAX = 300;
    /** 昵称长度上限 */
    public static final int NICKNAME_MAX = 40;
    /** 匿名昵称兜底 */
    public static final String NICKNAME_ANONYMOUS = "路过的访客";
    /** 留言板 target 固定值（空串） */
    public static final String TARGET_BOARD = "";
    /** 单页上限 */
    public static final int PAGE_SIZE_MAX = 100;
    /** 限频：每 IP 10 分钟最多 5 条（重启清零，防随手刷屏） */
    public static final int RATE_LIMIT = 5;
    public static final long RATE_WINDOW_MS = 10 * 60 * 1000L;

    private final BlogCommentMapper mapper;
    private final CommentRateLimiter limiter = new CommentRateLimiter(RATE_LIMIT, RATE_WINDOW_MS);

    public BlogCommentService(BlogCommentMapper mapper) {
        this.mapper = mapper;
    }

    /* ==================== 纯逻辑（static，单测覆盖） ==================== */

    /** 昵称清洗：去首尾空白 + 压内部空白，空白兜"路过的访客"，超长截断补 … */
    public static String sanitizeNickname(String raw) {
        if (raw == null) {
            return NICKNAME_ANONYMOUS;
        }
        String s = raw.replaceAll("\\s+", " ").trim();
        if (s.isEmpty()) {
            return NICKNAME_ANONYMOUS;
        }
        if (s.length() > NICKNAME_MAX) {
            s = s.substring(0, NICKNAME_MAX) + "…";
        }
        return s;
    }

    /** 内容校验：空白/超长(>CONTENT_MAX)不合法返回 null，合法返回压缩空白后的内容 */
    public static String sanitizeContent(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.replaceAll("\\s+", " ").trim();
        if (s.isEmpty() || s.length() > CONTENT_MAX) {
            return null;
        }
        return s;
    }

    /**
     * 目标清洗：null/空白 → 留言板（空串）；非空必须是合法 slug 形态
     * （小写字母/数字/连字符，≤64，防注入与越权挂载），非法返回 null。
     */
    public static String sanitizeTarget(String raw) {
        if (raw == null || raw.isBlank()) {
            return TARGET_BOARD;
        }
        String s = raw.trim().toLowerCase();
        if (s.length() > 64 || !s.matches("[a-z0-9-]+")) {
            return null;
        }
        return s;
    }

    /** 分页参数清洗：page ≥1，size 1~PAGE_SIZE_MAX */
    public static int[] sanitizePage(int page, int size) {
        return new int[]{Math.max(1, page), Math.min(Math.max(1, size), PAGE_SIZE_MAX)};
    }

    /**
     * 外链检测：内容含 URL 形态（协议头/www./常见域名点号形态）判为广告引流风险，
     * 个人博客留言不需要贴链接，一刀切拒绝。纯函数便于单测。
     */
    static final java.util.regex.Pattern LINK_PATTERN = java.util.regex.Pattern.compile(
            "(?i)(https?://|www\\.|[a-z0-9-]{2,}\\.(com|net|org|cn|io|me|cc|xyz|top|vip|app|dev|info|biz|tv|co|ru|su)(/?[:\\s#$]|$))");

    public static boolean containsLink(String content) {
        if (content == null || content.isBlank()) {
            return false;
        }
        return LINK_PATTERN.matcher(content).find();
    }

    /**
     * 取客户端真实 IP：X-Forwarded-For 首段优先（nginx 反代链），多段取第一个；
     * 都没有回落 remoteAddr。纯函数便于单测。
     */
    public static String resolveIp(String xff, String remoteAddr) {
        if (xff != null && !xff.isBlank()) {
            String first = xff.split(",")[0].trim();
            if (!first.isEmpty()) {
                return first;
            }
        }
        return remoteAddr == null || remoteAddr.isBlank() ? "unknown" : remoteAddr;
    }

    /* ==================== DB 操作 ==================== */

    /**
     * 可见留言列表（按时间倒序分页），total/page/size/comments。
     * target=null → 全部（admin 用不走这里）；target 非空 → 按目标过滤（文章评论）。
     */
    public Map<String, Object> list(String target, int page, int size) {
        int[] ps = sanitizePage(page, size);
        LambdaQueryWrapper<BlogComment> qw = new LambdaQueryWrapper<BlogComment>()
                .eq(BlogComment::getHidden, 0)
                .orderByDesc(BlogComment::getCreatedAt)
                .orderByDesc(BlogComment::getId);
        if (target != null) {
            qw.eq(BlogComment::getTarget, target);
        }
        Long total = mapper.selectCount(qw);
        List<BlogComment> rows = mapper.selectList(qw
                .last("LIMIT " + (long) (ps[0] - 1) * ps[1] + "," + ps[1]));
        List<Map<String, Object>> comments = new ArrayList<>();
        for (BlogComment c : rows) {
            comments.add(toItem(c));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total == null ? 0 : total);
        result.put("page", ps[0]);
        result.put("size", ps[1]);
        result.put("comments", comments);
        return result;
    }

    /**
     * 写限频记账：窗口内还有余量返回 true。超限的提示文案由 add() 统一给。
     */
    public boolean allowPost(String ip) {
        return limiter.allow(ip, System.currentTimeMillis());
    }

    /**
     * 新增留言（安全链全过才落库）。任何拒绝抛 {@link CommentRejectException}（message 即用户文案）：
     * 限频 → 内容非法 → 敏感词 → 外链 → 同 IP 重复内容。
     */
    public BlogComment add(String target, String nickname, String content, String ip) {
        String t = sanitizeTarget(target);
        if (t == null) {
            throw new CommentRejectException("这篇文章的编号不太对，留言没贴上去");
        }
        String text = sanitizeContent(content);
        if (text == null) {
            throw new CommentRejectException("留言内容不能为空且不超过 " + CONTENT_MAX + " 字");
        }
        if (!allowPost(ip)) {
            log.info("[blog-comment] 限频拦截 ip={}", ip);
            throw new CommentRejectException("留言太频繁啦，喝口茶休息一会儿再来写吧 🍵");
        }
        String hit = SensitiveWordFilter.check(text);
        if (hit != null) {
            log.info("[blog-comment] 敏感词拦截 ip={} word={}", ip, hit);
            throw new CommentRejectException("这条留言被小幽灵拦下来了（含不合适的内容），换个说法试试 👻");
        }
        if (containsLink(text)) {
            throw new CommentRejectException("留言里不用贴链接哦（防广告小怪），想说的话用文字就好 ✎");
        }
        Long dup = mapper.selectCount(new LambdaQueryWrapper<BlogComment>()
                .eq(BlogComment::getIp, ip == null ? "" : ip)
                .eq(BlogComment::getContent, text));
        if (dup != null && dup > 0) {
            throw new CommentRejectException("这条好像刚发过啦，不用重复贴～");
        }
        BlogComment c = new BlogComment();
        c.setTarget(t);
        c.setNickname(sanitizeNickname(nickname));
        c.setContent(text);
        c.setLikeCount(0);
        c.setIp(ip == null ? "" : ip);
        c.setHidden(0);
        c.setCreatedAt(LocalDateTime.now());
        mapper.insert(c);
        return c;
    }

    /**
     * 管理员回复（每条留言仅一次，一次性来回）。
     * 返回 0=成功，-1=留言不存在，-2=内容非法，-3=已回复，-4=含外链，-5=敏感词。
     * reply_content='' 且 reply_at IS NULL 双条件作并发守卫，两次同时提交只有一次生效。
     */
    public int reply(long id, String content) {
        String text = sanitizeContent(content);
        if (text == null) {
            return -2;
        }
        if (containsLink(text)) {
            return -4;
        }
        if (SensitiveWordFilter.check(text) != null) {
            return -5;
        }
        int updated = mapper.update(null, new LambdaUpdateWrapper<BlogComment>()
                .eq(BlogComment::getId, id)
                .eq(BlogComment::getReplyContent, "")
                .isNull(BlogComment::getReplyAt)
                .set(BlogComment::getReplyContent, text)
                .set(BlogComment::getReplyAt, LocalDateTime.now()));
        if (updated == 0) {
            return mapper.selectById(id) == null ? -1 : -3;
        }
        return 0;
    }

    /**
     * 内容墓碑化（管理端"抹除内容"）：昵称与时间保留，正文换成抽象搞怪文案表达已删除。
     * 管理员回复一并抹除，避免留下一句悬空回复。返回是否存在过。
     */
    private static final String[] TOMBSTONE_TEXTS = {
            "这条留言被幽幽吃掉了，只剩下一地二进制面包屑。",
            "内容已随熵增湮灭，昵称侥幸存活。",
            "信号在传输途中蒸发，此处只剩一个 null。",
            "该留言已 selfDestruct()，幽幽表示什么都不知道。",
            "此处原有文字，后被猫踩了键盘覆盖。",
            "留言已折叠进黑洞，事件视界外看不到内容。",
            "内容已被赛博清洁工扫走，只留下昵称作为纪念碑。",
            "这条消息进入待编译状态，编译日志：内容丢失。"
    };
    public static final String TOMBSTONE_PREFIX = "[信号已抹除] ";

    public boolean tombstone(long id) {
        String text = TOMBSTONE_PREFIX
                + TOMBSTONE_TEXTS[(int) (Math.random() * TOMBSTONE_TEXTS.length)];
        int updated = mapper.update(null, new LambdaUpdateWrapper<BlogComment>()
                .eq(BlogComment::getId, id)
                .set(BlogComment::getContent, text)
                .set(BlogComment::getReplyContent, "")
                .set(BlogComment::getReplyAt, null));
        return updated > 0;
    }

    /** 点赞 +1（原子自增）；返回更新后的点赞数，留言不存在返回 -1 */
    public long like(long id) {
        int updated = mapper.update(null, new LambdaUpdateWrapper<BlogComment>()
                .eq(BlogComment::getId, id)
                .setSql("like_count = like_count + 1"));
        if (updated == 0) {
            return -1;
        }
        BlogComment c = mapper.selectOne(new LambdaQueryWrapper<BlogComment>()
                .select(BlogComment::getLikeCount)
                .eq(BlogComment::getId, id));
        return c == null || c.getLikeCount() == null ? -1 : c.getLikeCount();
    }

    /* ==================== 管理端（写作台留言管理用，hidden 全量可见） ==================== */

    /** 管理列表：可按 target 精确过滤 + 关键词搜昵称/内容，含已隐藏 */
    public Map<String, Object> listForAdmin(String target, String q, int page, int size) {
        int[] ps = sanitizePage(page, size);
        LambdaQueryWrapper<BlogComment> qw = new LambdaQueryWrapper<BlogComment>()
                .orderByDesc(BlogComment::getCreatedAt)
                .orderByDesc(BlogComment::getId);
        if (target != null && !target.isBlank()) {
            qw.eq(BlogComment::getTarget, target.trim().toLowerCase());
        }
        if (q != null && !q.isBlank()) {
            qw.and(w -> w.like(BlogComment::getNickname, q.trim())
                    .or().like(BlogComment::getContent, q.trim()));
        }
        Long total = mapper.selectCount(qw);
        List<BlogComment> rows = mapper.selectList(qw
                .last("LIMIT " + (long) (ps[0] - 1) * ps[1] + "," + ps[1]));
        List<Map<String, Object>> comments = new ArrayList<>();
        for (BlogComment c : rows) {
            Map<String, Object> m = toItem(c);
            m.put("target", c.getTarget());
            m.put("hidden", c.getHidden());
            comments.add(m);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total == null ? 0 : total);
        result.put("page", ps[0]);
        result.put("size", ps[1]);
        result.put("comments", comments);
        return result;
    }

    /** 显示/隐藏切换；返回生效后的 hidden 值，留言不存在返回 -1 */
    public int setHidden(long id, boolean hidden) {
        int updated = mapper.update(null, new LambdaUpdateWrapper<BlogComment>()
                .eq(BlogComment::getId, id)
                .set(BlogComment::getHidden, hidden ? 1 : 0));
        if (updated == 0) {
            return -1;
        }
        return hidden ? 1 : 0;
    }

    /** 物理删除（个人博客惯例）；返回是否存在过 */
    public boolean delete(long id) {
        return mapper.deleteById(id) > 0;
    }

    private Map<String, Object> toItem(BlogComment c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.getId());
        m.put("nickname", c.getNickname());
        m.put("content", c.getContent());
        m.put("replyContent", c.getReplyContent() == null ? "" : c.getReplyContent());
        m.put("replyAt", c.getReplyAt() == null ? "" : c.getReplyAt().toLocalDate().toString());
        m.put("likeCount", c.getLikeCount());
        m.put("createdAt", c.getCreatedAt() == null ? ""
                : c.getCreatedAt().toLocalDate().toString());
        return m;
    }
}
