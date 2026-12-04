package com.notesagent.study;

import com.notesagent.api.ApiException;
import com.notesagent.ask.AnswerPort.PrerequisiteEvidence;
import com.notesagent.chat.UserMemory;
import com.notesagent.notes.NoteRepository;
import com.notesagent.embedding.NoteDateRange;
import com.notesagent.goal.PlanPort;
import com.notesagent.retrieval.Material;
import com.notesagent.retrieval.MaterialService;
import com.notesagent.tenant.TenantContext;
import com.notesagent.terms.EdgeRepository;
import com.notesagent.terms.Term;
import com.notesagent.terms.TermNameNormalizer;
import com.notesagent.terms.TermRepository;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;

@Service
public class StudyDataAccess {
    private enum Purpose { PREREQUISITE, PLANNING, NOTES }
    private record Scope(UUID owner, UUID node, Purpose purpose) {}
    public record PrerequisiteData(PrerequisiteEvidence evidence, List<Material> materials) {}
    public record PlanningData(String goal, List<PlanPort.TermRef> terms, List<PlanPort.EdgeRef> dependencies) {}
    public record NoteData(List<Material> materials, boolean hasMore, List<java.util.Map<String, Object>> recentMemory) {}
    public record NoteRead(UUID noteId, Integer offset, String focus) {}
    public record NotePage(UUID noteId, String source, String text, int offset, int totalChars, boolean truncated) {}
    private record ReadScope(UUID owner, Set<UUID> notes, boolean personal) {}

    public final class Grant implements AutoCloseable {
        private final String token;

        private Grant(Scope scope) {
            token = UUID.randomUUID() + "." + UUID.randomUUID();
            grants.put(token, scope);
        }

        public String token() {
            return token;
        }

        @Override
        public void close() {
            grants.remove(token);
            noteReads.remove(token);
        }
    }

    private final ConcurrentHashMap<String, Scope> grants = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ReadScope> noteReads = new ConcurrentHashMap<>();
    private final TermRepository terms;
    private final EdgeRepository edges;
    private final MaterialService materials;
    private final NoteRepository notes;
    private final UserMemory memory;

    public StudyDataAccess(TermRepository terms, EdgeRepository edges, MaterialService materials,
                           NoteRepository notes, UserMemory memory) {
        this.terms = terms;
        this.edges = edges;
        this.materials = materials;
        this.notes = notes;
        this.memory = memory;
    }

    public Grant allowPrerequisite(UUID owner, UUID node) {
        return new Grant(new Scope(owner, node, Purpose.PREREQUISITE));
    }

    public Grant allowPlanning(UUID owner) {
        return new Grant(new Scope(owner, null, Purpose.PLANNING));
    }

    public Grant allowNotes(UUID owner) {
        return new Grant(new Scope(owner, null, Purpose.NOTES));
    }

    private Scope authorize(String token, Purpose purpose) {
        Scope scope = token == null ? null : grants.get(token);
        if (scope == null || scope.purpose() != purpose || !grants.remove(token, scope)) {
            throw ApiException.unauthorized("学习资料访问已失效");
        }
        return scope;
    }

    public PrerequisiteData prerequisite(String capability, String query) {
        Scope scope = authorize(capability, Purpose.PREREQUISITE);
        UUID owner = scope.owner();
        Term node = scope.node() == null ? null : terms.findById(owner, scope.node()).orElse(null);
        String currentName = name(node, "");
        var evidence = resolve(owner, query)
                .filter(id -> !id.equals(scope.node()))
                .flatMap(id -> terms.findById(owner, id))
                .map(term -> {
                    String label = name(term, query);
                    var relations = node == null ? List.<String>of() : edges.between(owner, node.id(), term.id()).stream()
                            .map(edge -> (edge.from().equals(term.id()) ? label : currentName) + " → "
                                    + (edge.to().equals(term.id()) ? label : currentName)
                                    + "（" + edge.layer() + "/" + edge.typeCode() + "）").toList();
                    String definition = term.definition() == null ? "" : term.definition();
                    definition = definition.substring(0, definition.offsetByCodePoints(0,
                            Math.min(1000, definition.codePointCount(0, definition.length()))));
                    return new PrerequisiteEvidence(query, label, definition, term.status(), relations);
                }).orElseGet(() -> new PrerequisiteEvidence(query, "", "", "", List.of()));
        TenantContext.set(owner);
        try {
            return new PrerequisiteData(evidence, materials.forQuery(query, 2));
        } finally {
            TenantContext.clear();
        }
    }

