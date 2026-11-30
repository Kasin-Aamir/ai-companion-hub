package com.zh.agent.service;

import com.zh.agent.service.BlogApiClient.WishBrief;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BlogApiClient.parseWishes 单测（铁律⑤，B7）：许愿墙列表响应解析。
 */
class BlogWishParseTest {

    @Test
    void parseWishes_normal() throws Exception {
        String json = """
                {"success":true,"total":2,"page":1,"size":10,"wishes":[
                  {"id":5,"nickname":"小明","content":"世界和平","color":"pink","blessCount":3,"createdAt":"2026-11-07"},
                  {"id":4,"nickname":"小红","content":"天天开心","color":"blue","blessCount":0,"createdAt":"2026-11-06"}
                ]}
                """;
        List<WishBrief> out = BlogApiClient.parseWishes(json);
        assertEquals(2, out.size());
        assertEquals(5, out.get(0).id());
        assertEquals("小明", out.get(0).nickname());
        assertEquals("世界和平", out.get(0).content());
        assertEquals("2026-11-07", out.get(0).createdAt());
        assertEquals("小红", out.get(1).nickname());
    }

    @Test
    void parseWishes_failureReturnsNull() throws Exception {
        assertNull(BlogApiClient.parseWishes("{\"success\":false,\"msg\":\"许愿墙暂不可用\"}"));
    }

    @Test
    void parseWishes_missingWishesReturnsNull() throws Exception {
        assertNull(BlogApiClient.parseWishes("{\"success\":true}"));
    }

    @Test
    void parseWishes_skipsRowsWithoutValidId() throws Exception {
        String json = """
                {"success":true,"wishes":[
                  {"id":7,"nickname":"好的","content":"有id"},
                  {"nickname":"无id","content":"跳过"},
                  {"id":"abc","nickname":"id非数字","content":"跳过"},
                  {"id":0,"nickname":"零id","content":"跳过"}
                ]}
                """;
        List<WishBrief> out = BlogApiClient.parseWishes(json);
        assertEquals(1, out.size());
        assertEquals(7, out.get(0).id());
    }

    @Test
    void parseWishes_nullFieldsTolerated() throws Exception {
        String json = "{\"success\":true,\"wishes\":[{\"id\":3}]}";
        WishBrief w = BlogApiClient.parseWishes(json).get(0);
        assertEquals(3, w.id());
        assertEquals("", w.nickname());
        assertEquals("", w.content());
        assertTrue(w.createdAt().isEmpty());
    }
}
