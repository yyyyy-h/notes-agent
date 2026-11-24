package com.notesagent.notes;

import com.notesagent.api.ApiException;
import com.notesagent.tenant.TenantAwareJdbc;
import com.notesagent.tenant.TenantContext;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** 笔记图片：上传 / 读取（都受 RLS 保护）。 */
@Service
public class NoteImageService {

    /** 单张上限 5MB，和数据库约束保持一致。 */
    private static final int MAX_BYTES = 5 * 1024 * 1024;

    private static final Set<String> ALLOWED = Set.of(
            "image/png", "image/jpeg", "image/gif", "image/webp");

    private final TenantAwareJdbc tenantJdbc;

    public NoteImageService(TenantAwareJdbc tenantJdbc) {
        this.tenantJdbc = tenantJdbc;
    }

    /** 图片的元信息 + 字节（一次查询拿全）。 */
    public record Stored(UUID id, String mime, byte[] bytes) {
    }

    public UUID store(byte[] bytes, String contentType) {
        UUID ownerId = TenantContext.require();
        String mime = contentType == null ? "" : contentType.toLowerCase();
        if (mime.contains(";")) {
            mime = mime.substring(0, mime.indexOf(';')).trim();
        }
        if (!ALLOWED.contains(mime)) {
            throw new ApiException(400, "UNSUPPORTED_IMAGE_TYPE",
                    "只支持 png / jpeg / gif / webp，当前是：" + mime);
        }
        if (bytes == null || bytes.length == 0) {
            throw new ApiException(400, "EMPTY_IMAGE", "图片是空的");
        }
        if (bytes.length > MAX_BYTES) {
            throw new ApiException(413, "IMAGE_TOO_LARGE",
                    "单张图片不能超过 5MB，当前 " + (bytes.length / 1024) + "KB");
        }
        UUID id = UUID.randomUUID();
        // 用 effectively-final 的局部变量，避免 lambda 捕获可重赋值的变量
        final String storedMime = mime;
        final byte[] storedBytes = bytes;
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "insert into app.note_images (id, owner_id, mime, bytes, byte_size) "
                        + "values (?, ?, ?, ?, ?)",
                id, ownerId, storedMime, storedBytes, storedBytes.length));
        return id;
    }

    public Optional<Stored> load(UUID id) {
        UUID ownerId = TenantContext.require();
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                        "select mime, bytes from app.note_images where id = ? and owner_id = ?",
                        (rs, i) -> new Stored(id, rs.getString("mime"), rs.getBytes("bytes")),
                        id, ownerId)
                .stream().findFirst());
    }
}
