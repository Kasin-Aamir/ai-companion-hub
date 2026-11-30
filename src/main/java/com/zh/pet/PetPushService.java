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
 * 桌宠通道的推送。
 *
 * <p>推送前统一取最新状态快照，是为了让桌面端看到的表情与对话内容一致，
 * 不会出现状态滞后于文本的情况。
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

    public void register(WebSocketSession session) {
        sessions.add(session);
        log.info("桌宠已连接：{}（当前 {} 个客户端）", session.getId(), sessions.size());
    }

    public void unregister(WebSocketSession session) {
        sessions.remove(session);
        log.info("桌宠断开：{}（剩余 {} 个客户端）", session.getId(), sessions.size());
    }

    public void onMessage(long userId, String nickname, boolean isGroup, String text) {
        broadcast(PetEventCodec.message(userId, nickname, isGroup, text));
    }

    public void onReply(long userId, String text) {
        broadcast(PetEventCodec.reply(userId, text));
        pushStateByUserId(userId);
    }

    public void onProactive(long userId, String text) {
        broadcast(PetEventCodec.proactive(userId, text));
    }

    public void onMediaWatch(String platform, int count, String title) {
        broadcast(PetEventCodec.mediaWatch(platform, count, title));
    }

    public void onBlogEvent(String kind, String title) {
        broadcast(PetEventCodec.blogEvent(kind, title));
    }

    public void callReply(String text) {
        broadcast(PetEventCodec.callReply(text));
    }

    public void callVoice(String path, String emotion) {
        broadcast(PetEventCodec.callVoice(path, emotion));
    }

    public void pushStateByUserId(long userId) {
        try {
            var s = stateManager.snapshot(userId);
            String mood = s.getMoodToday() == null || s.getMoodToday().isBlank() ? "平静" : s.getMoodToday();
            broadcast(PetEventCodec.state(userId, s.getAffection(), StateTranslator.levelWord(s.getAffection()),
                    mood, s.getDaysKnown()));
        } catch (Exception e) {
            log.warn("状态推送失败，跳过本次同步：{}", e.getMessage());
        }
    }

    public void pushScreenWatch() {
        broadcast(PetEventCodec.screenWatch(bot.isPetScreenWatchEnabled(), bot.getPetScreenWatchIntervalMinutes()));
    }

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
            log.warn("记忆下发失败，跳过：{}", e.getMessage());
        }
    }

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
                log.warn("桌宠推送失败，丢弃该客户端：{}", e.getMessage());
                sessions.remove(s);
            }
        }
    }
}
