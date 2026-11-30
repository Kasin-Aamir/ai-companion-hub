package com.zh.controller;

import com.zh.service.HealthCheckService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 健康检查接口。
 */
@RestController
public class HealthCheckController {

    private final HealthCheckService service;

    public HealthCheckController(HealthCheckService service) {
        this.service = service;
    }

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