    public PlanningData planning(String capability, String query) {
        UUID owner = authorize(capability, Purpose.PLANNING).owner();
        var target = resolve(owner, query);
        if (target.isEmpty()) return new PlanningData(query, List.of(), List.of());
        var rows = edges.prerequisitesOf(owner, target.get());
        var refs = new LinkedHashMap<UUID, PlanPort.TermRef>();
        for (UUID id : Stream.concat(Stream.of(target.get()),
                rows.stream().flatMap(edge -> Stream.of(edge.from(), edge.to()))).distinct().toList()) {
            terms.findById(owner, id).ifPresent(term -> {
                String label = name(term, "");
                if (!label.isBlank()) refs.put(id, new PlanPort.TermRef(label, term.status()));
            });
        }
        var dependencies = rows.stream().filter(edge -> refs.containsKey(edge.from()) && refs.containsKey(edge.to()))
                .map(edge -> new PlanPort.EdgeRef(refs.get(edge.from()).name(), refs.get(edge.to()).name(), edge.typeCode()))
                .distinct().toList();
        return new PlanningData(query, List.copyOf(refs.values()), dependencies);
    }

    public NoteData notes(String capability, String query, NoteDateRange range, Integer count, boolean personal,
                          java.time.LocalDate lastDay, java.time.LocalDate firstDay) {
        UUID owner = authorize(capability, Purpose.NOTES).owner();
        TenantContext.set(owner);
        try {
            boolean dateOnly = query == null || query.isBlank();
            int limit = count != null ? count : (dateOnly ? 20 : 3);
            var hits = personal ? materials.personalNotes(range, limit + 1)
                    : materials.indexedNotesForQuery(query, limit + 1, range);
            var returned = hits.stream().limit(limit).toList();
            noteReads.put(capability, new ReadScope(owner, returned.stream().map(Material::noteId)
                    .collect(java.util.stream.Collectors.toUnmodifiableSet()), personal));
            var recent = personal ? memory.confirmedRecent(owner, lastDay).stream()
                    .filter(entry -> !entry.observedOn().isBefore(firstDay)).limit(10)
                    .map(UserMemory::agentContext).toList() : List.<java.util.Map<String, Object>>of();
            return new NoteData(returned, hits.size() > limit, recent);
        } finally {
            TenantContext.clear();
        }
    }

    public List<NotePage> readNotes(String capability, List<NoteRead> requests) {
        ReadScope scope = capability == null ? null : noteReads.remove(capability);
        if (scope == null || requests.stream().anyMatch(read -> !scope.notes().contains(read.noteId()))) {
            throw ApiException.unauthorized("只能查看本次检索返回的笔记");
        }
        return requests.stream().map(read -> notes.findById(scope.owner(), read.noteId())
                .filter(note -> "active".equals(note.status()) && (!scope.personal() || memory.allowsPersonalNote(note)))
                .map(note -> {
                    String text = org.springframework.web.util.HtmlUtils.htmlUnescape(
                            note.body().replaceAll("<[^>]*>", " ")).strip();
                    int total = text.codePointCount(0, text.length());
                    int start = Math.min(total, read.offset() == null ? 0 : read.offset());
                    if (read.focus() != null && !read.focus().isBlank()) {
                        int match = text.indexOf(read.focus().strip());
                        if (match >= 0) start = Math.max(0, text.codePointCount(0, match) - 300);
                    }
                    int end = Math.min(total, start + 4000);
                    return new NotePage(note.id(), note.title(), text.substring(text.offsetByCodePoints(0, start),
                            text.offsetByCodePoints(0, end)), start, total, start > 0 || end < total);
                })).flatMap(Optional::stream).toList();
    }

    private Optional<UUID> resolve(UUID owner, String query) {
        return terms.findTermIdByNameKey(owner, TermNameNormalizer.key(query))
                .or(() -> terms.findByLookupKey(owner, TermNameNormalizer.lookupKey(query))
                        .map(TermRepository.UnconfirmedName::termId));
    }

    private static String name(Term term, String fallback) {
        return term == null ? fallback : term.names().stream().filter(Term.Name::canonical)
                .map(Term.Name::display).findFirst().orElse(fallback);
    }
}
