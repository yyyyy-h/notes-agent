package com.notesagent.auth;

import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 口令哈希。用 **Argon2id**（1C / N21 已批准）。
 *
 * <p>参数取 Spring Security 的 v5.8 默认档（内存 16MB、迭代 2、并行度 1），
 * 对个人系统是"够用且不至于慢到影响登录体验"的折中。
 *
 * <p>注意：Argon2 的实现在 BouncyCastle 里，所以这是本项目唯一一个密码学三方依赖。
 */
@Component
public class PasswordHasher {

    private final PasswordEncoder encoder = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();

    public String hash(String rawPassword) {
        return encoder.encode(rawPassword);
    }

    public boolean matches(String rawPassword, String storedHash) {
        if (rawPassword == null || storedHash == null) {
            return false;
        }
        return encoder.matches(rawPassword, storedHash);
    }

    /**
     * 用户不存在时也跑一次校验，避免"用户存在/不存在"的响应时间差异被用来枚举账号。
     * 结果永远是 false，调用方不要用它做判断。
     */
    public boolean dummyVerify() {
        encoder.matches("not-a-real-password", encoder.encode("dummy"));
        return false;
    }
}
