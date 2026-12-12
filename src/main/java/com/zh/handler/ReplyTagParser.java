package com.zh.handler;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 回复标记的解析器。
 *
 * <p>模型用方括号标记表达「发自拍/发表情/发空间」等意图，这里把它们从正文剥离出来，
 * 既保证正文干净，也把副作用指令交给调用方逐条执行。
 */
public class ReplyTagParser {

    private static final Pattern SEARCH_IMG_PATTERN = Pattern.compile("\\[search_img[:：]\\s*(.*?)\\]");

    private static final List<String> EMOTIONS = List.of("happy", "angry", "confused", "daily", "sad", "shy", "veryhappy");

    private static final Pattern SELFIE_PATTERN = Pattern.compile("\\[img:selfie[:：]?\\s*(.*?)\\]", Pattern.CASE_INSENSITIVE);

    private static final Pattern MEME_PATTERN = Pattern.compile("\\[meme[:：]?\\s*(.*?)\\]", Pattern.CASE_INSENSITIVE);

    private static final String VOICE_TAG = "[voice]";

    private static final Pattern ZONE_PATTERN = Pattern.compile("\\[zone[:：]?\\s*(.*?)\\]", Pattern.CASE_INSENSITIVE);

    private static final Pattern MOMENT_PATTERN = Pattern.compile("\\[moment[:：]?\\s*(.*?)\\]", Pattern.CASE_INSENSITIVE);

    public ReplyTags parse(String reply) {
        if (reply == null || reply.isEmpty()) {
            return new ReplyTags(null, false, null, false, null, null, false, null, false, null, "", List.of());
        }

        String searchKeyword = null;
        boolean selfie = false;
        String selfieScene = null;
        boolean meme = false;
        String memeContent = null;
        String emotion = null;
        boolean zone = false;
        String zoneContent = null;
        boolean moment = false;
        String momentContent = null;

        List<StringBuilder> partTexts = new ArrayList<>();
        List<Boolean> partVoice = new ArrayList<>();
        partTexts.add(new StringBuilder());
        partVoice.add(false);

        StringBuilder sb = new StringBuilder(reply.length());
        int i = 0;
        while (i < reply.length()) {
            char c = reply.charAt(i);

            if (c == '\n' || c == '\r') {
                sb.append(c);
                // 换行也切段：模型偶尔用换行代替 |，不跟着切会让整段被念成一条语音。
                startNewPart(partTexts, partVoice);
                i++;
                continue;
            }

            if (c == '[') {
                // 逐字符扫而不是整串正则：标签既要被识别，又必须从正文里剔除，
                // 同时还要维护分段边界——replaceAll 做不到后两件事。
                int close = reply.indexOf(']', i);
                if (close > i) {
                    String tag = reply.substring(i, close + 1);
                    if (searchKeyword == null) {
                        Matcher m = SEARCH_IMG_PATTERN.matcher(tag);
                        if (m.matches()) searchKeyword = m.group(1).trim();
                    }
                    if (!selfie) {
                        Matcher sm = SELFIE_PATTERN.matcher(tag);
                        if (sm.matches()) {
                            selfie = true;
                            String sc = sm.group(1).trim();
                            if (!sc.isEmpty()) selfieScene = sc;
                        }
                    }
                    if (!meme) {
                        Matcher mm = MEME_PATTERN.matcher(tag);
                        if (mm.matches()) {
                            meme = true;
                            String mc = mm.group(1).trim();
                            if (!mc.isEmpty()) memeContent = mc;
                        }
                    }
                    if (!zone) {
                        Matcher zm = ZONE_PATTERN.matcher(tag);
                        if (zm.matches()) {
                            zone = true;
                            String zc = zm.group(1).trim();
                            if (!zc.isEmpty()) zoneContent = zc;
                        }
                    }
                    if (!moment) {
                        Matcher mm = MOMENT_PATTERN.matcher(tag);
                        if (mm.matches()) {
                            moment = true;
                            String mc = mm.group(1).trim();
                            if (!mc.isEmpty()) momentContent = mc;
                        }
                    }
                    if (VOICE_TAG.equalsIgnoreCase(tag)) {

                        partVoice.set(partVoice.size() - 1, true);
                    }
                    if (emotion == null) {
                        String inner = tag.substring(1, tag.length() - 1);
                        if (EMOTIONS.contains(inner)) emotion = inner;
                    }
                    i = close + 1;
                    continue;
                }
            }
            if (c == '|') {

                sb.append(c);
                startNewPart(partTexts, partVoice);
                i++;
                continue;
            }
            sb.append(c);
            partTexts.get(partTexts.size() - 1).append(c);
            i++;
        }

        List<ReplySegment> segments = new ArrayList<>(partTexts.size());
        for (int k = 0; k < partTexts.size(); k++) {
            String text = partTexts.get(k).toString().trim();
            if (!text.isEmpty()) {
                segments.add(new ReplySegment(text, partVoice.get(k)));
            }
        }
        boolean anyVoice = segments.stream().anyMatch(ReplySegment::voice);

        String cleanText = sb.toString().trim();

        if (searchKeyword != null) {
            return new ReplyTags(searchKeyword, false, null, false, null, null, zone, zoneContent, moment, momentContent, cleanText, segments);
        }
        if (selfie) {

            return new ReplyTags(null, true, selfieScene, false, null, emotion, zone, zoneContent, moment, momentContent, cleanText, segments);
        }
        if (meme) {
            return new ReplyTags(null, false, null, true, memeContent, emotion, zone, zoneContent, moment, momentContent, cleanText, segments);
        }
        return new ReplyTags(null, false, null, false, null, emotion, zone, zoneContent, moment, momentContent, cleanText, segments);
    }

    private static void startNewPart(List<StringBuilder> partTexts, List<Boolean> partVoice) {
        partTexts.add(new StringBuilder());
        partVoice.add(false);
    }

    public record ReplySegment(String text, boolean voice) {
    }

    public record ReplyTags(String searchKeyword, boolean selfie, String selfieScene,
                            boolean meme, String memeContent, String emotion, boolean zone,
                            String zoneContent, boolean moment, String momentContent,
                            String cleanText, List<ReplySegment> segments) {

        public boolean hasAnyImageTag() {
            return searchKeyword != null || selfie || meme || emotion != null;
        }

        public boolean hasVoice() {
            return segments.stream().anyMatch(ReplySegment::voice);
        }

        public String displayText() {
            if (segments == null || segments.isEmpty()) return cleanText;
            StringBuilder sb = new StringBuilder();
            for (ReplySegment s : segments) {
                if (s.text() == null || s.text().isBlank()) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append(s.text().trim());
            }
            return sb.length() > 0 ? sb.toString() : cleanText;
        }

        public long voiceCount() {
            return segments.stream().filter(ReplySegment::voice).count();
        }
    }
}
