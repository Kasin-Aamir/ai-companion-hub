package com.zh;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling //没它闹钟不会响
@EnableAsync //成就/任务异步评估用
@SpringBootApplication
@MapperScan("com.zh.mapper")
public class SpringBootQQbotApplication {
    public static void main(String[] args) {
        SpringApplication.run(SpringBootQQbotApplication.class, args);
    }
}
