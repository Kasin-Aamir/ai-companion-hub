package com.zh.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.zh.client.QQMessageSender;
import com.zh.config.QQBotProperties;
import com.zh.entity.BotReminder;
import com.zh.mapper.BotReminderMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 提醒的解析、存储与到点发送。
 *
 * <p>发送前抢占标记，是为了在多实例下同一提醒只被发一次；
 * 发送失败回滚标记，避免提醒被静默吞掉。
 */
@Slf4j
@Service
public class ReminderService {

    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("M月d日 HH:mm");

    private final BotReminderMapper reminderMapper;
    private final QQMessageSender sender;
    private final QQBotProperties bot;
    private final com.zh.state.HistoryStore historyStore;

    public ReminderService(BotReminderMapper reminderMapper, QQMessageSender sender, QQBotProperties bot,
                           com.zh.state.HistoryStore historyStore) {
        this.reminderMapper = reminderMapper;
        this.sender = sender;
        this.bot = bot;
        this.historyStore = historyStore;
    }

    private volatile Boolean tableReady;

    private final Map<Long, List<MemReminder>> memoryFallback = new ConcurrentHashMap<>();

    private record MemReminder(LocalDateTime remindAt, String content) {
    }

    public boolean add(long userId, LocalDateTime remindAt, String content) {
        if (!bot.isReminderEnabled()) return false;
        String text = (content == null || content.isBlank()) ? com.zh.agent.component.ReminderParser.DEFAULT_CONTENT : content.trim();
        if (tableReady()) {
            long pending = reminderMapper.selectCount(new LambdaQueryWrapper<BotReminder>()
                    .eq(BotReminder::getUserId, userId)
                    .eq(BotReminder::getStatus, BotReminder.STATUS_PENDING));
            if (pending >= bot.getReminderMaxPerUser()) return false;
            BotReminder r = new BotReminder();
            r.setUserId(userId);
            r.setRemindAt(remindAt);
            r.setContent(text);
            r.setStatus(BotReminder.STATUS_PENDING);
            r.setFailCount(0);
            r.setCreatedAt(LocalDateTime.now());
            reminderMapper.insert(r);
        } else {
            List<MemReminder> list = memoryFallback.computeIfAbsent(userId, k -> new CopyOnWriteArrayList<>());
            if (list.size() >= bot.getReminderMaxPerUser()) return false;
            list.add(new MemReminder(remindAt, text));
        }
        log.info("⏰ 新建提醒: user={} at={} content={}", userId, remindAt.format(HM), text);
        return true;
    }

    public int cancelAll(long userId) {
        int n = 0;
        List<MemReminder> mem = memoryFallback.remove(userId);
        if (mem != null) n += mem.size();
        if (tableReady()) {
            n += reminderMapper.update(null, new LambdaUpdateWrapper<BotReminder>()
                    .eq(BotReminder::getUserId, userId)
                    .eq(BotReminder::getStatus, BotReminder.STATUS_PENDING)
                    .set(BotReminder::getStatus, BotReminder.STATUS_CANCELLED));
        }
        log.info("⏰ 取消提醒: user={} count={}", userId, n);
        return n;
    }

    public List<String> listPending(long userId) {
        List<String> out = new ArrayList<>();
        if (tableReady()) {
            for (BotReminder r : reminderMapper.selectList(new LambdaQueryWrapper<BotReminder>()
                    .eq(BotReminder::getUserId, userId)
                    .eq(BotReminder::getStatus, BotReminder.STATUS_PENDING)
                    .orderByAsc(BotReminder::getRemindAt))) {
                out.add(r.getRemindAt().format(HM) + " —— " + r.getContent());
            }
        } else {
            List<MemReminder> mem = memoryFallback.get(userId);
            if (mem != null) {
                mem.stream().sorted(java.util.Comparator.comparing(MemReminder::remindAt))
                        .forEach(m -> out.add(m.remindAt().format(HM) + " —— " + m.content()));
            }
        }
        return out;
    }

