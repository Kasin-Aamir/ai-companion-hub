package com.zh.qzone;

import com.zh.agent.service.MemoryService;
import com.zh.entity.MemoryItem;
import com.zh.state.HistoryStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 空间动态发布后的状态同步。
 *
 * <p>发布成功后同步记忆与历史，是为了让人设「记得自己刚发过什么」，
 * 避免下一轮对话里出现前后矛盾。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class QzoneAwareness {

    private final MemoryService memoryService;
    private final HistoryStore historyStore;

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
            log.info("说说记忆{}：via={} content={}", ok ? "已写入" : "跳过", via, content);

            historyStore.appendAssistant(HistoryStore.sessionKeyOf(userId, false, 0L),
                    "（我刚在" + channel + "发了一条" + kind + "：" + content + "）");
        } catch (Exception e) {
            log.warn("说说记忆写入失败（不影响已发表内容）: {}", e.getMessage());
        }
    }
}
