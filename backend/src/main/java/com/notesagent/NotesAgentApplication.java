package com.notesagent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 应用入口。
 *
 * <p>当前阶段：阶段 2 第一刀（空壳可构建可启动）。
 * 此时**故意**不包含：数据库、迁移、任何业务模块（M1–M9）。
 */
@SpringBootApplication
public class NotesAgentApplication {

    public static void main(String[] args) {
        SpringApplication.run(NotesAgentApplication.class, args);
    }
}
