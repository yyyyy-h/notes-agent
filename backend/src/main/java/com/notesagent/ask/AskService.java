package com.notesagent.ask;

import com.notesagent.api.ApiException;
import com.notesagent.chat.ConversationRepository;
import com.notesagent.retrieval.Material;
import com.notesagent.study.BudgetValidator;
import com.notesagent.study.FormalNodeMemory;
import com.notesagent.study.StepRepository;
import com.notesagent.study.TeachingSceneBridge;
import com.notesagent.terms.Term;
import com.notesagent.terms.EdgeRepository;
import com.notesagent.terms.TermIntakeService;
import com.notesagent.terms.TermNameNormalizer;
import com.notesagent.terms.TermRepository;
import com.notesagent.tenant.TenantContext;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * 答疑：学习途中随时追问，**不推进也不判定**。
 *
 * <p>仍然受两条硬规则约束：术语预算、未定义词。所以答疑回答也不是"随便说"。
 */
@Service
public class AskService {
    private static final Logger log = LoggerFactory.getLogger(AskService.class);

    private final AnswerPort port;
    private final TermRepository terms;
    private final TermIntakeService intake;
    private final StepRepository steps;
    private final BudgetValidator budget;
    private final com.notesagent.retrieval.MaterialService materials;
    private final ConversationRepository conversations;
    private final com.notesagent.study.TeachingTask.Reader tasks;
    private final EdgeRepository edges;
    private final TeachingSceneBridge scenes;
    private final FormalNodeMemory nodeMemory;

    public AskService(AnswerPort port, TermRepository terms, TermIntakeService intake,
                      StepRepository steps, BudgetValidator budget,
                      com.notesagent.retrieval.MaterialService materials, ConversationRepository conversations,
                      com.notesagent.study.TeachingTask.Reader tasks, EdgeRepository edges, TeachingSceneBridge scenes,
                      FormalNodeMemory nodeMemory) {
        this.port = port;
        this.terms = terms;
        this.intake = intake;
        this.steps = steps;
        this.budget = budget;
        this.materials = materials;
        this.conversations = conversations;
        this.tasks = tasks;
        this.edges = edges;
        this.scenes = scenes;
        this.nodeMemory = nodeMemory;
    }

    public Map<String, Object> ask(UUID termId, String question, String mode, UUID conversationId, UUID sourceMessageId) {
        UUID ownerId = TenantContext.require();
        if (conversationId != null && conversations.title(ownerId, conversationId).isEmpty()) {
            throw new ApiException(404, "CONVERSATION_NOT_FOUND", "对话不存在");
        }
        Term term = terms.findById(ownerId, termId)
                .orElseThrow(() -> new ApiException(404, "TERM_NOT_FOUND", "术语不存在"));
        String display = term.names().stream().filter(Term.Name::canonical)
                .findFirst().map(Term.Name::display)
                .orElseThrow(() -> new ApiException(404, "TERM_NOT_FOUND", "术语没有规范名"));

        int used = steps.findOpen(ownerId, termId)
                .map(StepRepository.OpenStep::newTermCount).orElse(0);
        int remaining = Math.max(0, budget.maxNewTermsPerSegment() - used);

        String normalizedMode = "deep".equals(mode) ? "deep" : "brief";
        var refs = materials.forQuery(question, 3, conversationId);
        var understanding = nodeMemory.read(ownerId, conversationId, termId);
        var scene = scenes.key(ownerId, conversationId, termId).flatMap(scenes::read);
        String explanation = scene.map(TeachingSceneBridge.Scene::explanation)
                .or(() -> conversationId == null ? java.util.Optional.empty()
                        : conversations.lessonExplanation(ownerId, conversationId, termId))
                .or(() -> steps.latestExplanation(ownerId, termId))
                .map(text -> limit(text, 6000)).orElse(null);
        var context = new AnswerPort.Context(term.definition(), explanation,
                recentTurns(ownerId, conversationId, question), refs,
                scene.map(TeachingSceneBridge.Scene::task).orElseGet(() -> tasks.find(ownerId, conversationId, display)),
                null, understanding.understanding());
        AnswerPort.Answer answer = port.ask(ownerId, display, question, remaining, normalizedMode, context);
        var correction = answer.correction();
        String expandedPrerequisite = null;
        String lookup = answer.lookupPrerequisite() == null ? "" : answer.lookupPrerequisite().strip();
        if (!lookup.isBlank() && lookup.codePointCount(0, lookup.length()) <= 100) {
            try {
                if (!TermNameNormalizer.key(display).equals(TermNameNormalizer.key(lookup))) {
                    var evidence = prerequisiteEvidence(ownerId, termId, display, lookup);
                    var focusedRefs = mergeReferences(refs, materials.forQuery(lookup, 2));
                    var focusedContext = new AnswerPort.Context(context.definition(), context.explanation(),
                            context.history(), focusedRefs, context.teachingTask(), evidence, context.nodeUnderstanding());
                    var focused = port.ask(ownerId, display, question, remaining, normalizedMode, focusedContext);
                    if (!focused.answer().isBlank()) {
                        answer = focused;
                        if (focused.correction() != null) correction = focused.correction();
                        refs = focusedRefs;
                        expandedPrerequisite = lookup;
                    }
                }
            } catch (ApiException e) {
                log.warn("补前置生成失败，使用直接答复：{}", e.code());
            } catch (DataAccessException | IllegalArgumentException e) {
                log.warn("补前置资料不可用，使用直接答复：{}", e.getClass().getSimpleName());
            }
        }

        // 答疑是用户主动追问：预算/未定义词都降级为**警告**，不整段失败
        List<String> warnings = new ArrayList<>();
        int total = used + answer.newTerms().size();
        if (total > budget.maxNewTermsPerSegment()) {
            warnings.add("这段引入了 " + answer.newTerms().size() + " 个新术语，超过每段 "
                    + budget.maxNewTermsPerSegment() + " 个的建议上限");
        }

        // 声明的新术语照常入库并入队（答疑也受规则 3 约束）
        List<String> introduced = new ArrayList<>();
        for (String name : answer.newTerms()) {
            intake.introduce(name, null);
            introduced.add(name);
        }

        // 允许出现的词：① 被学的目标术语 ② 本次声明的新术语 ③ **问题本身提到的术语**
        // ③ 很关键：问"什么是三次握手"，回答里必然出现"三次握手"，
        //    这不是"使用了未解释的术语"，而是"正在解释被问的那个词"。
        Set<String> allowed = new LinkedHashSet<>();
        allowed.add(TermNameNormalizer.key(display));
        for (String name : answer.newTerms()) {
            allowed.add(TermNameNormalizer.key(name));
        }
        String loweredQuestion = question.toLowerCase(Locale.ROOT);
        for (TermRepository.UnconfirmedName name : terms.listUnconfirmedNames(ownerId)) {
            if (loweredQuestion.contains(name.nameKey())) {
                allowed.add(name.nameKey());
            }
        }
        warnings.addAll(undeclaredTerms(ownerId, termId, answer.answer(), allowed));

        Map<String, Object> result = new LinkedHashMap<>(Map.of(
                "termId", termId.toString(),
                "status", "answered",
                "answer", answer.answer(),
                "mode", normalizedMode,
                "newTerms", introduced,
                "warnings", warnings,
                "materials", materials.titles(refs),
                "materialReferences", materials.references(refs)));
        if (expandedPrerequisite != null) result.put("expandedPrerequisite", expandedPrerequisite);
        if (nodeMemory.save(ownerId, conversationId, termId, understanding, sourceMessageId, question, correction)) {
            result.put("nodeCorrectionVersion", understanding.version() + 1);
        }
        return result;
    }

