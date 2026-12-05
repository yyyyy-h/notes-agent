package com.notesagent.study.teach;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.chat.ConversationRepository;
import com.notesagent.chat.DialogueService;
import com.notesagent.chat.UserMemory;
import com.notesagent.goal.PlanPort;
import com.notesagent.study.StudyDataAccess;
import com.notesagent.study.TeachingTask;
import com.notesagent.terms.Term;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.time.ZoneId;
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
        var authorization = new AtomicReference<String>();
        var notesCapability = new AtomicReference<String>();
        server.createContext("/internal/teaching/dialogue", exchange -> {
            try (exchange) {
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                notesCapability.set(exchange.getRequestHeaders().getFirst("X-Study-Data-Capability"));
                received.set(mapper.readTree(exchange.getRequestBody()));
                byte[] response = """
                        {"action":"reply","answer":"先比较预期值，再看这次更新是否成功。", "declaredTerms":[],
                         "materialReferences":[{"title":"实验笔记"}]}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            var preferences = org.mockito.Mockito.mock(com.notesagent.study.LearningPreferences.Store.class);
            var memory = org.mockito.Mockito.mock(UserMemory.class);
            var conversations = org.mockito.Mockito.mock(ConversationRepository.class);
            var client = new HttpTeachingClient(preferences, memory, new StudyDataAccess(null, null, null, null, memory),
                    conversations, null, org.mockito.Mockito.mock(com.notesagent.auth.AccountModelKeys.class), "http://127.0.0.1:" + server.getAddress().getPort(), 3, "test-token");
            var term = new Term(UUID.randomUUID(), UUID.randomUUID(), "比较预期值", "queued", 1,
                    null, null, null, List.of());
            var proposal = client.propose(term, "CAS", 1, "重写提示",
                    new TeachingTask("原子计数器", "准备重试", "失败后重读", "重试循环"),
                    List.of(new PlanPort.TermRef("原子性", "confirmed")), List.of("线性化点"), null, null,
                    new DialogueService.NodeModel("deepseek-v4-pro", false, new BigDecimal("0.7"), "high"),
                    ZoneId.of("Asia/Shanghai"));
            assertThat(proposal.explanation()).startsWith("先比较预期值");
            assertThat(proposal.materialReferences().get(0).path("title").asText()).isEqualTo("实验笔记");
            assertThat(authorization.get()).isEqualTo("Bearer test-token");
            assertThat(notesCapability.get()).isNotBlank();
            JsonNode request = received.get();
            assertThat(request.at("/studyNode/task/nextUse").asText()).isEqualTo("重试循环");
            assertThat(request.at("/firstLesson/revisionFeedback").asText()).isEqualTo("重写提示");
            assertThat(request.at("/firstLesson/anchors/0/name").asText()).isEqualTo("原子性");
            assertThat(request.at("/studyNode/newTermsRemaining").asInt()).isEqualTo(1);
            assertThat(request.at("/firstLesson/forbiddenTerms/0").asText()).isEqualTo("线性化点");
            assertThat(request.at("/nodeModel/model").asText()).isEqualTo("deepseek-v4-pro");
            assertThat(request.at("/nodeModel/temperature").asDouble()).isEqualTo(0.7);
            assertThat(request.path("timeZone").asText()).isEqualTo("Asia/Shanghai");
        } finally {
            server.stop(0);
        }
    }
}
