package com.zh.controller;

import com.zh.service.HealthCheckService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 后台体检接口（§15.5）：GET /api/admin/healthcheck → 五依赖存活一览。
 * 走 /api/admin/** 鉴权；探针内部吞异常，接口自身永不 500（体检不为"坏"添堵）。
 */
@RestController
public class HealthCheckController {

    private final HealthCheckService service;

    public HealthCheckController(HealthCheckService service) {
        this.service = service;
    }

    /**
     * 显式写参数-free 的只读接口；返回 {ok, totalMs, items:[{name,ok,detail,ms}]}。
     * <p>2026-11-16 线上事故：ProGuard 混淆后 record 组件名被改成 a/b/c，Jackson 无法按
     * 原字段名序列化（线上该接口 500）。故此处不直接返回 record，统一转成显式 Map，
     * 保证混淆/未混淆两种构建的 JSON 结构一致。
     */
    @GetMapping("/api/admin/healthcheck")
    public Map<String, Object> healthcheck() {
        HealthCheckService.Report r = service.check();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", r.ok());
        out.put("totalMs", r.totalMs());
        List<Map<String, Object>> items = new ArrayList<>(r.items().size());
        for (HealthCheckService.Item it : r.items()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", it.name());
            m.put("ok", it.ok());
            m.put("detail", it.detail());
            m.put("ms", it.ms());
            m.put("optional", it.optional());
            items.add(m);
        }
        out.put("items", items);
        return out;
    }
}
