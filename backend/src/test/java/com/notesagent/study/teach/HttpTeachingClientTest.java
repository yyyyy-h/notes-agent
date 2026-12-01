package com.notesagent.study.teach;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.retrieval.Material;
import com.notesagent.goal.PlanPort;
import com.notesagent.study.TeachingTask;
import com.notesagent.terms.Term;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class HttpTeachingClientTest {
    @Test
    void sendsTheAcceptedLessonTaskAndRevisionFeedbackToPython() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var received = new AtomicReference<JsonNode>();
        var mapper = new ObjectMapper();
        server.createContext("/v1/teach", exchange -> {
            try (exchange) {
                received.set(mapper.readTree(exchange.getRequestBody()));
                byte[] response = """
                        {"status":"ok","payload":{"explanation":"知识地图及机制图示例", "new_terms":[]}}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            var preferences = org.mockito.Mockito.mock(com.notesagent.study.LearningPreferences.Store.class);
            var client = new HttpTeachingClient(preferences, "http://127.0.0.1:" + server.getAddress().getPort(), 3);
            var term = new Term(UUID.randomUUID(), UUID.randomUUID(), "比较预期值", "queued", 1,
                    null, null, null, List.of());
            var proposal = client.propose(term, "CAS", 1, "重写提示",
                    List.of(new Material("示例笔记", "比较时共享值已有变化", 0.8)),
                    new TeachingTask("原子计数器", "准备重试", "失败后重读", "重试循环"),
                    List.of(new PlanPort.TermRef("原子性", "confirmed")), List.of("线性化点"));
            assertThat(proposal.explanation()).contains("知识地图", "机制图");
            JsonNode request = received.get();
            assertThat(request.at("/facts/teaching_task/nextUse").asText()).isEqualTo("重试循环");
            assertThat(request.at("/facts/revision_feedback").asText()).isEqualTo("重写提示");
            assertThat(request.at("/facts/materials/0/source").asText()).isEqualTo("示例笔记");
            assertThat(request.at("/facts/anchors/0/name").asText()).isEqualTo("原子性");
            assertThat(request.at("/constraints/max_new_terms").asInt()).isEqualTo(1);
            assertThat(request.at("/constraints/forbidden_terms/0").asText()).isEqualTo("线性化点");
        } finally {
            server.stop(0);
        }
    }
}
