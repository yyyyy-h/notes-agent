package com.notesagent.auth;

import com.notesagent.api.ApiException;
import com.notesagent.tenant.TenantAwareJdbc;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;

@Service
public class AccountModelKeys {
    public static final String BASE_URL = "https://api.deepseek.com";
    private static final String DEFAULT_MODEL = "deepseek-flash";
    private static final int NONCE_BYTES = 12;
    private final TenantAwareJdbc db;
    private final SecretKeySpec encryptionKey;
    private final String gatewayToken;
    private final SecureRandom random = new SecureRandom();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

    public record Status(boolean available, boolean configured, boolean enabled, String model, String baseUrl) {}
    private record Stored(byte[] encrypted, String model, boolean enabled) {}

    public AccountModelKeys(TenantAwareJdbc db, @Value("${ACCOUNT_KEY_ENCRYPTION_KEY:}") String encryptionKey,
                            @Value("${TEACHING_SCENE_TOKEN:}") String gatewayToken) {
        this.db = db;
        this.gatewayToken = gatewayToken;
        if (!encryptionKey.isBlank() && !encryptionKey.matches("[a-fA-F0-9]{64}")) {
            throw new IllegalArgumentException("ACCOUNT_KEY_ENCRYPTION_KEY 必须是 64 位十六进制字符");
        }
        this.encryptionKey = encryptionKey.isBlank() ? null : new SecretKeySpec(HexFormat.of().parseHex(encryptionKey), "AES");
    }

    public Status status(UUID owner) {
        return db.inTenant(owner, sql -> sql.query("""
                select model, enabled from app.account_deepseek_keys where owner_id = ?
                """, (rs, i) -> new Status(available(), true, rs.getBoolean("enabled"), rs.getString("model"), BASE_URL),
                owner).stream().findFirst().orElseGet(() -> new Status(available(), false, false, DEFAULT_MODEL, BASE_URL)));
    }

    public Status save(UUID owner, String model, boolean enabled, String apiKey) {
        requireAvailable();
        if (apiKey == null || apiKey.isEmpty()) {
            int updated = db.inTenant(owner, sql -> sql.update("""
                    update app.account_deepseek_keys set model = ?, enabled = ? where owner_id = ?
                    """, model, enabled, owner));
            if (updated == 0) throw new ApiException(400, "ACCOUNT_KEY_REQUIRED", "请先填写 DeepSeek API Key");
        } else {
            byte[] encrypted = encrypt(owner, apiKey);
            db.inTenant(owner, sql -> sql.update("""
                    insert into app.account_deepseek_keys(owner_id, encrypted_key, model, enabled) values (?, ?, ?, ?)
                    on conflict (owner_id) do update set encrypted_key = excluded.encrypted_key,
                        model = excluded.model, enabled = excluded.enabled
                    """, owner, encrypted, model, enabled));
        }
        return status(owner);
    }

    public Status delete(UUID owner) {
        db.inTenant(owner, sql -> sql.update("delete from app.account_deepseek_keys where owner_id = ?", owner));
        return status(owner);
    }

    public void test(UUID owner) {
        requireAvailable();
        var stored = read(owner).orElseThrow(() -> new ApiException(400, "ACCOUNT_KEY_REQUIRED", "请先保存 DeepSeek API Key"));
        int status;
        try {
            var request = HttpRequest.newBuilder(URI.create(BASE_URL + "/models")).timeout(Duration.ofSeconds(8))
                    .header("Authorization", "Bearer " + decrypt(owner, stored.encrypted())).GET().build();
            status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw testUnavailable();
        } catch (java.io.IOException error) {
            throw testUnavailable();
        }
        if (status == 401 || status == 403) throw new ApiException(422, "ACCOUNT_KEY_REJECTED", "DeepSeek 未接受此密钥");
        if (status != 200) throw testUnavailable();
    }

    public void forward(HttpHeaders headers, UUID owner) {
        var stored = read(owner).filter(Stored::enabled).orElseThrow(() -> new ApiException(403,
                "ACCOUNT_KEY_REQUIRED", "请在用户中心保存并启用自己的 DeepSeek API Key 后重试。"));
        requireAvailable();
        headers.setBearerAuth(gatewayToken);
        headers.set("X-Owner-Id", owner.toString());
        headers.set("X-Account-DeepSeek-Key", decrypt(owner, stored.encrypted()));
        headers.set("X-Account-DeepSeek-Model", stored.model());
    }

    public void forwardForGraphCleanup(HttpHeaders headers, UUID owner) {
        try {
            forward(headers, owner);
        } catch (ApiException error) {
            if (!"ACCOUNT_KEY_REQUIRED".equals(error.code())) throw error;
        }
    }

    private Optional<Stored> read(UUID owner) {
        return db.inTenant(owner, sql -> sql.query("""
                select encrypted_key, model, enabled from app.account_deepseek_keys where owner_id = ?
                """, (rs, i) -> new Stored(rs.getBytes("encrypted_key"), rs.getString("model"),
                rs.getBoolean("enabled")), owner).stream().findFirst());
    }

    private byte[] encrypt(UUID owner, String value) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] encrypted = crypt(Cipher.ENCRYPT_MODE, owner, nonce, value.getBytes(StandardCharsets.US_ASCII));
        return ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array();
    }

    private String decrypt(UUID owner, byte[] value) {
        return new String(crypt(Cipher.DECRYPT_MODE, owner, Arrays.copyOf(value, NONCE_BYTES),
                Arrays.copyOfRange(value, NONCE_BYTES, value.length)), StandardCharsets.US_ASCII);
    }

    private byte[] crypt(int mode, UUID owner, byte[] nonce, byte[] value) {
        try {
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, encryptionKey, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(owner.toString().getBytes(StandardCharsets.US_ASCII));
            return cipher.doFinal(value);
        } catch (GeneralSecurityException error) {
            throw new ApiException(503, "ACCOUNT_KEY_UNAVAILABLE", "账户密钥暂时不可用");
        }
    }

    private boolean available() { return encryptionKey != null && !gatewayToken.isBlank(); }

    private void requireAvailable() {
        if (!available()) throw new ApiException(503, "ACCOUNT_KEY_DISABLED", "服务器尚未启用自带密钥");
    }

    private static ApiException testUnavailable() {
        return new ApiException(503, "ACCOUNT_KEY_TEST_FAILED", "暂时无法连接 DeepSeek，请稍后重试");
    }
}
