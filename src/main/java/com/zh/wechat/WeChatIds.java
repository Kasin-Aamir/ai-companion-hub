package com.zh.wechat;

import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

/**
 * 微信 wxid ↔ 内部数字 ID 映射（PLAN §13，纯逻辑类配 {@code WeChatIdsTest}）。
 * <p>
 * 现有整个状态层（Redis 历史/好感度/记忆/MySQL chat_log）的键都是 long QQ 号，
 * 微信 wxid 是字符串（如 {@code wxid_xxx} / {@code xxx@chatroom}）。为了不动状态层，
 * 用 CRC32 把 wxid 确定性地映射成正 long：
 * <ul>
 *   <li><b>确定性</b>：同一 wxid 重启后映射不变，历史/记忆天然延续；</li>
 *   <li><b>跨渠道隔离</b>：微信身份与 QQ 身份是两个独立画像（好感度/记忆各自成长）；</li>
 *   <li><b>碰撞</b>：CRC32 32 位，个人机器人几百个联系人内碰撞概率可忽略。</li>
 * </ul>
 */
public final class WeChatIds {

    private WeChatIds() {
    }

    /** wxid → 稳定正 long（CRC32 取正段）。null/空返回 0（调用方按无效处理） */
    public static long toLong(String wxid) {
        if (wxid == null || wxid.isBlank()) {
            return 0L;
        }
        CRC32 crc = new CRC32();
        crc.update(wxid.trim().getBytes(StandardCharsets.UTF_8));
        return crc.getValue();
    }
}
