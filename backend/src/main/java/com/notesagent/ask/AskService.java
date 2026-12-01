package com.notesagent.ask;

import com.notesagent.api.ApiException;
import com.notesagent.chat.ConversationRepository;
import com.notesagent.retrieval.Material;
import com.notesagent.study.BudgetValidator;
import com.notesagent.study.FormalNodeMemory;
import com.notesagent.study.LearningPreferenceEvidence;
import com.notesagent.study.PrerequisiteReturnPoints;
import com.notesagent.study.StepRepository;
import com.notesagent.study.TeachingSceneBridge;
import com.notesagent.terms.Term;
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
import org.springframework.stereotype.Service;

/**
 * 答疑：学习途中随时追问，**不推进也不判定**。
 *
 * <p>仍然受两条硬规则约束：术语预算、未定义词。所以答疑回答也不是"随便说"。
 */
@Service
public class AskService {
    public record NodeFacts(String name, String phase, String definition, String explanation,
                            com.notesagent.study.TeachingTask task, FormalNodeMemory.Understanding understanding,
                            PrerequisiteReturnPoints.Point returnPoint, int newTermsRemaining) {}

    public record StudyNode(UUID termId, FormalNodeMemory.Snapshot snapshot, int used, NodeFacts facts) {}
    private final AnswerPort port;
    private final TermRepository terms;
    private final TermIntakeService intake;
    private final StepRepository steps;
    private final BudgetValidator budget;
    private final com.notesagent.retrieval.MaterialService materials;
    private final ConversationRepository conversations;
    private final com.notesagent.study.TeachingTask.Reader tasks;
    private final TeachingSceneBridge scenes;
    private final FormalNodeMemory nodeMemory;
    private final PrerequisiteReturnPoints returnPoints;
    private final LearningPreferenceEvidence learningEvidence;

    public AskService(AnswerPort port, TermRepository terms, TermIntakeService intake,
                      StepRepository steps, BudgetValidator budget,
                      com.notesagent.retrieval.MaterialService materials, ConversationRepository conversations,
                      com.notesagent.study.TeachingTask.Reader tasks, TeachingSceneBridge scenes,
                      FormalNodeMemory nodeMemory, PrerequisiteReturnPoints returnPoints,
                      LearningPreferenceEvidence learningEvidence) {
        this.port = port;
        this.terms = terms;
        this.intake = intake;
        this.steps = steps;
        this.budget = budget;
        this.materials = materials;
        this.conversations = conversations;
        this.tasks = tasks;
        this.scenes = scenes;
        this.nodeMemory = nodeMemory;
        this.returnPoints = returnPoints;
        this.learningEvidence = learningEvidence;
    }

    public Map<String, Object> ask(UUID termId, String question, String mode, UUID conversationId, UUID sourceMessageId) {
        UUID ownerId = TenantContext.require();
        if (conversationId != null && conversations.title(ownerId, conversationId).isEmpty()) {
            throw new ApiException(404, "CONVERSATION_NOT_FOUND", "对话不存在");
        }
        StudyNode node = prepareNode(ownerId, conversationId, termId, null);
        var facts = node.facts();
        String normalizedMode = "deep".equals(mode) ? "deep" : "brief";
        var refs = materials.forQuery(question, 3, conversationId);
        var context = new AnswerPort.Context(facts.definition(), facts.explanation(),
                recentTurns(ownerId, conversationId, question), refs, facts.task(),
                null, facts.understanding(), facts.returnPoint(), termId);
        AnswerPort.Answer answer = port.ask(ownerId, facts.name(), question, facts.newTermsRemaining(), normalizedMode, context);
        return finish(ownerId, conversationId, sourceMessageId, question, normalizedMode, node, answer, refs);
    }

    public StudyNode prepareNode(UUID ownerId, UUID conversationId, UUID termId, String phaseOverride) {
        Term term = terms.findById(ownerId, termId)
                .orElseThrow(() -> new ApiException(404, "TERM_NOT_FOUND", "术语不存在"));
        String display = term.names().stream().filter(Term.Name::canonical)
                .findFirst().map(Term.Name::display)
                .orElseThrow(() -> new ApiException(404, "TERM_NOT_FOUND", "术语没有规范名"));

        int used = steps.findOpen(ownerId, termId)
                .map(StepRepository.OpenStep::newTermCount).orElse(0);
        int remaining = Math.max(0, budget.maxNewTermsPerSegment() - used);

        var understanding = nodeMemory.read(ownerId, conversationId, termId);
        var sessionId = understanding.sessionId();
        var returnPoint = returnPoints.read(ownerId, conversationId, sessionId, termId);
        var scene = scenes.key(ownerId, conversationId, termId).flatMap(scenes::read);
        String explanation = scene.map(TeachingSceneBridge.Scene::explanation)
                .or(() -> conversationId == null ? java.util.Optional.empty()
                        : conversations.lessonExplanation(ownerId, conversationId, termId))
                .or(() -> steps.latestExplanation(ownerId, termId))
                .map(text -> limit(text, 6000)).orElse(null);
        var facts = new NodeFacts(display, phaseOverride == null ? term.status() : phaseOverride,
                term.definition(), explanation,
                scene.map(TeachingSceneBridge.Scene::task).orElseGet(() -> tasks.find(ownerId, conversationId, display)),
                understanding.understanding(), returnPoint, remaining);
        return new StudyNode(termId, understanding, used, facts);
    }

    public String currentPhase(UUID ownerId, UUID termId) {
        return terms.findStatus(ownerId, termId).orElse("");
    }

    public Map<String, Object> finish(UUID ownerId, UUID conversationId, UUID sourceMessageId,
                                      String question, String normalizedMode, StudyNode node,
                                      AnswerPort.Answer answer, List<Material> refs) {
        UUID termId = node.termId();
        String display = node.facts().name();
        int used = node.used();
        var understanding = node.snapshot();
        UUID sessionId = understanding.sessionId();
        var returnPoint = node.facts().returnPoint();
        var correction = answer.correction();
        var preferenceSignal = answer.preferenceSignal();
        var toolRun = answer.toolRun();
        String expandedPrerequisite = toolRun == null ? null : toolRun.expandedPrerequisite();
        if (toolRun != null) refs = mergeReferences(refs, toolRun.materials());
        var nextPoint = returnPoint == null && expandedPrerequisite != null && toolRun.graphMatch()
                ? PrerequisiteReturnPoints.Point.open(question, expandedPrerequisite) : null;
        String resumeQuote = answer.resumeEvidence() == null ? "" : answer.resumeEvidence().strip();
        boolean resume = returnPoint != null && resumeQuote.length() >= 2 && question.contains(resumeQuote);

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
        if (toolRun != null) result.put("toolTrace", toolRun.trace());
        if (answer.usage() != null && answer.usage().isArray()) result.put("usage", answer.usage());
        if (resume && returnPoints.clear(ownerId, conversationId, sessionId, termId, returnPoint)) {
            result.put("resumedOriginalLesson", true);
        } else if (nextPoint != null && returnPoints.save(ownerId, conversationId, sessionId, termId, nextPoint)) {
            result.put("savedReturnPoint", true);
        }
        if (nodeMemory.save(ownerId, conversationId, termId, understanding, sourceMessageId, question, correction)) {
            result.put("nodeCorrectionVersion", understanding.version() + 1);
        }
        learningEvidence.record(ownerId, conversationId, sourceMessageId, question, preferenceSignal);
        return result;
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
