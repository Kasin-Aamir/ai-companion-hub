package com.zh.strategy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 百度图片源。
 *
 * 注意：
 * 1. 直接请求 acjson 会被风控（{"antiFlag":1,"message":"Forbid spider access"}），
 *    必须先访问一次 image.baidu.com 拿到 BAIDUID 等 Cookie 再带上。
 * 2. 部分机房 IP 会被百度直接拉黑，这种情况下无论怎么带 Cookie 都拿不到数据。
 */
public class BaiduSearcher implements ImageSearcher {

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36";

    private final OkHttpClient client;
    private final ObjectMapper mapper = new ObjectMapper();

    public BaiduSearcher(OkHttpClient client) {
        this.client = client;
    }

    @Override
    public List<String> search(String keyword) throws Exception {
        String cookie = fetchCookie();
        String q = URLEncoder.encode(keyword, StandardCharsets.UTF_8);

        String apiUrl = "https://image.baidu.com/search/acjson"
                + "?tn=resultjson_com&ipn=rj&ct=201326592&fp=result&queryWord=" + q
                + "&cl=2&lm=-1&ie=utf-8&oe=utf-8&word=" + q
                + "&istype=2&nc=1&pn=0&rn=30&gsm=1e";

        Request request = new Request.Builder()
                .url(apiUrl)
                .addHeader("User-Agent", UA)
                .addHeader("Referer", "https://image.baidu.com/search/index?tn=baiduimage&word=" + q)
                .addHeader("Accept", "application/json, text/javascript, */*; q=0.01")
                .addHeader("Accept-Language", "zh-CN,zh;q=0.9")
                .addHeader("sec-ch-ua", "\"Chromium\";v=\"125\"")
                .addHeader("sec-ch-ua-mobile", "?0")
                .addHeader("sec-ch-ua-platform", "\"Windows\"")
                .addHeader("X-Requested-With", "XMLHttpRequest")
                .addHeader("Cookie", cookie)
                .build();

        List<String> urls = new ArrayList<>();
        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                return urls;
            }
            JsonNode root = mapper.readTree(response.body().string());
            for (JsonNode node : root.path("data")) {
                if (node.isMissingNode() || node.isNull()) continue;
                String url = node.path("thumbURL").asText("");
                if (url.isEmpty()) {
                    url = node.path("middleURL").asText("");
                }
                if (!url.isEmpty()) {
                    urls.add(url.replace("\\/", "/"));
                }
            }
        }
        return urls;
    }

    /** 先访问首页收集 Cookie，否则 acjson 会直接返回 Forbid spider access */
    private String fetchCookie() {
        try {
            Request request = new Request.Builder()
                    .url("https://image.baidu.com/")
                    .addHeader("User-Agent", UA)
                    .addHeader("Accept-Language", "zh-CN,zh;q=0.9")
                    .build();
            try (Response response = client.newCall(request).execute()) {
                List<String> parts = new ArrayList<>();
                for (String setCookie : response.headers("Set-Cookie")) {
                    int semi = setCookie.indexOf(';');
                    String pair = semi > 0 ? setCookie.substring(0, semi) : setCookie;
                    if (pair.contains("=")) {
                        parts.add(pair.trim());
                    }
                }
                return String.join("; ", parts);
            }
        } catch (Exception e) {
            return "";
        }
    }

    @Override
    public String getName() {
        return "Baidu";
    }
}