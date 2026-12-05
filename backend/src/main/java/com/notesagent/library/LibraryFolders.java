package com.notesagent.library;

import com.notesagent.api.ApiException;
import com.notesagent.tenant.TenantAwareJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class LibraryFolders {
    public record Folder(UUID id, UUID parentId, String name) {}

    private final TenantAwareJdbc tenant;

    public LibraryFolders(TenantAwareJdbc tenant) {
        this.tenant = tenant;
    }

    public List<Folder> list(UUID owner) {
        return tenant.inTenant(owner, sql -> sql.query("""
                select id, parent_id, name from app.library_folders
                where owner_id = ? order by lower(name), id
                """, LibraryFolders::folder, owner));
    }

    public Folder create(UUID owner, UUID parent, String name) {
        try {
            return tenant.inTenant(owner, sql -> {
                require(sql, owner, parent);
                return sql.queryForObject("""
                        insert into app.library_folders(id, owner_id, parent_id, name)
                        values (?, ?, ?, ?) returning id, parent_id, name
                        """, LibraryFolders::folder, UUID.randomUUID(), owner, parent, validatedName(name));
            });
        } catch (DuplicateKeyException error) {
            throw duplicate();
        }
    }

    public Folder rename(UUID owner, UUID id, String name) {
        try {
            return tenant.inTenant(owner, sql -> sql.query("""
                    update app.library_folders set name = ? where owner_id = ? and id = ?
                    returning id, parent_id, name
                    """, LibraryFolders::folder, validatedName(name), owner, id).stream().findFirst()
                    .orElseThrow(LibraryFolders::missing));
        } catch (DuplicateKeyException error) {
            throw duplicate();
        }
    }

    public void deleteEmpty(UUID owner, UUID id) {
        tenant.inTenant(owner, sql -> {
            if (sql.queryForList("select id from app.library_folders where owner_id = ? and id = ? for update",
                    UUID.class, owner, id).isEmpty()) throw missing();
            boolean hasContents = Boolean.TRUE.equals(sql.queryForObject("""
                    select exists(select 1 from app.library_folders where owner_id = ? and parent_id = ?)
                        or exists(select 1 from app.library_files where owner_id = ? and folder_id = ?)
                    """, Boolean.class, owner, id, owner, id));
            if (hasContents) throw ApiException.conflict("LIBRARY_FOLDER_NOT_EMPTY", "请先移出文件或清空子文件夹");
            sql.update("delete from app.library_folders where owner_id = ? and id = ?", owner, id);
            return null;
        });
    }

    static void require(JdbcTemplate sql, UUID owner, UUID id) {
        if (id != null && sql.queryForList("""
                select id from app.library_folders where owner_id = ? and id = ? for key share
                """, UUID.class, owner, id).isEmpty()) throw missing();
    }

    private static String validatedName(String value) {
        String name = value == null ? "" : value.strip();
        if (name.isEmpty() || name.length() > 80 || name.chars().anyMatch(c -> Character.isISOControl(c) || c == '/' || c == '\\')) {
            throw new ApiException(400, "LIBRARY_FOLDER_NAME", "文件夹名称需为 1 至 80 个字符，且不能包含斜线");
        }
        return name;
    }

    private static Folder folder(ResultSet row, int index) throws SQLException {
        return new Folder(row.getObject("id", UUID.class), row.getObject("parent_id", UUID.class), row.getString("name"));
    }

    private static ApiException duplicate() {
        return ApiException.conflict("LIBRARY_FOLDER_DUPLICATE", "同级已有这个名称的文件夹");
    }

    private static ApiException missing() {
        return new ApiException(404, "LIBRARY_FOLDER_NOT_FOUND", "文件夹不存在");
    }
}
