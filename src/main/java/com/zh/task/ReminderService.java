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
 * 日程提醒（主人说"明早八点叫我起床"→ 到点主动消息）。
 *
 * 降级路径（铁律②）：bot_reminder 表未执行 DDL 时自动探测并退回内存兜底——
 * 提醒仍可建可发，仅重启即丢；表恢复后新提醒自动走库，其余功能不受影响。
 *
 * 闸门说明：提醒是主人点名要的（闹钟性质），到期必响，
 * 因此【有意绕过】ProactiveGate 的免打扰时段/活跃锁/日上限，也不记入主动消息配额——
 * 否则免打扰时段设的闹钟永远不响，闸门就失去"防打扰自决消息"的本意了。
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

    /** bot_reminder 表可用性探测（仿 MemoryService.weightColumnReady：确定性缺失落缓存，抖动不落） */
    private volatile Boolean tableReady;

    /** DDL 缺失时的内存兜底：userId -> 待发提醒（重启即丢，功能不炸） */
    private final Map<Long, List<MemReminder>> memoryFallback = new ConcurrentHashMap<>();

    /** 内存兜底条目（表不可用时替代 BotReminder 行） */
    private record MemReminder(LocalDateTime remindAt, String content) {
    }

    // ===== 对 MessageHandler 的指令接口 =====

    /** 新建提醒；超过单用户挂起上限返回 false */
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

    /** 取消该用户全部待发提醒，返回取消条数 */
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

    /** 该用户的待发提醒列表（人话格式，直接可发） */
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

    // ===== 到期扫描 =====

    /** 每 30s 扫一次到期 PENDING 提醒并发送；发送失败保留 PENDING 计数重试，连续 3 次放弃。
     *  掉线（WS 断/账号离线）期间整轮跳过：PENDING 原样保留、不消耗 fail_count，
     *  恢复在线后自然补发——否则掉线 90 秒就把闹钟烧死了（静默丢失）。 */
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

        // 崩溃孤儿回收（2026-12-02）：抢占后进程挂掉会卡在 SENDING；正常流程秒级完成，
        // 到点已超 10 分钟仍 SENDING 的一律放回 PENDING，下轮扫描重发
        reminderMapper.update(null, new LambdaUpdateWrapper<BotReminder>()
                .eq(BotReminder::getStatus, BotReminder.STATUS_SENDING)
                .le(BotReminder::getRemindAt, now.minusMinutes(10))
                .set(BotReminder::getStatus, BotReminder.STATUS_PENDING));

        for (BotReminder r : due) {
            // 幂等抢占（2026-12-02）：先 CAS 把 PENDING → SENDING，抢到才允许发送。
            // 旧实现"先发送后标记"，多实例/重复扫描会同时发出去（CAS 只保住状态没保住消息）。
            int claimed = reminderMapper.update(null, new LambdaUpdateWrapper<BotReminder>()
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
                // 提醒是她自己发的，也要进上下文，否则下轮聊她不知道“我刚提醒过”
                historyStore.appendAssistant(com.zh.state.HistoryStore.sessionKeyOf(r.getUserId(), false, 0L),
                        "（我刚提醒主人：" + r.getContent() + "）");
            } else {
                int fails = (r.getFailCount() == null ? 0 : r.getFailCount()) + 1;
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

    /** 内存兜底通道的到期发送（表可用前建的提醒也照样要响） */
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

    /** 表可用性探测（仿 MemoryService：确定性缺表落缓存，连接抖动不落） */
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

    /** 沿 cause 链找 MySQL "doesn't exist"（错误码 1146） */
    private static boolean isTableMissing(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String msg = t.getMessage();
            if (msg != null && msg.contains("doesn't exist")) return true;
        }
        return false;
    }
}
