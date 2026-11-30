package com.zh.wechat;

import com.zh.config.QQBotProperties;
import com.zh.qzone.QzoneAwareness;
import com.zh.qzone.QzoneGate;
import com.zh.qzone.QzoneTexts;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 朋友圈发布。
 *
 * <p>发布前过闸门并同步状态，是为了与空间说说共用同一套限频与记忆口径。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MomentPoster {

    private final WeChatClient client;
    private final QzoneGate qzoneGate;
    private final QzoneAwareness qzoneAwareness;
    private final QQBotProperties bot;

    public static final String VIA_MASTER = "主人指令";

    public boolean post(String rawContent, String via) {
        try {
            if (!bot.isWechatEnabled()) {
                log.info("wechatEnabled=false，跳过朋友圈发表");
                return false;
            }
            String content = QzoneTexts.normalize(rawContent);
            if (content == null) {
                log.info("朋友圈内容为空/不想发（via={}），跳过", via);
                return false;
            }
            boolean isMaster = VIA_MASTER.equals(via);
            if (!isMaster) {
                QzoneGate.Decision gate = qzoneGate.canSelfPost(QzoneGate.CHANNEL_MOMENT);
                if (!gate.allow()) {
                    log.info("朋友圈自决被闸门拦下（{}），via={}，本次不发", gate.reason(), via);
                    return false;
                }
            }
            if (!client.postMoment(content)) {
                return false;
            }
            if (!isMaster) {
                qzoneGate.recordPosted(QzoneGate.CHANNEL_MOMENT);
            }
            qzoneAwareness.onPosted(bot.getMasterQq(), content, "朋友圈·" + via);
            return true;
        } catch (Exception e) {
            log.warn("朋友圈发表异常（静默降级）: {}", e.getMessage());
            return false;
        }
    }
}
