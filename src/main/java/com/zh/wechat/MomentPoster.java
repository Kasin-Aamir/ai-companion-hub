package com.zh.wechat;

import com.zh.config.QQBotProperties;
import com.zh.qzone.QzoneAwareness;
import com.zh.qzone.QzoneGate;
import com.zh.qzone.QzoneTexts;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 微信朋友圈发表器（PLAN §13，同构 {@link com.zh.qzone.QzonePoster}）。
 * <p>
 * 三条触发路径共用：主人指令 / 聊天中 [moment] 标签自决 / 定时任务。
 * 自决路径过 {@link QzoneGate}（channel=moment，独立日上限，不过免打扰）；
 * 主人指令不过闸。发表成功写 event 记忆（感知闭环，记忆写到 QQ 主人名下，
 * 与 QQ 说说记忆同属"她"的长期记忆体系）。
 * <p>
 * 降级死命令：wechatEnabled=false / 生成失败 / 闸门拦截 / postMoment 失败（新设备
 * 登录 1~3 天内朋友圈功能可能受限）→ 记日志返回 false，绝不抛出。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MomentPoster {

    private final WeChatClient client;
    private final QzoneGate qzoneGate;
    private final QzoneAwareness qzoneAwareness;
    private final QQBotProperties bot;

    /** 通过/自决的触发来源标记 */
    public static final String VIA_MASTER = "主人指令";

    /**
     * 发表一条朋友圈。
     *
     * @param rawContent 正文（AI 输出统一走 QzoneTexts.normalize 清洗：拒绝词/标签/竖线/截断）
     * @param via        触发来源（主人指令 / 聊天自决 / 定时自决）
     * @return true = 已发表
     */
    public boolean post(String rawContent, String via) {
        try {
            if (!bot.isWechatEnabled()) {
                log.info("🌤️ wechatEnabled=false，跳过朋友圈发表");
                return false;
            }
            String content = QzoneTexts.normalize(rawContent);
            if (content == null) {
                log.info("🌤️ 朋友圈内容为空/不想发（via={}），跳过", via);
                return false;
            }
            boolean isMaster = VIA_MASTER.equals(via);
            if (!isMaster) {
                QzoneGate.Decision gate = qzoneGate.canSelfPost(QzoneGate.CHANNEL_MOMENT);
                if (!gate.allow()) {
                    log.info("🌤️ 朋友圈自决被闸门拦下（{}），via={}，本次不发", gate.reason(), via);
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
            log.warn("🌤️ 朋友圈发表异常（静默降级）: {}", e.getMessage());
            return false;
        }
    }
}
