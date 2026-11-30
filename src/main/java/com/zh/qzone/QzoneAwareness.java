package com.zh.qzone;

import com.zh.agent.service.MemoryService;
import com.zh.entity.MemoryItem;
import com.zh.state.HistoryStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 说说/朋友圈行为感知（PLAN §12，2026-11-03 追加）。
 * <p>
 * 定稿要求："都要让她知道自己做了什么"——同构桌宠通话记忆（PLAN §11.6）：
 * 发表成功后写一条 event 长期记忆，下一轮聊天召回时她能"记得自己发过这条说说"，
 * 不会出现主人问"你刚发了什么"她一脸茫然的割裂感。
 * <p>
 * 写入失败只记 warn，不影响已发表的内容（降级死命令）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class QzoneAwareness {

    private final MemoryService memoryService;
    private final HistoryStore historyStore;

    /**
     * 发表成功后写记忆。
     *
     * @param via     触发来源（主人指令 / 聊天自决 / 定时自决），写进记忆正文便于她回忆场景
     * @param content 实际发表的内容
     */
    public void onPosted(long userId, String content, String via) {
        try {
            MemoryItem item = new MemoryItem();
            item.setType("event");
            boolean moment = via != null && via.contains("朋友圈");
            String channel = moment ? "微信朋友圈" : "QQ空间";
            String kind = moment ? "朋友圈" : "说说";
            item.setContent("幽幽在" + channel + "发了一条" + kind + "（" + via + "）：「" + content + "」。");
            item.setTags(List.of("说说", "空间"));
            item.setImportance(3);
            boolean ok = memoryService.saveMemory(userId, item);
            log.info("📭 说说记忆{}：via={} content={}", ok ? "已写入" : "跳过", via, content);
            // 自发/主人指令没有聊天上下文（或发完才回执）：往私聊历史补一条自己的注记，
            // 下一轮聊天地知道“我刚发过这条”，不会一脸茫然。
            // （聊天回合已不再触发发表，不存在覆盖当前回复的问题）
            historyStore.appendAssistant(HistoryStore.sessionKeyOf(userId, false, 0L),
                    "（我刚在" + channel + "发了一条" + kind + "：" + content + "）");
        } catch (Exception e) {
            log.warn("📭 说说记忆写入失败（不影响已发表内容）: {}", e.getMessage());
        }
    }
}
