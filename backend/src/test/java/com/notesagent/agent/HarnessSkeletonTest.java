package com.notesagent.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.notesagent.agent.context.ContextAssembler;
import com.notesagent.agent.context.ContextAssembler.AssembledContext;
import com.notesagent.agent.context.ContextAssembler.ContextRequest;
import com.notesagent.agent.context.ContextAssembler.Zone;
import com.notesagent.agent.contract.OutputContract;
import com.notesagent.agent.eval.EvalRunner;
import com.notesagent.agent.eval.EvalRunner.EvalCase;
import com.notesagent.agent.eval.EvalRunner.EvalReport;
import com.notesagent.agent.prompt.PromptRegistry;
import com.notesagent.agent.prompt.PromptRegistry.PromptNotFoundException;
import com.notesagent.agent.prompt.PromptRegistry.PromptTemplate;
import com.notesagent.agent.tools.ToolGateway;
import com.notesagent.agent.tools.ToolGateway.RejectReason;
import com.notesagent.agent.tools.ToolGateway.ToolInvocation;
import com.notesagent.agent.tools.ToolGateway.ToolRejectedException;
import com.notesagent.agent.tools.ToolGateway.ToolResult;
import com.notesagent.agent.tools.ToolGateway.ToolSpec;
import com.notesagent.agent.trace.TraceRecorder;
import com.notesagent.agent.trace.TraceRecorder.InvocationTrace;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Harness 六块骨架的契约测试。
 *
 * <p>这批测试不碰模型、不碰数据库——它们证明的是**结构约束**已经生效：
 * 模板不可变、分区固定、非法输出被抓、工具只读且限次、评测不撒谎、每次调用都留痕。
 */
class HarnessSkeletonTest {

    @Nested
    @DisplayName("M4.1 提示词注册表")
    class Prompts {

        @Test
        @DisplayName("必须按版本取模板；未注册的版本抛异常")
        void mustReferenceExactVersion() {
            PromptRegistry registry = new PromptRegistry();
            registry.register(new PromptTemplate("judge", 1, "判定 rubric v1", Set.of("rubric")));
            registry.register(new PromptTemplate("judge", 2, "判定 rubric v2", Set.of("rubric")));

            assertThat(registry.get("judge", 1).body()).isEqualTo("判定 rubric v1");
            assertThat(registry.get("judge", 2).body()).isEqualTo("判定 rubric v2");
            assertThat(registry.latestVersion("judge")).isEqualTo(2);

            assertThatThrownBy(() -> registry.get("judge", 3))
                    .isInstanceOf(PromptNotFoundException.class);
        }

        @Test
        @DisplayName("同一版本不可被覆盖（改模板必须新增版本）")
        void versionIsImmutable() {
            PromptRegistry registry = new PromptRegistry();
            registry.register(new PromptTemplate("propose", 1, "正文 A", Set.of()));

            assertThatThrownBy(() ->
                    registry.register(new PromptTemplate("propose", 1, "正文 B", Set.of())))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("不可覆盖");
        }
    }

    @Nested
    @DisplayName("M4.2 上下文装配器")
    class Context {

        @Test
        @DisplayName("分区键恒为 Z0–Z3，且不可信内容被定界包裹")
        void zonesAreFixedAndUntrustedIsDelimited() {
            ContextAssembler assembler = new ContextAssembler();
            AssembledContext ctx = assembler.assemble(new ContextRequest(
                    "judge",
                    "只输出契约字段",
                    "rubric-v1 内容",
                    List.of("术语: 幂等"),
                    List.of("用户的复述文本"),
                    List.of("工具返回的网页摘要")));

            assertThat(ctx.zoneKeys()).containsExactlyInAnyOrder(
                    Zone.Z0_SYSTEM_RULES, Zone.Z1_RUBRIC, Zone.Z2_FACTS, Zone.Z3_UNTRUSTED);

            String z3 = ctx.zone(Zone.Z3_UNTRUSTED);
            assertThat(z3).contains("<<<UNTRUSTED_CONTENT>>>");
            assertThat(z3).contains("<<<END_UNTRUSTED_CONTENT>>>");
            assertThat(z3).contains("用户的复述文本");
            assertThat(z3).contains("工具返回的网页摘要");
        }

        @Test
        @DisplayName("缺 Z0/Z1 视为配置错误，直接拒绝装配")
        void requiresSystemRulesAndRubric() {
            ContextAssembler assembler = new ContextAssembler();
            assertThatThrownBy(() -> assembler.assemble(new ContextRequest(
                    "judge", "  ", "rubric", List.of(), List.of(), List.of())))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Z0");

            assertThatThrownBy(() -> assembler.assemble(new ContextRequest(
                    "judge", "rules", "", List.of(), List.of(), List.of())))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Z1");
        }
    }

    @Nested
    @DisplayName("M4.4 输出契约")
    class Contract {

        private static final String SCHEMA = """
                {
                  "type": "object",
                  "required": ["verdict", "missing_elements"],
                  "properties": {
                    "verdict": { "type": "string", "enum": ["pass", "fail", "blocked"] },
                    "missing_elements": { "type": "array", "items": { "type": "string" } }
                  },
                  "additionalProperties": false
                }
                """;

        @Test
        @DisplayName("合法输出通过")
        void acceptsValidOutput() {
            OutputContract contract = new OutputContract(SCHEMA);
            assertThat(contract.validate("{\"verdict\":\"pass\",\"missing_elements\":[]}")).isEmpty();
        }

