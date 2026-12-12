package com.zh.agent.tool;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Map;

final class JsonArgs {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private JsonArgs() {}

    static Map<String, Object> parse(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            Object v = MAPPER.readValue(json, Object.class);
            if (!(v instanceof Map<?, ?> m)) return null;
            @SuppressWarnings("unchecked")
            Map<String, Object> out = (Map<String, Object>) m;
            return out;
        } catch (Exception e) {
            // 解析失败一律返回 null，由调用方决定兜底策略（空参数继续 / 跳过），
            // 不让模型生成的非法 JSON 击穿整条链路。
            return null;
        }
    }
}
