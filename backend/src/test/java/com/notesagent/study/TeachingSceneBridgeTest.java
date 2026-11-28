package com.notesagent.study;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.chat.ConversationRepository.AcceptedPlan;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class TeachingSceneBridgeTest {
    @Test
    void restoresMissingPlanAndPrefersTheStoredVersionOnTheNextRead() throws Exception {
        var owner = UUID.randomUUID();
        var conversation = UUID.randomUUID();
        var session = UUID.randomUUID();
        var version = UUID.randomUUID();
        var path = "/internal/teaching/plans/" + conversation + "/" + session + "/" + version;
        var received = new AtomicReference<String>();
        var stored = new AtomicBoolean();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(path, exchange -> {
            try (exchange) {
                if (!owner.toString().equals(exchange.getRequestHeaders().getFirst("X-Owner-Id"))
                        || !"Bearer test-token".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(401, -1);
                } else if ("PUT".equals(exchange.getRequestMethod())) {
                    received.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    stored.set(true);
                    exchange.sendResponseHeaders(204, -1);
                } else if (!stored.get()) {
                    exchange.sendResponseHeaders(404, -1);
                } else {
                    byte[] response = received.get().getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                }
            }
        });
        server.start();
        try {
            var bridge = new TeachingSceneBridge(null, null,
                    "http://127.0.0.1:" + server.getAddress().getPort(), true, "test-token");
            var original = new AcceptedPlan(version, session, "{\"goal\":\"counter\"}");
            var mapper = new ObjectMapper();
            assertThat(bridge.resolvePlan(owner, conversation, original)).isEqualTo(original.json());
            assertThat(mapper.readTree(received.get()).path("plan").isObject()).isTrue();
            var differentLocalCopy = new AcceptedPlan(version, session, "{\"goal\":\"queue\"}");
            assertThat(bridge.resolvePlan(owner, conversation, differentLocalCopy)).isEqualTo(original.json());
        } finally {
            server.stop(0);
        }
    }
}
