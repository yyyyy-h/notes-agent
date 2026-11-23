package com.notesagent.tools;

import com.notesagent.auth.PasswordHasher;
import com.notesagent.auth.UserRepository;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * 管理入口：创建账号（D9 关闭注册，账号只能这样建）。
 *
 * <p>用法：
 * <pre>
 * java -jar notes-agent-backend.jar \
 *   --spring.profiles.active=create-user \
 *   --create-user.username=alice \
 *   --create-user.password='至少8位'
 * </pre>
 *
 * <p>注意：口令出现在命令行历史里，仅适合本地/个人环境。
 * 生产应改为一次性交互式输入或从密钥管理读取（阶段 4）。
 */
@Component
@Profile("create-user")
public class CreateUserRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(CreateUserRunner.class);

    private final UserRepository users;
    private final PasswordHasher hasher;

    public CreateUserRunner(UserRepository users, PasswordHasher hasher) {
        this.users = users;
        this.hasher = hasher;
    }

    @Override
    public void run(ApplicationArguments args) {
        String username = arg(args, "create-user.username");
        String password = arg(args, "create-user.password");

        if (username == null || password == null || password.length() < 8) {
            System.err.println("用法: --create-user.username=<3-64位> --create-user.password=<至少8位>");
            System.exit(2);
            return;
        }
        if (users.findByUsername(username).isPresent()) {
            System.err.println("账号已存在: " + username);
            System.exit(3);
            return;
        }

        UUID id = UUID.randomUUID();
        users.insert(id, username, hasher.hash(password));
        log.info("已创建账号 {} (id={})，共 {} 个账号", username, id, users.count());
        System.exit(0);
    }

    private String arg(ApplicationArguments args, String name) {
        return args.containsOption(name) && !args.getOptionValues(name).isEmpty()
                ? args.getOptionValues(name).get(0)
                : null;
    }
}