        @Test
        @DisplayName("枚举越界、缺字段、多余字段都会被抓住")
        void rejectsSchemaViolations() {
            OutputContract contract = new OutputContract(SCHEMA);
            assertThat(contract.validate("{\"verdict\":\"maybe\",\"missing_elements\":[]}")).isNotEmpty();
            assertThat(contract.validate("{\"verdict\":\"pass\"}")).isNotEmpty();
            assertThat(contract.validate("{\"verdict\":\"pass\",\"missing_elements\":[],\"extra\":1}"))
                    .isNotEmpty();
        }

        @Test
        @DisplayName("非法 JSON 不尝试修复，直接算违规")
        void rejectsMalformedJson() {
            OutputContract contract = new OutputContract(SCHEMA);
            assertThat(contract.validate("好的，我来判断一下：通过")).hasSize(1);
            assertThat(contract.validate("{\"verdict\":\"pass\",")).hasSize(1);
            assertThat(contract.validate("")).hasSize(1);
        }
    }

    @Nested
    @DisplayName("M4.8 工具网关")
    class Tools {

        private ToolGateway gatewayWithOneTool() {
            ToolGateway gateway = new ToolGateway(2);
            gateway.register(
                    new ToolSpec("lookup_term", "查术语定义", true),
                    args -> "{\"term\":\"幂等\",\"definition\":\"...\"}");
            return gateway;
        }

        @Test
        @DisplayName("只读工具可调用，且每次调用都被记录")
        void invokesReadOnlyToolAndLogs() {
            ToolGateway gateway = gatewayWithOneTool();
            ToolResult result = gateway.invoke(new ToolInvocation("lookup_term", "{\"q\":\"幂等\"}", 1));

            assertThat(result.content()).contains("幂等");
            assertThat(gateway.callLog()).hasSize(1);
            assertThat(gateway.toolRounds()).isEqualTo(1);
        }

        @Test
        @DisplayName("非只读工具在注册时就被拒绝（不给以后放开的余地）")
        void rejectsNonReadOnlyToolAtRegistration() {
            ToolGateway gateway = new ToolGateway(2);
            assertThatThrownBy(() ->
                    gateway.register(new ToolSpec("delete_term", "删节点", false), a -> ""))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("只读");
            assertThat(gateway.registeredTools()).isEmpty();
        }

        @Test
        @DisplayName("未注册的工具请求被拒绝")
        void rejectsUnknownTool() {
            ToolGateway gateway = gatewayWithOneTool();
            assertThatThrownBy(() -> gateway.invoke(new ToolInvocation("web_search", "{}", 1)))
                    .isInstanceOfSatisfying(ToolRejectedException.class,
                            e -> assertThat(e.reason()).isEqualTo(RejectReason.UNKNOWN_TOOL));
        }

        @Test
        @DisplayName("往返次数由代码限定，第 3 次被拒")
        void enforcesRoundLimit() {
            ToolGateway gateway = gatewayWithOneTool();
            gateway.invoke(new ToolInvocation("lookup_term", "{}", 1));
            gateway.invoke(new ToolInvocation("lookup_term", "{}", 2));

            assertThatThrownBy(() -> gateway.invoke(new ToolInvocation("lookup_term", "{}", 3)))
                    .isInstanceOfSatisfying(ToolRejectedException.class,
                            e -> assertThat(e.reason()).isEqualTo(RejectReason.ROUND_LIMIT_EXCEEDED));
            assertThat(gateway.toolRounds()).isEqualTo(2);
        }
    }

    @Nested
    @DisplayName("M4.5 评测与回归")
    class Eval {

        @Test
        @DisplayName("空样本集返回 0 准确率，不伪装成满分")
        void emptySetIsZeroNotHundredPercent() {
            EvalReport report = new EvalRunner().run(List.of(), input -> true);
            assertThat(report.total()).isZero();
            assertThat(report.accuracy()).isZero();
        }

        @Test
        @DisplayName("准确率与误判清单可计算")
        void computesAccuracyAndMisjudged() {
            List<EvalCase> cases = List.of(
                    new EvalCase("c1", "正确复述", true, "应通过"),
                    new EvalCase("c2", "漏了前提", false, "应不通过"),
                    new EvalCase("c3", "跑题", false, "应不通过"));

            // 故意做一个"永远通过"的坏判定器：它应该只对 1/3
            EvalReport report = new EvalRunner().run(cases, input -> true);

            assertThat(report.total()).isEqualTo(3);
            assertThat(report.correct()).isEqualTo(1);
            assertThat(report.accuracy()).isBetween(0.333, 0.334);
            assertThat(report.misjudged()).hasSize(2);
        }
    }

    @Nested
    @DisplayName("M4.6 追踪与成本")
    class Trace {

        @Test
        @DisplayName("每次调用留一条轨迹，可按角色聚合")
        void recordsEveryInvocation() {
            TraceRecorder recorder = new TraceRecorder();
            recorder.record(new InvocationTrace(recorder.nextId(), "judge", "judge", 1, "deepseek",
                    120, 800, 60, 0, 0, List.of("Z0_SYSTEM_RULES", "Z1_RUBRIC"), false));
            recorder.record(new InvocationTrace(recorder.nextId(), "propose", "propose", 3, "deepseek",
                    300, 1200, 400, 1, 2, List.of("Z0_SYSTEM_RULES", "Z2_FACTS"), false));

            assertThat(recorder.all()).hasSize(2);
            assertThat(recorder.countByRole("judge")).isEqualTo(1);
            assertThat(recorder.countByRole("propose")).isEqualTo(1);
            assertThat(recorder.totalTokens()).isEqualTo(800 + 60 + 1200 + 400);
            assertThat(recorder.totalRepairAttempts()).isEqualTo(1);
        }
    }
}
