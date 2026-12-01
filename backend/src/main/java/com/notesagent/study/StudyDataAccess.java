package com.notesagent.study;

import com.notesagent.api.ApiException;
import com.notesagent.ask.AnswerPort.PrerequisiteEvidence;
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
    public record NoteData(List<Material> materials) {}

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
        }
    }

    private final ConcurrentHashMap<String, Scope> grants = new ConcurrentHashMap<>();
    private final TermRepository terms;
    private final EdgeRepository edges;
    private final MaterialService materials;

    public StudyDataAccess(TermRepository terms, EdgeRepository edges, MaterialService materials) {
        this.terms = terms;
        this.edges = edges;
        this.materials = materials;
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

    public NoteData notes(String capability, String query) {
        UUID owner = authorize(capability, Purpose.NOTES).owner();
        TenantContext.set(owner);
        try {
            return new NoteData(materials.indexedNotesForQuery(query, 3));
        } finally {
            TenantContext.clear();
        }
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
