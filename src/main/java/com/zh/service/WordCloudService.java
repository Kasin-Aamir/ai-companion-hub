package com.zh.service;

import com.zh.agent.component.WordCloud;
import com.zh.entity.ChatLog;
import com.zh.mapper.ChatLogMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 聊天词云编排（§15.6，2026-11-06）：近 7 天 chat_log → TopN 词榜。
 * <p>
 * 分词/计数/排序全在 {@link WordCloud} 纯函数里，这里只管取数与降级：
 * 查询异常吞掉记日志返回空榜（调用方不消费消息，自然回落 LLM）。
 */
@Slf4j
@Service
public class WordCloudService {

    /** 统计窗口（天） */
    public static final int WINDOW_DAYS = 7;
    /** 上榜数量 */
    private static final int TOP_N = 10;
    /** 单次拉取上限（有界查询，防大用户拖库） */
    private static final int FETCH_LIMIT = 2000;

    private final ChatLogMapper chatLogMapper;

    public WordCloudService(ChatLogMapper chatLogMapper) {
        this.chatLogMapper = chatLogMapper;
    }

    /** 近 {@link #WINDOW_DAYS} 天该用户聊天词榜；素材不足/查询异常返回空列表（降级信号） */
    public List<WordCloud.Word> weeklyTop(long userId) {
        try {
            LocalDateTime end = LocalDateTime.now();
            List<ChatLog> logs = chatLogMapper.selectByTimeRange(userId, end.minusDays(WINDOW_DAYS), end, FETCH_LIMIT);
            return WordCloud.topWords(logs.stream().map(ChatLog::getContent).collect(Collectors.toList()), TOP_N);
        } catch (Exception e) {
            log.warn("词云查询失败，降级回落: userId={}", userId, e);
            return List.of();
        }
    }
}
