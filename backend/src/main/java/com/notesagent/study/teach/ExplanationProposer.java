package com.notesagent.study.teach;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.agent.context.ContextAssembler;
import com.notesagent.agent.context.ContextAssembler.AssembledContext;
import com.notesagent.agent.context.ContextAssembler.ContextRequest;
import com.notesagent.agent.context.ContextAssembler.Zone;
import com.notesagent.agent.contract.OutputContract;
import com.notesagent.agent.llm.LlmClient;
import com.notesagent.agent.llm.LlmProperties;
import com.notesagent.agent.llm.LlmUnavailableException;
import com.notesagent.agent.trace.TraceRecorder;
import com.notesagent.terms.Term;
import com.notesagent.terms.TermRepository;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 教学讲解生成器（M4 的 proposer 角色）。
 *
 * <p>它是"Agent 那一半"：学习者点"开始学习"，由它生成讲解，
 * 然后交给内核校验（术语预算、未定义词）后才落库。
 *
 * <p>**模型只产出提案**：讲解文本与声明的新术语都必须过内核校验，
 * 不合格会被打回重试——模型的输出永远不能绕过规则。
 */
@Component
@ConditionalOnProperty(name = "llm.enabled", havingValue = "true")
public class ExplanationProposer {

    private static final Logger log = LoggerFactory.getLogger(ExplanationProposer.class);

    /** 提案：讲解文本 + 声明引入的新术语。 */
    public record Proposal(String explanation, List<DeclaredTerm> newTerms) {
    }

    /** 声明的新术语。 */
    public record DeclaredTerm(String name, String definition) {
    }

    private static final String SCHEMA = """
            {
              "type": "object",
              "required": ["explanation", "new_terms"],
              "properties": {
                "explanation": { "type": "string", "minLength": 20 },
                "new_terms": {
                  "type": "array",
                  "maxItems": 2,
                  "items": {
                    "type": "object",
                    "required": ["name"],
                    "properties": {
                      "name": { "type": "string", "minLength": 1 },
                      "definition": { "type": "string" }
                    },
                    "additionalProperties": false
                  }
                }
              },
              "additionalProperties": false
            }
            """;

    private final LlmClient client;
    private final LlmProperties props;
    private final TermRepository terms;
    private final ContextAssembler assembler;
    private final TraceRecorder trace;
    private final ObjectMapper mapper = new ObjectMapper();
    private final OutputContract contract = new OutputContract(SCHEMA);
    private final String systemPrompt;

    public ExplanationProposer(LlmClient client, LlmProperties props, TermRepository terms,
                               ContextAssembler assembler, TraceRecorder trace) {
        this.client = client;
        this.props = props;
        this.terms = terms;
        this.assembler = assembler;
        this.trace = trace;
        this.systemPrompt = read("prompts/proposer-system-v1.md");
    }

    /**
     * 生成讲解提案。
     *
     * @param remainingBudget 本段还能引入几个新术语（由内核计算）
     * @param previousError   上一轮被内核拒绝的原因；null 表示首次尝试
     */
    public Proposal propose(UUID ownerId, UUID termId, int remainingBudget, String previousError) {
        Term term = terms.findById(ownerId, termId).orElseThrow();
        String display = term.names().stream().filter(Term.Name::canonical)
                .findFirst().map(Term.Name::display).orElse(termId.toString());

        List<String> facts = new ArrayList<>();
        facts.add("目标术语：" + display);
        if (term.definition() != null && !term.definition().isBlank()) {
            facts.add("已有定义：" + term.definition());
        }
        facts.add("本段可引入的新术语上限：" + remainingBudget);

        AssembledContext ctx = assembler.assemble(new ContextRequest(
                "proposer",
                systemPrompt,
                "（无 rubric：本角色只负责讲解，不负责判定）",
                facts,
                previousError == null ? List.of() : List.of(previousError),
                List.of()));

        String userPrompt = """
                【Z0 系统约束】
                %s

                【Z2 领域事实】
                %s

                【Z3 上一轮被拒绝的原因（若有）】
                %s
                """.formatted(ctx.zone(Zone.Z0_SYSTEM_RULES), ctx.zone(Zone.Z2_FACTS),
                ctx.zone(Zone.Z3_UNTRUSTED));

        for (int attempt = 0; attempt <= props.getRepairAttempts(); attempt++) {
            long started = System.currentTimeMillis();
            LlmClient.Completion completion;
            try {
                completion = client.complete(systemPrompt, userPrompt);
            } catch (LlmUnavailableException e) {
                throw new IllegalStateException("教学模型不可用：" + e.getMessage(), e);
            }

            List<OutputContract.ContractViolation> violations = contract.validate(completion.text());
            trace.record(new TraceRecorder.InvocationTrace(
                    trace.nextId(), "proposer", "proposer-system", 1, completion.model(),
                    System.currentTimeMillis() - started, completion.tokensIn(),
                    completion.tokensOut(), attempt, 0,
                    List.of(Zone.Z0_SYSTEM_RULES.name(), Zone.Z2_FACTS.name()), !violations.isEmpty()));

            if (violations.isEmpty()) {
                return parse(completion.text());
            }
            log.warn("讲解提案不符合契约（第 {} 次）：{}", attempt + 1, violations);
            userPrompt = userPrompt + "\n\n【上次输出不合法】" + violations
                    + "\n请只输出符合格式的 JSON。";
        }
        throw new IllegalStateException("教学模型输出始终不符合契约");
    }

    private Proposal parse(String text) {
        try {
            JsonNode node = mapper.readTree(text);
            String explanation = node.path("explanation").asText("");
            List<DeclaredTerm> declared = new ArrayList<>();
            node.path("new_terms").forEach(n ->
                    declared.add(new DeclaredTerm(n.path("name").asText(),
                            n.path("definition").isMissingNode() ? null : n.path("definition").asText())));
            return new Proposal(explanation, declared);
        } catch (Exception e) {
            throw new IllegalStateException("讲解提案无法解析: " + e.getMessage(), e);
        }
    }

    private static String read(String resource) {
        try (InputStream in = ExplanationProposer.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("缺少提示词资源: " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("读取提示词失败: " + resource, e);
        }
    }
}
