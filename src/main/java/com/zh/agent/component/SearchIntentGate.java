package com.zh.agent.component;

import java.util.regex.Pattern;

/**
 * 联网搜索意图闸门（纯逻辑，无 Spring 依赖，单测覆盖——铁律③）。
 * 判断一条用户消息是否值得触发 web_search 工具：
 *  ① 显式搜索指令（"搜一下/查一下/百度"）→ 搜
 *  ② 时效敏感内容（天气/新闻/比分/汇率/放假调休…）→ 搜
 *  其余闲聊不搜（省每条 0.01 元 + 2~3s 延迟）。
 * 误放行的代价极小（多搜一次），漏放的代价是编造，所以关键词宁多勿缺。
 */
public final class SearchIntentGate {

    private SearchIntentGate() {
    }

    /** 显式搜索指令 */
    private static final Pattern EXPLICIT = Pattern.compile(
            "搜(索|一下|一哈)|查(一下|一哈|查看)|帮我查|查查|百度(一下)?|谷歌|必应");

    /** 时效敏感内容 */
    private static final Pattern TIME_SENSITIVE = Pattern.compile(
            // 天气类
            "天气|气温|要下雨|会下雨|下雪吗|台风|空气质量|雾霾"
            // 日期时间类（钟表不联网也知道，但节假日不知道）
            + "|今天几号|今天多少号|几月几号|今天星期几|今天礼拜几|明天星期几|今天几月"
            + "|放假|调休|补班|假期安排|春节是|国庆是|中秋是|端午是"
            // 资讯类
            + "|新闻|热搜|头条|大事|发生了什么|地震|疫情|预警"
            // 比分类
            + "|比分|赛程|赛果|英超|中超|NBA|奥运|世界杯|世俱杯|欧冠"
            // 财经类
            + "|汇率|股价|股市|大盘|基金净值|金价|油价|利率"
            // 文娱类
            + "|上映|票房|首映|演唱会|门票|更新到第几集|完结了吗"
            // 带限定词的最新/最近（避免"最近怎么样"这类寒暄误触）
            + "|最新(一|版|消息|进展|比分|结果|电影|剧|集|新闻)|最近(有什么|有啥|出了|发生|上映|值得看)");

    /**
     * @param msg 用户原始消息
     * @return true=本次回答应启用 web_search
     */
    public static boolean shouldSearch(String msg) {
        if (msg == null || msg.isBlank()) return false;
        String text = msg.trim();
        return EXPLICIT.matcher(text).find() || TIME_SENSITIVE.matcher(text).find();
    }
}
