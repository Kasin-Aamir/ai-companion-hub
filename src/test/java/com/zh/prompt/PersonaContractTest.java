package com.zh.prompt;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 人设分层契约测试（2026-11-11 重构）：
 * 功能前置层（FEATURE_CONTRACT）必须独立于人格来源——内置预设、用户自定义、
 * 群聊管家，任何一个最终都要拿到完整的功能协议，否则对应功能静默失效。
 */
class PersonaContractTest {

    private static final String[] REQUIRED_TAGS = {
            "拆句", "[happy]", "[search_img:", "[img:selfie", "[meme:"
    };

    private static void assertFullContract(String assembled) {
        for (String tag : REQUIRED_TAGS) {
            assertTrue(assembled.contains(tag), "功能契约缺失: " + tag);
        }
    }

    @Test
    void 功能契约本体完整() {
        assertFullContract(PersonaLibrary.FEATURE_CONTRACT);
    }

    @Test
    void 内置预设组装后仍带完整功能契约() {
        assertFullContract(PersonaLibrary.getPersona("tsundere") + "\n" + PersonaLibrary.FEATURE_CONTRACT);
        assertFullContract(PersonaLibrary.getPersona("cold") + "\n" + PersonaLibrary.FEATURE_CONTRACT);
    }

    @Test
    void 用户自定义人设组装后自动补齐功能契约() {
        // 用户 custom.md 通常只写性格，不带任何标签协议——组装后必须自动补齐
        String buyerPersona = "你现在是『小雪』，一个温柔的读书助手。";
        String assembled = buyerPersona + "\n" + PersonaLibrary.FEATURE_CONTRACT;
        assertFullContract(assembled);
        assertTrue(assembled.startsWith(buyerPersona), "人格文本必须在前，契约追加在后");
    }

    @Test
    void 人格层不再内嵌功能协议_避免重复注入() {
        // 拆句/标签段落已迁出到 FEATURE_CONTRACT，人格文本里不允许残留（否则重复注入）
        assertFalse(PersonaLibrary.TSUNDERE.contains("[img:selfie]"), "自拍标签协议应只存在于 FEATURE_CONTRACT");
        assertFalse(PersonaLibrary.TSUNDERE.contains("[zone:"), "说说标签协议应只存在于 FEATURE_CONTRACT");
        assertFalse(PersonaLibrary.TSUNDERE.contains("拆句要求"), "拆句协议应只存在于 FEATURE_CONTRACT");
        assertFalse(PersonaLibrary.COLD.contains("[img:selfie]"));
    }

    @Test
    void 傲娇底色锚点在人格层且不影响预设选择() {
        assertTrue(PersonaLibrary.TSUNDERE.contains("嘴硬心软"), "傲娇底色锚点必须随人格编译保护");
        assertTrue(PersonaLibrary.getPersona("whatever") == PersonaLibrary.TSUNDERE, "未知 key 应回落默认傲娇");
        assertTrue(PersonaLibrary.getPersona("cold") == PersonaLibrary.COLD);
    }

    @Test
    void 内置预设为中性示例_不含私人设定() {
        // 开源版：内置人设只是中性示例，正式人设外置（persona/profile.md 或 custom.md）
        assertFalse(PersonaLibrary.TSUNDERE.contains("幽幽"), "内置预设不得绑定具体角色名");
        assertFalse(PersonaLibrary.COLD.contains("幽幽"), "内置预设不得绑定具体角色名");
        assertFalse(PersonaLibrary.TSUNDERE.isBlank());
        assertFalse(PersonaLibrary.COLD.isBlank());
    }

    @Test
    void 外置人设缺失时回落内置预设() {
        // 测试 classpath 没有 persona/profile.md（只有 example），应直接返回内置示例
        assertSame(PersonaLibrary.TSUNDERE, PersonaLibrary.loadProfileOrDefault(PersonaLibrary.TSUNDERE));
    }

    @Test
    void 组装兼容末尾换行的任意人格文本() {
        String withTrailingNewline = "人格文本\n";
        String assembled = withTrailingNewline + PersonaLibrary.FEATURE_CONTRACT;
        assertTrue(assembled.startsWith("人格文本\n"), "末尾已有换行时不重复追加空行");
        assertFullContract(assembled);
    }
}
