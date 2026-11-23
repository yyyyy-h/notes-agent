package com.notesagent.agent.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import java.io.InputStream;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 跨语言契约测试（Java 侧）。
 *
 * <p>与 Python 的 `tests/test_contract.py` 使用**同一份** schema 与 fixtures。
 * 任何一端改了契约而另一端没跟上，两边都会红——这是双运行时协作的保险丝。
 */
class AgentContractFixtureTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final JsonSchemaFactory FACTORY =
            JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);

    private static JsonSchema rootSchema() throws Exception {
        try (InputStream in = java.nio.file.Files.newInputStream(
                java.nio.file.Path.of("..", "contracts", "agent-v1.schema.json"))) {
            return FACTORY.getSchema(MAPPER.readTree(in));
        }
    }

    private static JsonNode fixture(String name) throws Exception {
        try (InputStream in = java.nio.file.Files.newInputStream(
                java.nio.file.Path.of("..", "contracts", "fixtures", name))) {
            return MAPPER.readTree(in);
        }
    }

    @Test
    @DisplayName("四个共享 fixtures 都能通过同一份 schema（请求与响应双向）")
    void fixturesMatchSharedSchema() throws Exception {
        JsonSchema schema = rootSchema();
        List<String> names = List.of(
                "teach.request.json",
                "judge.request.json",
                "teach.response.ok.json",
                "judge.response.ok.json");

        for (String name : names) {
            Set<ValidationMessage> errors = schema.validate(fixture(name));
            assertThat(errors)
                    .as("%s 不符合契约: %s", name, errors)
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("payload 的 oneOf 能分别校验提案与判定")
    void payloadSubschemas() throws Exception {
        JsonNode schemaNode = MAPPER.valueToTree(
                MAPPER.readTree(java.nio.file.Files.readAllBytes(
                        java.nio.file.Path.of("..", "contracts", "agent-v1.schema.json"))));

        JsonSchema proposal = subschema(schemaNode, "proposal");
        JsonSchema judgement = subschema(schemaNode, "judgement");

        assertThat(proposal.validate(fixture("teach.response.ok.json").get("payload"))).isEmpty();
        assertThat(judgement.validate(fixture("judge.response.ok.json").get("payload"))).isEmpty();
    }

    @Test
    @DisplayName("模型夹带字段/超预算的新术语，两端的契约都必须拒绝")
    void rejectsOversizedOrLeakyPayload() throws Exception {
        JsonNode schemaNode = MAPPER.valueToTree(
                MAPPER.readTree(java.nio.file.Files.readAllBytes(
                        java.nio.file.Path.of("..", "contracts", "agent-v1.schema.json"))));
        JsonSchema proposal = subschema(schemaNode, "proposal");

        JsonNode leaky = MAPPER.readTree("""
                {"explanation":"%s","new_terms":[],"chapters":["越权"]}
                """.formatted("x".repeat(40)));
        assertThat(proposal.validate(leaky)).isNotEmpty();

        JsonNode tooMany = MAPPER.readTree("""
                {"explanation":"%s","new_terms":[{"name":"a"},{"name":"b"},{"name":"c"}]}
                """.formatted("x".repeat(40)));
        assertThat(proposal.validate(tooMany)).isNotEmpty();
    }

    private static JsonSchema subschema(JsonNode root, String name) {
        var node = root.deepCopy();
        var defs = node.get("$defs");
        var target = ((com.fasterxml.jackson.databind.node.ObjectNode) defs.get(name)).deepCopy();
        target.set("$defs", defs);
        return FACTORY.getSchema(target);
    }
}