    private AnswerPort.PrerequisiteEvidence prerequisiteEvidence(UUID ownerId, UUID currentTermId,
                                                                 String currentName, String lookup) {
        return terms.findTermIdByNameKey(ownerId, TermNameNormalizer.key(lookup))
                .or(() -> terms.findByLookupKey(ownerId, TermNameNormalizer.lookupKey(lookup))
                        .map(TermRepository.UnconfirmedName::termId))
                .flatMap(id -> terms.findById(ownerId, id))
                .filter(term -> !currentTermId.equals(term.id()))
                .map(term -> {
                    String name = term.names().stream().filter(Term.Name::canonical)
                            .map(Term.Name::display).findFirst().orElse(lookup);
                    List<String> relations = edges.between(ownerId, currentTermId, term.id()).stream()
                            .map(edge -> (edge.from().equals(term.id()) ? name : currentName) + " → "
                                    + (edge.to().equals(term.id()) ? name : currentName)
                                    + "（" + edge.layer() + "/" + edge.typeCode() + "）")
                            .toList();
                    return new AnswerPort.PrerequisiteEvidence(lookup, name,
                            term.definition() == null ? "" : limit(term.definition(), 1000), term.status(), relations);
                })
                .orElseGet(() -> new AnswerPort.PrerequisiteEvidence(lookup, "", "", "", List.of()));
    }

    private static List<Material> mergeReferences(List<Material> initial, List<Material> additional) {
        Map<UUID, Material> unique = new LinkedHashMap<>();
        Stream.concat(initial.stream(), additional.stream()).forEach(m -> unique.putIfAbsent(m.noteId(), m));
        return List.copyOf(unique.values());
    }

    private List<AnswerPort.Turn> recentTurns(UUID ownerId, UUID conversationId, String question) {
        if (conversationId == null) return List.of();
        var turns = conversations.messages(ownerId, conversationId, 20).stream()
                .filter(message -> "you".equals(message.role()) || "agent".equals(message.role()))
                .filter(message -> !message.content().isBlank())
                .toList();
        int end = turns.size();
        if (end > 0 && "you".equals(turns.getLast().role())
                && turns.getLast().content().replaceFirst("^(问|复述)[：:]\\s*", "").strip().equals(question.strip())) {
            end--;
        }
        return turns.subList(Math.max(0, end - 8), end).stream()
                .map(message -> new AnswerPort.Turn(message.role(), limit(message.content(), 800)))
                .toList();
    }

    private static String limit(String text, int max) {
        return text.substring(0, text.offsetByCodePoints(0, Math.min(max, text.codePointCount(0, text.length()))));
    }

    /** 收集"用了但没声明"的已登记术语：**返回警告**，不打断回答。 */
    private List<String> undeclaredTerms(UUID ownerId, UUID objectiveTermId, String text,
                                         Set<String> allowedKeys) {
        List<String> out = new ArrayList<>();
        String lowered = text.toLowerCase(Locale.ROOT);
        for (TermRepository.UnconfirmedName name : terms.listUnconfirmedNames(ownerId)) {
            if (name.termId().equals(objectiveTermId) || allowedKeys.contains(name.nameKey())) {
                continue;
            }
            if (lowered.contains(name.nameKey())) {
                out.add("提到了尚未解释的术语「" + name.display() + "」");
            }
        }
        return out;
    }
}