    @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    public void scanAndFire() {
        if (!bot.isReminderEnabled()) return;
        if (sender.skipIfOffline("到期提醒")) return;
        LocalDateTime now = LocalDateTime.now();
        fireMemoryFallback(now);
        if (!tableReady()) return;

        List<BotReminder> due = reminderMapper.selectList(new LambdaQueryWrapper<BotReminder>()
                .eq(BotReminder::getStatus, BotReminder.STATUS_PENDING)
                .le(BotReminder::getRemindAt, now));

        reminderMapper.update(null, new LambdaUpdateWrapper<BotReminder>()
                .eq(BotReminder::getStatus, BotReminder.STATUS_SENDING)
                .le(BotReminder::getRemindAt, now.minusMinutes(10))
                .set(BotReminder::getStatus, BotReminder.STATUS_PENDING));

        for (BotReminder r : due) {

            int claimed = reminderMapper.update(null, new LambdaUpdateWrapper<BotReminder>()
                    // 用「pending → sending」的条件更新抢占：多实例同时扫到同一条时，只有一条能改成功。
                    .eq(BotReminder::getId, r.getId())
                    .eq(BotReminder::getStatus, BotReminder.STATUS_PENDING)
                    .set(BotReminder::getStatus, BotReminder.STATUS_SENDING));
            if (claimed != 1) continue;

            boolean ok = sender.sendPrivate(r.getUserId(),
                    "⏰ 叮叮——到点了！你让我提醒你：" + r.getContent() + "，别忘了哦！");
            if (ok) {
                reminderMapper.update(null, new LambdaUpdateWrapper<BotReminder>()
                        .eq(BotReminder::getId, r.getId())
                        .eq(BotReminder::getStatus, BotReminder.STATUS_SENDING)
                        .set(BotReminder::getStatus, BotReminder.STATUS_DONE)
                        .set(BotReminder::getSentAt, LocalDateTime.now()));
                log.info("⏰ 提醒已送达: id={} user={} content={}", r.getId(), r.getUserId(), r.getContent());

                historyStore.appendAssistant(com.zh.state.HistoryStore.sessionKeyOf(r.getUserId(), false, 0L),
                        "（我刚提醒主人：" + r.getContent() + "）");
            } else {
                int fails = (r.getFailCount() == null ? 0 : r.getFailCount()) + 1;
                // 失败到上限就置完成：否则这条会永远重试，变成每小时骚扰一次。
                String next = fails >= BotReminder.MAX_FAIL ? BotReminder.STATUS_DONE : BotReminder.STATUS_PENDING;
                reminderMapper.update(null, new LambdaUpdateWrapper<BotReminder>()
                        .eq(BotReminder::getId, r.getId())
                        .eq(BotReminder::getStatus, BotReminder.STATUS_SENDING)
                        .set(BotReminder::getFailCount, fails)
                        .set(BotReminder::getStatus, next));
                log.warn("⏰ 提醒发送失败({}/{}): id={} user={}", fails, BotReminder.MAX_FAIL, r.getId(), r.getUserId());
            }
        }
    }

    private void fireMemoryFallback(LocalDateTime now) {
        for (Map.Entry<Long, List<MemReminder>> e : memoryFallback.entrySet()) {
            List<MemReminder> list = e.getValue();
            for (MemReminder m : list) {
                if (!m.remindAt().isAfter(now)) {
                    list.remove(m);
                    sender.sendPrivate(e.getKey(),
                            "⏰ 叮叮——到点了！你让我提醒你：" + m.content() + "，别忘了哦！");
                }
            }
        }
    }

    private boolean tableReady() {
        Boolean cached = tableReady;
        if (cached != null) return cached;
        try {
            reminderMapper.selectObjs(new LambdaQueryWrapper<BotReminder>().select(BotReminder::getId).last("LIMIT 1"));
            tableReady = true;
            log.info("⏰ bot_reminder 表就绪，提醒走库持久化");
            return true;
        } catch (Exception e) {
            if (isTableMissing(e)) {
                tableReady = false;
                log.warn("⏰ bot_reminder 表不存在（未执行 sql/p10_reminder.sql），提醒退回内存兜底（重启即丢），其余不受影响");
            } else {
                log.warn("⏰ bot_reminder 探测失败（连接抖动？），本轮走内存兜底: {}", e.getMessage());
            }
            return false;
        }
    }

    private static boolean isTableMissing(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String msg = t.getMessage();
            if (msg != null && msg.contains("doesn't exist")) return true;
        }
        return false;
    }
}
