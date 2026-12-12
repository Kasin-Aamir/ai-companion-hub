package com.zh.agent.component;

import java.util.regex.Pattern;

/**
 * 判断一句话是否需要联网检索。
 *
 * <p>用显式指令词和时效性词两类正则兜住绝大多数需求，是「零成本」判定：
 * 不依赖模型调用，命中即查，未命中则交给模型自行决定，避免每句话都付一次分类成本。
 */
public final class SearchIntentGate {

    private SearchIntentGate() {
    }

    private static final Pattern EXPLICIT = Pattern.compile(
            "搜(索|一下|一哈)|查(一下|一哈|查看)|帮我查|查查|百度(一下)?|谷歌|必应");

    private static final Pattern TIME_SENSITIVE = Pattern.compile(

            "天气|气温|要下雨|会下雨|下雪吗|台风|空气质量|雾霾"

            + "|今天几号|今天多少号|几月几号|今天星期几|今天礼拜几|明天星期几|今天几月"
            + "|放假|调休|补班|假期安排|春节是|国庆是|中秋是|端午是"

            + "|新闻|热搜|头条|大事|发生了什么|地震|疫情|预警"

            + "|比分|赛程|赛果|英超|中超|NBA|奥运|世界杯|世俱杯|欧冠"

            + "|汇率|股价|股市|大盘|基金净值|金价|油价|利率"

            + "|上映|票房|首映|演唱会|门票|更新到第几集|完结了吗"

            + "|最新(一|版|消息|进展|比分|结果|电影|剧|集|新闻)|最近(有什么|有啥|出了|发生|上映|值得看)");

    public static boolean shouldSearch(String msg) {
        if (msg == null || msg.isBlank()) return false;
        String text = msg.trim();
        // 显式要求搜索的直接放行；时效性词兜住常见问法。两者都没命中就交给模型自己判断，
        // 不在这里强行拦截——误判成「不用查」比多查一次更伤体验。
        return EXPLICIT.matcher(text).find() || TIME_SENSITIVE.matcher(text).find();
    }
}
