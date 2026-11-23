package com.notesagent.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 会话 token 的生成与摘要。
 *
 * <p>规则：**库里只存 SHA-256 摘要**，明文只在登录响应里出现一次。
 * 这样即使数据库被拖走，也无法直接用里面的值冒充会话。
 *
 * <p>token 用 32 字节随机数 + base64url 编码（43 字符），熵足够，无需再加盐——
 * 它是随机值而不是口令，SHA-256 即可（不需要 Argon2 那种抗暴力特性）。
 */
public final class SessionToken {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int TOKEN_BYTES = 32;

    private SessionToken() {
    }

    /** 生成新 token 明文（只返回给客户端一次）。 */
    public static String generate() {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** 计算入库用的摘要。 */
    public static String hash(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] out = digest.digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(out);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JDK 必备算法，走到这里说明运行环境被破坏
            throw new IllegalStateException("JVM 缺少 SHA-256", e);
        }
    }
}
