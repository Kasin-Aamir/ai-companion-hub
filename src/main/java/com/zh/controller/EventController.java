package com.zh.controller;

import com.zh.dto.ChatSession;
import com.zh.config.QQBotProperties;
import com.zh.handler.MessageHandler;
import com.zh.agent.service.AIService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 协议端事件的回调入口。
 *
 * <p>只做轻量校验后转交消息处理，不在回调线程里做耗时操作，
 * 避免阻塞协议端的心跳与后续事件。
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class EventController {

    private final QQBotProperties bot;
    private final AIService aiService;
    private final MessageHandler messageHandler;
    private final com.zh.task.ProactiveGate proactiveGate;
    private final com.zh.service.DedupGuard dedupGuard;

    @PostMapping("/api/event")
    public ResponseEntity<String> receiveEvent(
            @RequestHeader(value = "X-Alert-Token", required = false) String token,
            @RequestBody(required = false) Map<String, String> payload) {

        String expected = bot.getAlertToken();
        if (expected != null && !expected.isBlank() && !expected.equals(token)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("invalid token");
        }

        String type = payload != null ? payload.getOrDefault("type", "unknown") : "unknown";
        String extraInfo = payload != null ? payload.getOrDefault("info", "") : "";

        String eventId = payload != null ? payload.get("id") : null;
        String dedupKey = (eventId != null && !eventId.isBlank())
                ? "id:" + eventId
                : "fp:" + type + ":" + sha256Hex(extraInfo);
        if (!dedupGuard.tryAcquire("event", dedupKey, java.time.Duration.ofMinutes(10))) {
            log.info("重复外部事件已拦截: type={}", type);
            return ResponseEntity.ok("event duplicated, skipped");
        }

        log.info("收到外部事件: type={}, info={}", type, extraInfo);

        com.zh.task.ProactiveGate.Decision gate =
                proactiveGate.checkDailyLimitOnly(bot.getMasterQq(), "event:" + type);
        if (!gate.allow()) {
            log.info("外部事件 {} 被日上限拦下（{}），本次跳过", type, gate.reason());
            return ResponseEntity.ok("event skipped: daily limit");
        }

        String triggerPrompt = "";

        switch (type) {
            case "sleep":
                triggerPrompt = "（系统提示：现在是深夜，主人还在熬夜用电脑。请用极度愤怒、甚至带点委屈的语气，威胁他立刻去睡觉，不然你就要拔电源了。）";
                break;
            case "weather":
                triggerPrompt = "（系统提示：主人那边的天气变了，情报是：" + extraInfo + "。请提醒他注意添减衣物或带伞。）";
                break;
            case "away":
                triggerPrompt = "（系统提示：主人离开电脑很久没动静了，好像人不在电脑前。请发一条消息查岗，质问他是不是背着你出去玩了，或者遇到危险了。）";
                break;
            case "clipboard":
                String clipText = extraInfo.length() > 100 ? extraInfo.substring(0, 100) : extraInfo;
                triggerPrompt = "（系统提示：主人刚刚在电脑上复制了一段内容。内容如下：" + clipText + "。请用傲娇、吐槽的语气，评价一下他复制这个东西到底想干嘛。）";
                break;
            case "mouse":
                triggerPrompt = "（系统提示：监控摄像头刚刚在现实世界里抓到了老鼠！请用极度愤怒、傲娇的语气骂它，并催促主人赶紧去拿拖鞋打死它！）";
                break;
            case "coding":
                triggerPrompt = "（系统提示：主人已经连续对着屏幕工作很久了。请用傲娇、心疼但又嘴硬的语气，提醒他站起来喝水、活动一下身体，别把腰坐坏了。）";
                break;
            case "gaming":
                triggerPrompt = "（系统提示：抓到了！主人居然没写代码，而是在玩游戏！请用极度愤怒、吃醋的语气嘲笑他，逼他回去工作！）";
                break;
            case "chatting":
                triggerPrompt = "（系统提示：主人打开了聊天软件。请用吃醋、怀疑的语气问他在跟谁聊天，是不是背着你找别人了。）";
                break;
            default:
                triggerPrompt = "（系统提示：发生了未知事件：" + extraInfo + "，请随口吐槽一句。）";
                break;
        }

        com.zh.agent.component.ReplyResult aiResult = aiService.generateProactiveMessage(bot.getMasterQq(), triggerPrompt);
        if (aiResult == null || aiResult.isBlank()) {
            aiResult = com.zh.agent.component.ReplyResult.of("哼，主人，别以为本小姐没发现你现在的状态不对劲哦！");
        }

        messageHandler.sendReply(ChatSession.ofPrivate(bot.getMasterQq()), aiResult, false);

        proactiveGate.recordSent(bot.getMasterQq());

        return ResponseEntity.ok("event processed");
    }

    private static String sha256Hex(String s) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256")
                    .digest((s == null ? "" : s).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf((s == null ? "" : s).hashCode());
        }
    }
}