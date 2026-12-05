package com.notesagent.notes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.api.ApiException;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class HttpNoteClientTest {
    @Test
    void authenticatesTheGatewayAndRejectsAResultFromAnotherOperation() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID operation = UUID.randomUUID();
        UUID callId = UUID.randomUUID();
        var responseId = new AtomicReference<>(operation);
        var request = new AtomicReference<JsonNode>();
        var authorization = new AtomicReference<String>();
        var requestOwner = new AtomicReference<String>();
        var mapper = new ObjectMapper();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/note", exchange -> {
            try (exchange) {
                request.set(mapper.readTree(exchange.getRequestBody()));
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                requestOwner.set(exchange.getRequestHeaders().getFirst("X-Owner-Id"));
                byte[] response = """
                        {"request_id":"%s","status":"ok","payload":{"title":"线程","body":"讲解草稿"},
                         "tool_trace":{"tool":"prepare_note_draft","version":1,"status":"ok",
                                       "used":true,"callId":"%s","elapsedMs":10},
                         "model_calls":[{"role":"note","tokens_in":160,"tokens_out":40}]}
                        """.formatted(responseId.get(), callId).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            var client = new HttpNoteClient(org.mockito.Mockito.mock(com.notesagent.auth.AccountModelKeys.class), "http://127.0.0.1:" + server.getAddress().getPort(), 3, "test-token");
            var draft = client.generate(owner, operation, "线程", "讲解原文", List.of());
            assertThat(authorization.get()).isEqualTo("Bearer test-token");
            assertThat(requestOwner.get()).isEqualTo(owner.toString());
            assertThat(request.get().path("request_id").asText()).isEqualTo(operation.toString());
            assertThat(draft.toolRun()).isEqualTo(new NotePort.ToolRun(callId, 1, 10));
            assertThat(draft.usage().at("/0/tokens_in").asInt()).isEqualTo(160);

            responseId.set(UUID.randomUUID());
            assertThatThrownBy(() -> client.generate(owner, operation, "线程", "讲解原文", List.of()))
                    .isInstanceOf(ApiException.class).hasMessageContaining("笔记草稿未生成");
        } finally {
            server.stop(0);
        }
    }
}
