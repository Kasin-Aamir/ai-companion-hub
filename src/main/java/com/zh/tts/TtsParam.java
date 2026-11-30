package com.zh.tts;

import java.util.regex.Pattern;

/**
 * 一次语音合成的参数集合。
 *
 * <p>空参数作为「不发语音」的约定值，让调用方只需判空而不必额外用布尔位标记。
 */
public final class TtsParam {

    public static final double MIN_RATE = 0.5;

    public static final double MAX_RATE = 2.0;

    public static final int MAX_VOICE_LEN = 64;

    private static final Pattern VOICE_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1," + MAX_VOICE_LEN + "}$");

    private final String voice;

    private final Double speed;

    private final Double pitch;

    public static final TtsParam EMPTY = new TtsParam(null, null, null);

    private TtsParam(String voice, Double speed, Double pitch) {
        this.voice = voice;
        this.speed = speed;
        this.pitch = pitch;
    }

    public static TtsParam of(String voice, Double speed, Double pitch) {
        return new TtsParam(sanitizeVoice(voice), sanitizeRate(speed), sanitizeRate(pitch));
    }

    public static TtsParam fromMeta(com.zh.entity.BotMeta.TtsParam meta) {
        if (meta == null) {
            return EMPTY;
        }
        return of(meta.getVoice(), meta.getSpeed(), meta.getPitch());
    }

    static String sanitizeVoice(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return VOICE_PATTERN.matcher(trimmed).matches() ? trimmed : null;
    }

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

    public boolean isEmpty() {
        return voice == null && speed == null && pitch == null;
    }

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
