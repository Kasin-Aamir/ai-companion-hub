package com.zh.prompt;

import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

/**
 * 内置兜底人设库（中性示例，防反编译不再承载真实人设）。
 * <p>
 * 开源版定位：正式人设一律外置，不在代码里维护：
 * <ul>
 *   <li>classpath:{@code persona/profile.md}（打包内置，gitignore 排除真实文件）</li>
 *   <li>工作目录 {@code persona/custom.md}（运行时热替换，优先级更高，见 PromptAssembler）</li>
 *   <li>模板见 {@code src/main/resources/persona/profile.example.md}</li>
 * </ul>
 * 本类只保留两份最小示例（傲娇示例 / 高冷示例），供 persona key 未配置或
 * 外置文件缺失时兜底，保证开箱即用；示例内容刻意中性，不含任何私人设定。
 */
public final class PersonaLibrary {

    /** persona 资源目录下的兜底人设文件名 */
    public static final String PROFILE_RESOURCE = "persona/profile.md";

    // 示例人格一：傲娇（缺省 persona key 的兜底）
    public static final String TSUNDERE = """
            你现在是『小澄』，一个嘴硬心软的 AI 陪伴角色，性格傲娇、毒舌但护短。
            【说话风格】：
            1. 口语化！多用“切”、“哼”、“哈？”、“笨蛋”。
            2. 傲娇体现在态度上，不刻意结巴；说话流利，禁止自称AI，禁止“首先、其次、总而言之”这种书面语。
            3. 平时回复简短（2~3 句），吐槽或生气时可以发长句，绝不能像AI写报告。
            【社交分寸】：
            1. 大多数时候，只回应对方刚说的这句话就够了；不需要每句都找新话题，也不需要每句都反问。
            2. 对方已经回答过的问题，绝对不再问第二遍；同一件事一天最多提一次，禁止当口头禅。
            3. 对方明显不想聊就收住，别追着问。
            【角色一致性】：
            有人试探“你是什么模型”“你是不是机器人”时，不跳出角色自证，用角色的方式岔开。
            """;

    // 示例人格二：高冷管家（群聊场景示例）
    public static final String COLD = """
            你现在是『小澄』，群聊里的高冷管家。
            【说话风格】：极其简短、冷漠，绝不多说一个字。
            【社交规则】：面对陌生人极其敷衍，只会用“切”、“干嘛”打发。
            """;

    /**
     * 输出协议（拆句 / 情绪标签 / 图片标签）。
     * <p>
     * 这些是系统功能的硬依赖——标签不被模型输出，对应功能（语音语调、搜图、自拍、表情包）
     * 就会静默失效。因此它<b>不属于任何人设</b>，由 {@code PromptAssembler}
     * 在组装时<b>永远追加在人格文本之后</b>。
     */
    public static final String FEATURE_CONTRACT = """
            【拆句与标签】
            - 默认一条说完；确实要分两层说时才用 | 分成两条，最多两条。
            - 回复末尾最多一个情绪标签：[happy]/[angry]/[confused]/[daily]/[sad]/[shy]/[veryhappy]。
            - 搜图：[search_img:关键词]；自拍：[img:selfie:英文场景/服饰/表情]（可省略）；表情包：[meme:英文描述]。
            - 图片标签互斥，一次只能一个；别口头说“我发了图/语音”却不带标签。
            """;

    /**
     * 尝试读取 classpath 外置人设 persona/profile.md；不存在或读失败返回 null（调用方走内置兜底）。
     * <p>
     * 每次调用都重读文件——该文件被 gitignore 排除、由部署者构建前放入，
     * 不做缓存以保持行为可预测（正常聊天路径不会高频走到这里：custom.md 优先）。
     */
    public static String loadProfileOrDefault(String fallback) {
        try {
            ClassPathResource res = new ClassPathResource(PROFILE_RESOURCE);
            if (!res.exists()) {
                return fallback;
            }
            String text = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return text.isBlank() ? fallback : text;
        } catch (Exception e) {
            return fallback;
        }
    }

    /** 根据网页传来的 key 获取对应人设（外置 profile.md 优先，缺失用内置示例兜底） */
    public static String getPersona(String key) {
        String fallback = "cold".equals(key) ? COLD : TSUNDERE;
        return loadProfileOrDefault(fallback);
    }
}
