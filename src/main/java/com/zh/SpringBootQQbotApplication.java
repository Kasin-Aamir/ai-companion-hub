package com.zh;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 应用入口。
 *
 * <p>开启定时任务与异步支持，是因为主动消息、提醒扫描与成就结算都依赖调度，
 * 缺任一开关都会让这些功能静默失效。
 */
@EnableScheduling
@EnableAsync
@SpringBootApplication
@MapperScan("com.zh.mapper")
public class SpringBootQQbotApplication {
    public static void main(String[] args) {
        SpringApplication.run(SpringBootQQbotApplication.class, args);
    }
}
