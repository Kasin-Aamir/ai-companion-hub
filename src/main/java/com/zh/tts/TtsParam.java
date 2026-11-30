package com.zh.tts;

import java.util.regex.Pattern;

/**
 * 语音参数（P5，PLAN §1.6.1 / §5.3）
 * <p>
 * 优先级：模型 {@code BOT_META.tts} 显式值 → {@code PresetMappingTtsEngine} 情绪预设 → 引擎默认值。
 * 本类只负责**承载与校验**，不参与优先级合并（合并见 {@link TtsRequest}）。
 * <p>
 * 校验规则（PLAN §1.6.1，定稿）：
 * <ul>
 *   <li>{@code voice}：只允许 {@code [A-Za-z0-9_-]}，长度 ≤64；非法则**整项丢弃**（置 null，回落引擎默认音色）。</li>
 *   <li>{@code speed} / {@code pitch}：强制 clamp 到 [0.5, 2.0]；非数字视为非法，整项丢弃（回落默认预设）。</li>
 * </ul>
 * 纯函数、无副作用、不依赖 Spring，供单测直接覆盖。
 */
public final class TtsParam {

    /** speed / pitch 合法区间下界（PLAN §10-10 定稿） */
    public static final double MIN_RATE = 0.5;
    /** speed / pitch 合法区间上界 */
    public static final double MAX_RATE = 2.0;
    /** voice 最大长度 */
    public static final int MAX_VOICE_LEN = 64;
    /** voice 白名单字符集：不允许点号、斜杠、空格，杜绝路径注入 */
    private static final Pattern VOICE_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1," + MAX_VOICE_LEN + "}$");

    /** 音色 id；null 表示"未指定"，由下游回落默认值 */
    private final String voice;
    /** 语速倍率；null 表示"未指定" */
    private final Double speed;
    /** 音调倍率；null 表示"未指定" */
    private final Double pitch;

    /** 全 null 的"未指定"参数：语义等同 {@code null}，但免去调用方判空 */
    public static final TtsParam EMPTY = new TtsParam(null, null, null);

    private TtsParam(String voice, Double speed, Double pitch) {
        this.voice = voice;
        this.speed = speed;
        this.pitch = pitch;
    }

    /**
     * 宽松构造：所有字段都做校验，非法项转 null（绝不抛异常）。
     *
     * @param voice 原始音色 id，可为 null / 非法
     * @param speed 原始语速，可为 null
     * @param pitch 原始音调，可为 null
     */
    public static TtsParam of(String voice, Double speed, Double pitch) {
        return new TtsParam(sanitizeVoice(voice), sanitizeRate(speed), sanitizeRate(pitch));
    }

    /** 从实体层 {@code BotMeta.TtsParam} 转换（模型输出 → 运行时参数），全异常吞掉返回 EMPTY */
    public static TtsParam fromMeta(com.zh.entity.BotMeta.TtsParam meta) {
        if (meta == null) {
            return EMPTY;
        }
        return of(meta.getVoice(), meta.getSpeed(), meta.getPitch());
    }

    /** voice 白名单校验：不合法返回 null（整项丢弃，回落引擎默认） */
    static String sanitizeVoice(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return VOICE_PATTERN.matcher(trimmed).matches() ? trimmed : null;
    }

    /**
     * speed / pitch 夹取：null / NaN / 无穷 → null（整项丢弃）；正常值 clamp 到 [0.5, 2.0]。
     * 注意 PLAN §10-10：引擎侧要再夹一次，这里是第一道。
     */
    static Double sanitizeRate(Double raw) {
        if (raw == null || raw.isNaN() || raw.isInfinite()) {
            return null;
        }
        return Math.max(MIN_RATE, Math.min(MAX_RATE, raw));
    }

    public String voice() {
        return voice;
    }

    public Double speed() {
        return speed;
    }

    public Double pitch() {
        return pitch;
    }

    /** 是否完全未指定（三个字段都为 null） */
    public boolean isEmpty() {
        return voice == null && speed == null && pitch == null;
    }

    /**
     * 以本参数为**低优先级**，把 {@code override} 的非 null 字段覆盖上来。
     * 用于"模型显式值 > 情绪预设"的合并。
     */
    public TtsParam override(TtsParam override) {
        if (override == null) {
            return this;
        }
        return new TtsParam(
                override.voice != null ? override.voice : this.voice,
                override.speed != null ? override.speed : this.speed,
                override.pitch != null ? override.pitch : this.pitch);
    }

    @Override
    public String toString() {
        return "TtsParam{voice=" + voice + ", speed=" + speed + ", pitch=" + pitch + "}";
    }
}
