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
 * 近一周聊天词云的聚合。
 *
 * <p>查询失败时返回空列表而不是抛异常，是因为词云属于展示型功能，
 * 不应因为统计查询出错而影响后台页面打开。
 */
@Slf4j
@Service
public class WordCloudService {

    public static final int WINDOW_DAYS = 7;

    private static final int TOP_N = 10;

    private static final int FETCH_LIMIT = 2000;

    private final ChatLogMapper chatLogMapper;

    public WordCloudService(ChatLogMapper chatLogMapper) {
        this.chatLogMapper = chatLogMapper;
    }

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
