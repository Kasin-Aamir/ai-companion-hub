package com.zh.pet;

import com.zh.agent.component.StateTranslator;
import com.zh.config.QQBotProperties;
import com.zh.state.StateManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 桌宠推送服务：所有发往桌宠的事件唯一出口（PLAN §11）。
 * <p>
 * 降级死命令：任何异常（会话已断 / 发送失败 / 状态读取失败）只记 warn 后丢弃，
 * 绝不抛给调用方、绝不阻塞聊天主流程；petEnabled=false 时整体短路。
 */
@Slf4j
@Service
public class PetPushService {

    private final QQBotProperties bot;
    private final StateManager stateManager;
    private final com.zh.agent.service.MemoryService memoryService;
    private final List<WebSocketSession> sessions = new CopyOnWriteArrayList<>();

    public PetPushService(QQBotProperties bot, StateManager stateManager,
                          com.zh.agent.service.MemoryService memoryService) {
        this.bot = bot;
        this.stateManager = stateManager;
        this.memoryService = memoryService;
    }

    // ===== 会话管理（PetWebSocketHandler 回调）=====

    public void register(WebSocketSession session) {
        sessions.add(session);
        log.info("🐾 桌宠已连接：{}（当前 {} 个客户端）", session.getId(), sessions.size());
    }

    public void unregister(WebSocketSession session) {
        sessions.remove(session);
        log.info("🐾 桌宠断开：{}（剩余 {} 个客户端）", session.getId(), sessions.size());
    }

    // ===== 语义事件入口（业务侧挂钩只认这四个方法）=====

    /** 收到消息：桌宠播"注意到"动画 */
    public void onMessage(long userId, String nickname, boolean isGroup, String text) {
        broadcast(PetEventCodec.message(userId, nickname, isGroup, text));
    }

    /** bot 回复发出：桌宠播说话动画 + 气泡，并顺带同步一次状态 */
    public void onReply(long userId, String text) {
        broadcast(PetEventCodec.reply(userId, text));
        pushStateByUserId(userId);
    }

    /** 主动消息发出：桌宠弹提醒 */
    public void onProactive(long userId, String text) {
        broadcast(PetEventCodec.proactive(userId, text));
    }

    /** 幽幽观看动态（PLAN §11 P4 桌宠联动）：media-agent 每批观看摘要到达时调，桌宠做"一起看"反应 */
    public void onMediaWatch(String platform, int count, String title) {
        broadcast(PetEventCodec.mediaWatch(platform, count, title));
    }

    /** 博客有新动态（B8 桌宠联动，2026-11-07）：新文章/新愿望推送后调，桌宠弹气泡报信 */
    public void onBlogEvent(String kind, String title) {
        broadcast(PetEventCodec.blogEvent(kind, title));
    }

    // ===== 打电话（PLAN §11.6）=====

    /** 通话回复文本 */
    public void callReply(String text) {
        broadcast(PetEventCodec.callReply(text));
    }

    /** 通话语音（同机音频文件绝对路径 + 情绪标签，桌宠据此做表情联动） */
    public void callVoice(String path, String emotion) {
        broadcast(PetEventCodec.callVoice(path, emotion));
    }

    /** 状态同步：好感度数值/等级词/心情/相识天数；读取失败静默跳过。
     *  两个入口：reply 后自动同步、桌宠 get_state 命令按需拉取（PLAN §11）。 */
    public void pushStateByUserId(long userId) {
        try {
            var s = stateManager.snapshot(userId);
            String mood = s.getMoodToday() == null || s.getMoodToday().isBlank() ? "平静" : s.getMoodToday();
            broadcast(PetEventCodec.state(userId, s.getAffection(), StateTranslator.levelWord(s.getAffection()),
                    mood, s.getDaysKnown()));
        } catch (Exception e) {
            log.warn("🐾 状态推送失败，跳过本次同步：{}", e.getMessage());
        }
    }

    /** 屏幕偷看配置下发（自动偷看开关/间隔）：连接建立与配置热更时都会调 */
    public void pushScreenWatch() {
        broadcast(PetEventCodec.screenWatch(bot.isPetScreenWatchEnabled(), bot.getPetScreenWatchIntervalMinutes()));
    }

    /** 记忆可视化下发：召回综合分最高的未归档记忆（PLAN §11.9）；失败静默 */
    public void pushMemories(long userId) {
        try {
            var list = memoryService.retrieveMemories(userId, "");
            var contents = new java.util.ArrayList<String>();
            for (var m : list) {
                if (m != null && m.getContent() != null && !m.getContent().isBlank()) {
                    contents.add(m.getContent());
                }
                if (contents.size() >= 5) break;
            }
            broadcast(PetEventCodec.memories(contents));
        } catch (Exception e) {
            log.warn("🐾 记忆下发失败，跳过：{}", e.getMessage());
        }
    }

    // ===== 广播 =====

    private void broadcast(String json) {
        if (!bot.isPetEnabled()) return;
        if (sessions.isEmpty()) return;
        TextMessage msg = new TextMessage(json);
        for (WebSocketSession s : sessions) {
            try {
                if (s.isOpen()) {
                    synchronized (s) {
                        s.sendMessage(msg);
                    }
                }
            } catch (Exception e) {
                log.warn("🐾 桌宠推送失败，丢弃该客户端：{}", e.getMessage());
                sessions.remove(s);
            }
        }
    }
}
