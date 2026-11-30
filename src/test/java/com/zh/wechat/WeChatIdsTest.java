package com.zh.wechat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * WeChatIds 单元测试（PLAN §13，铁律⑤）：wxid → 稳定正 long 映射。
 */
class WeChatIdsTest {

    @Test
    @DisplayName("同一 wxid 映射稳定（重启不变），不同 wxid 映射不同")
    void stableAndDistinct() {
        long a1 = WeChatIds.toLong("wxid_abc123");
        long a2 = WeChatIds.toLong("wxid_abc123");
        assertEquals(a1, a2, "确定性：同一 wxid 两次映射必须一致");

        assertNotEquals(a1, WeChatIds.toLong("wxid_other"));
        assertNotEquals(a1, WeChatIds.toLong("123456@chatroom"));
    }

    @Test
    @DisplayName("结果为正数（可直接做状态层主键），首尾空格不影响")
    void positiveAndTrim() {
        assertTrue(WeChatIds.toLong("wxid_x") > 0);
        assertTrue(WeChatIds.toLong("123@chatroom") > 0);
        assertEquals(WeChatIds.toLong(" wxid_t "), WeChatIds.toLong("wxid_t"));
    }

    @Test
    @DisplayName("空值返回 0，调用方按无效处理")
    void blankReturnsZero() {
        assertEquals(0L, WeChatIds.toLong(null));
        assertEquals(0L, WeChatIds.toLong(""));
        assertEquals(0L, WeChatIds.toLong("   "));
    }
}
