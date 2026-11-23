package com.notesagent.agent.contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import java.util.List;
import java.util.Set;

/**
 * 输出契约（M4.4）。
 *
 * <p>模型输出必须先过 JSON Schema 强校验，才能进入内核校验（1D §3.2）。
 * **绝不"尽力解析"半残 JSON**：解析失败就是失败，不猜。
 *
 * <p>校验失败时返回违规清单，由调用方决定"修复循环（≤2 次）"还是"判定阻塞"。
 */
public final class OutputContract {

    /** 一条违规。path 用 JSON Pointer 风格，便于回填给模型做修复。 */
    public record ContractViolation(String path, String message) {
        @Override
        public String toString() {
            return path + ": " + message;
        }
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final JsonSchemaFactory FACTORY =
            JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);

    private final JsonSchema schema;

    public OutputContract(String jsonSchema) {
        if (jsonSchema == null || jsonSchema.isBlank()) {
            throw new IllegalArgumentException("schema 不能为空");
        }
        this.schema = FACTORY.getSchema(jsonSchema);
    }

    /**
     * 校验一段文本。
     *
     * @return 违规清单；空表示通过。文本本身不是合法 JSON 也算一条违规（path 为 {@code $}）。
     */
    public List<ContractViolation> validate(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return List.of(new ContractViolation("$", "输出为空"));
        }
        final JsonNode node;
        try {
            node = MAPPER.readTree(rawJson);
        } catch (Exception e) {
            // 不尝试修复：语法错误交给"修复循环"用原文重试，而不是在这里猜
            return List.of(new ContractViolation("$", "不是合法 JSON: " + e.getMessage()));
        }
        Set<ValidationMessage> messages = schema.validate(node);
        return messages.stream()
                .map(m -> new ContractViolation(
                        m.getInstanceLocation() == null ? "$" : m.getInstanceLocation().toString(),
                        m.getMessage()))
                .toList();
    }

    public boolean isValid(String rawJson) {
        return validate(rawJson).isEmpty();
    }
}
