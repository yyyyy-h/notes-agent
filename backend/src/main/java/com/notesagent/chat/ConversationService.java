package com.notesagent.chat;

import com.notesagent.api.ApiException;
import com.notesagent.notes.NoteService;
import com.notesagent.study.SessionService;
import com.notesagent.study.StudyWorkflowClient;
import com.notesagent.study.TeachingSceneBridge;
import com.notesagent.tenant.TenantContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** 多会话：列表、新建、追加消息、重命名、删除。 */
@Service
public class ConversationService {

    private static final int MAX_TITLE = 40;
    private static final int LIST_LIMIT = 100;
    private static final int MESSAGE_LIMIT = 500;

    private final ConversationRepository repo;

    private final NoteService notes;
    private final SessionService sessions;
    private final TeachingSceneBridge teaching;
    private final StudyWorkflowClient workflow;

    public ConversationService(ConversationRepository repo, NoteService notes, SessionService sessions,
                               TeachingSceneBridge teaching, StudyWorkflowClient workflow) {
        this.repo = repo;
        this.notes = notes;
        this.sessions = sessions;
        this.teaching = teaching;
        this.workflow = workflow;
    }

    public Map<String, Object> create(String title, UUID noteId, String excerpt) {
        UUID ownerId = TenantContext.require();
        UUID id = UUID.randomUUID();
        String t = (title == null || title.isBlank()) ? "新对话" : title.trim();
        if (noteId == null && excerpt == null) {
            repo.insert(ownerId, id, truncate(t));
        } else {
            if (noteId == null || excerpt == null || excerpt.isBlank()) {
                throw new ApiException(400, "INVALID_NOTE_SOURCE", "请选择笔记正文");
            }
            var note = notes.get(noteId);
            if (!"active".equals(note.status())) {
                throw new ApiException(404, "NOTE_NOT_FOUND", "笔记不存在");
            }
            t = "学习：" + note.title();
            repo.insertFromNote(ownerId, id, truncate(t), noteId, excerpt.strip());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", id.toString());
        body.put("title", truncate(t));
        return body;
    }

    public Map<String, Object> list() {
        UUID ownerId = TenantContext.require();
        List<Map<String, Object>> items = repo.list(ownerId, LIST_LIMIT).stream()
                .map(c -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", c.id().toString());
                    m.put("title", c.title());
                    m.put("updatedAt", c.updatedAt());
                    m.put("messageCount", c.messageCount());
                    return m;
                })
                .toList();
        return Map.of("items", items, "total", items.size());
    }

    /** 对话详情（含学习状态），切回对话时用它恢复进度。 */
    public Map<String, Object> detail(UUID conversationId) {
        UUID ownerId = TenantContext.require();
        String title = repo.title(ownerId, conversationId)
                .orElseThrow(() -> new ApiException(404, "CONVERSATION_NOT_FOUND", "对话不存在"));
        var state = repo.studyState(ownerId, conversationId).orElse(
                new ConversationRepository.StudyState(null, null));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", conversationId.toString());
        body.put("title", title);
        body.put("currentSessionId", state.sessionId() == null ? null : state.sessionId().toString());
        body.put("lastRecitationId",
                state.recitationId() == null ? null : state.recitationId().toString());
        body.put("noteSource", repo.noteSource(ownerId, conversationId).orElse(null));
        return body;
    }

    public void updatePlan(UUID conversationId, UUID messageId, String state, UUID sessionId) {
        if (workflow.enabled() && "done".equals(state) && sessionId != null) {
            workflow.adopt(conversationId, messageId, sessionId);
            return;
        }
        UUID ownerId = TenantContext.require();
        if (sessionId != null) {
            sessions.get(sessionId);
        }
        if (!repo.updatePlan(ownerId, conversationId, messageId, state, sessionId)) {
            throw new ApiException(409, "PLAN_NOT_PENDING", "路径已处理或已不存在，请刷新对话");
        }
        if ("done".equals(state) && sessionId != null) {
            repo.acceptedPlanVersion(ownerId, conversationId, sessionId, messageId)
                    .ifPresent(plan -> teaching.savePlan(ownerId, conversationId, plan));
        }
    }

    /** 更新对话级学习状态（只覆盖传入的字段）。 */
    public Map<String, Object> updateStudyState(UUID conversationId, UUID sessionId, UUID recitationId) {
        UUID ownerId = TenantContext.require();
        repo.title(ownerId, conversationId)
                .orElseThrow(() -> new ApiException(404, "CONVERSATION_NOT_FOUND", "对话不存在"));
        repo.setStudyState(ownerId, conversationId, sessionId, recitationId);
        return detail(conversationId);
    }

    public Map<String, Object> messages(UUID conversationId) {
        UUID ownerId = TenantContext.require();
        repo.title(ownerId, conversationId)
                .orElseThrow(() -> new ApiException(404, "CONVERSATION_NOT_FOUND", "对话不存在"));
        List<Map<String, Object>> items = repo.messages(ownerId, conversationId, MESSAGE_LIMIT).stream()
                .map(m -> {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("id", m.id().toString());
                    out.put("role", m.role());
                    out.put("content", m.content());
                    out.put("meta", m.meta());
                    out.put("createdAt", m.createdAt());
                    return out;
                })
                .toList();
        return Map.of("items", items, "total", items.size());
    }

    /** 追加一条消息；对话标题会在第一条用户消息时自动生成。 */
    public Map<String, Object> append(UUID conversationId, String role, String content, String metaJson) {
        UUID ownerId = TenantContext.require();
        String currentTitle = repo.title(ownerId, conversationId)
                .orElseThrow(() -> new ApiException(404, "CONVERSATION_NOT_FOUND", "对话不存在"));

        String normalizedRole = switch (role == null ? "" : role) {
            case "you", "agent", "system", "plan" -> role;
            default -> throw new ApiException(400, "BAD_ROLE", "未知的消息角色: " + role);
        };
        if (content == null || content.isBlank()) {
            throw new ApiException(400, "EMPTY_MESSAGE", "消息内容不能为空");
        }

        UUID id = UUID.randomUUID();
        repo.appendMessage(ownerId, conversationId, id, normalizedRole, content, metaJson);

        // 默认标题 + 第一条用户消息 → 用它当标题
        if ("新对话".equals(currentTitle) && "you".equals(normalizedRole)) {
            repo.rename(ownerId, conversationId, truncate(content.trim()));
        }
        return Map.of("id", id.toString());
    }

    public Map<String, Object> rename(UUID conversationId, String title) {
        UUID ownerId = TenantContext.require();
        repo.title(ownerId, conversationId)
                .orElseThrow(() -> new ApiException(404, "CONVERSATION_NOT_FOUND", "对话不存在"));
        if (title == null || title.isBlank()) {
            throw new ApiException(400, "EMPTY_TITLE", "标题不能为空");
        }
        repo.rename(ownerId, conversationId, truncate(title.trim()));
        return Map.of("id", conversationId.toString(), "title", truncate(title.trim()));
    }

    public void delete(UUID conversationId) {
        UUID ownerId = TenantContext.require();
        if (!repo.delete(ownerId, conversationId)) {
            throw new ApiException(404, "CONVERSATION_NOT_FOUND", "对话不存在");
        }
    }

    private static String truncate(String s) {
        return s.length() <= MAX_TITLE ? s : s.substring(0, MAX_TITLE);
    }
}
