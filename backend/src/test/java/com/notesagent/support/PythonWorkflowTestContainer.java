package com.notesagent.support;

import java.nio.file.Path;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;

/** Runs the actual Python Workflow and database rules with a deterministic model. */
public final class PythonWorkflowTestContainer {
    private static final String TOKEN = "workflow-test-gateway";

    private static final class Runtime {
        static final GenericContainer<?> AGENT = start();
    }

    private PythonWorkflowTestContainer() {}

    public static void registerProperties(DynamicPropertyRegistry registry) {
        PostgresTestContainer.registerProperties(registry);
        var agent = Runtime.AGENT;
        registry.add("agent.base-url", () -> "http://" + agent.getHost() + ":" + agent.getMappedPort(8001));
        registry.add("TEACHING_SCENE_TOKEN", () -> TOKEN);
        registry.add("ACCOUNT_KEY_ENCRYPTION_KEY", () -> "ab".repeat(32));
    }

    private static GenericContainer<?> start() {
        Path root = PostgresTestContainer.repositoryRoot();
        Path source = root.resolve("agent-service");
        var image = new ImageFromDockerfile()
                .withFileFromPath("requirements.txt", source.resolve("requirements.txt"))
                .withFileFromPath("app", source.resolve("app"))
                .withFileFromPath("contracts", root.resolve("contracts"))
                .withFileFromString("test_runtime.py", """
                        import json
                        from app.main import app
                        from app.provider import Completion, DeepSeekProvider, LlmUnavailable

                        class Model:
                            model = "workflow-test"
                            def complete(self, system, text):
                                if "模拟模型断线" in text:
                                    raise LlmUnavailable("test")
                                if "模拟格式错误" in text:
                                    return Completion("invalid")
                                missing = ["M2"] if "模拟缺少边界" in text else []
                                return Completion(json.dumps({
                                    "passed": True, "mandatory_missing": missing,
                                    "bonus_missing": ["B1"], "feedback": "test",
                                }))

                        DeepSeekProvider.complete = lambda self, system, text, **kwargs: Model().complete(system, text)
                        """)
                .withFileFromString("Dockerfile", """
                        FROM python:3.12-slim
                        WORKDIR /app
                        COPY requirements.txt .
                        RUN pip install --no-cache-dir -r requirements.txt
                        COPY app ./app
                        COPY contracts /contracts
                        COPY test_runtime.py .
                        CMD ["uvicorn","test_runtime:app","--host","0.0.0.0","--port","8001"]
                        """);
        var agent = new GenericContainer<>(image).withNetwork(PostgresTestContainer.NETWORK)
                .withExposedPorts(8001).withEnv("TEACHING_DB_HOST", "workflow-db")
                .withEnv("TEACHING_DB_PASSWORD", PostgresTestContainer.WORKFLOW_PASSWORD)
                .withEnv("TEACHING_SCENE_TOKEN", TOKEN)
                .waitingFor(Wait.forHttp("/v1/health"));
        agent.start();
        return agent;
    }
}
