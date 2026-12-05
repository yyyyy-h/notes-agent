package com.notesagent;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/**
 * 应用入口。
 *
 * <p>当前进度：阶段 3 切片 0（认证与租户隔离）。
 */
@SpringBootApplication
@org.springframework.scheduling.annotation.EnableScheduling
@org.springframework.boot.context.properties.ConfigurationPropertiesScan
public class NotesAgentApplication {

    public static void main(String[] args) {
        SpringApplication.run(NotesAgentApplication.class, args);
    }

    /** 注入时钟，避免代码里散落 Instant.now()，测试可替换。 */
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
