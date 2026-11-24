package com.notesagent.notes;

import com.notesagent.api.ApiException;
import com.notesagent.tenant.TenantContext;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 笔记服务。
 *
 * <p>越权语义（对应验收剧本 P2 第 6 步）：读取/修改/删除一个**不属于自己**的笔记，
 * 一律按"不存在"处理（404），绝不返回 403——403 会泄露"这个 id 确实存在"。
 */
@Service
public class NoteService {

    private static final int LIST_LIMIT = 100;

    private final NoteRepository notes;

    public NoteService(NoteRepository notes) {
        this.notes = notes;
    }

    public Note create(String title, String body, java.util.UUID notebookId) {
        return create(title, body, notebookId, null);
    }

    public Note create(String title, String body, java.util.UUID notebookId, String bodyFormat) {
        UUID ownerId = TenantContext.require();
        UUID id = UUID.randomUUID();
        notes.insert(id, ownerId, title, body == null ? "" : body, notebookId, bodyFormat);
        return notes.findById(ownerId, id).orElseThrow(() -> notFound());
    }

    public List<Note> list(UUID notebookId, boolean unfiledOnly) {
        UUID ownerId = TenantContext.require();
        return notes.list(ownerId, 200, notebookId, unfiledOnly);
    }

    public List<Note> list() {
        return notes.list(TenantContext.require(), LIST_LIMIT);
    }

    public Note get(UUID id) {
        return notes.findById(TenantContext.require(), id).orElseThrow(NoteService::notFound);
    }

    public Note update(UUID id, String title, String body) {
        return update(id, title, body, null);
    }

    public Note update(UUID id, String title, String body, String bodyFormat) {
        UUID ownerId = TenantContext.require();
        Note existing = notes.findById(ownerId, id).orElseThrow(NoteService::notFound);
        String newTitle = title == null ? existing.title() : title;
        String newBody = body == null ? existing.body() : body;
        int rows = notes.update(ownerId, id, newTitle, newBody, bodyFormat);
        if (rows == 0) {
            throw notFound();
        }
        return notes.findById(ownerId, id).orElseThrow(NoteService::notFound);
    }

    public void move(UUID id, UUID notebookId) {
        UUID ownerId = TenantContext.require();
        if (notes.moveToNotebook(ownerId, id, notebookId) == 0) {
            throw new com.notesagent.api.ApiException(404, "NOTE_NOT_FOUND", "笔记不存在");
        }
    }

    public void delete(UUID id) {
        UUID ownerId = TenantContext.require();
        int rows = notes.softDelete(ownerId, id);
        if (rows == 0) {
            throw notFound();
        }
    }

    private static ApiException notFound() {
        return new ApiException(404, "NOTE_NOT_FOUND", "笔记不存在");
    }
}
