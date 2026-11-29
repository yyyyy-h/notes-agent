# A-note

A-note 是一个个人笔记与学习工作台。你可以直接提问、采用学习路径逐个学节点，也可以从自己的笔记中选一段开始学。

## 当前架构

```mermaid
flowchart LR
    UI["React · 对话、笔记和图谱"] --> J["Java · 鉴权、API、笔记与知识库"]
    J -->|转发教学请求| P["Python · 教学 Workflow 与对话"]
    P --> Planner["规划 Agent"]
    P --> Tutor["节点 Agent"]
    Planner -.-> H["自然对话共享 Harness"]
    Tutor -.-> H
    J --> DB[("PostgreSQL + pgvector")]
    P --> DB
```

- **Java（Spring Boot）**负责用户认证、笔记和附件、术语与图谱，以及用户资料的检索与授权。浏览器通过同一个 Java 入口访问教学服务。
- **Python（FastAPI）**负责模型生成和教学流程。Docker 默认由 Python Workflow 接管学习路径采用、续学、节点推进、复述与掌握确认。Java 仍负责正式首讲的预算校验、图谱录入及知识库查询。
- **PostgreSQL + pgvector**同时承载笔记与教学数据。教学会话、计划版本与掌握证据使用独立的 `teaching_workflow` schema。笔记与教学数据按用户隔离。

## 教学怎么工作

- **规划 Agent**先判断你需要解决什么问题。普通问题可以直接回答，适合系统学习时才安排路径。规划会交代节点为什么现在学、该理解哪条关系、后续用在哪里。
- **节点 Agent**结合当前任务、本节讲解和最近问答，推断你在验证哪一步、卡在哪条关系。正式学习中的答疑发现明确的前置缺口时，可以按需查询一次术语、关系或笔记，再回到原问题。
- 自然对话中，两层共用模型执行与追踪，各自组织上下文。上层保留全局意图、权衡和核心困惑，节点内的追问保留在本节。只有影响后续安排、有用户原话作依据的反馈才回传。
- 采用学习路径后，系统按进度展开讲解。你可以复述后确认，也可以点「我确实懂了」继续。想留笔记时，在对话中说「帮我记笔记」，再决定是否采用草稿。

## 本地启动

需要 Docker 和 Compose。在仓库根目录执行：

```bash
cp .env.docker.example .env.docker
# 在 .env.docker 中填写 LLM_API_KEY（教学）和 EMBEDDING_API_KEY（语义检索）
docker compose --env-file .env.docker up -d --build
```

在 PowerShell 中可用 `Copy-Item .env.docker.example .env.docker` 复制配置。首次部署需要通过管理入口创建账号：

```bash
docker compose --env-file .env.docker exec backend java -jar /app/app.jar \
  --spring.profiles.active=create-user \
  --server.port=0 \
  --create-user.username=demo \
  --create-user.password='<至少 8 位的密码>'
```

打开 [localhost:8080](http://localhost:8080) 登录。密钥保存在本地 `.env.docker`。

## 开发和验证

| 目录 | 内容 |
| --- | --- |
| `frontend/` | React 和 TypeScript 界面 |
| `backend/` | Java 21 服务、数据库迁移、单端口部署 |
| `agent-service/` | Python 3.12 教学服务、Harness、评测 |
| `contracts/` | Java 与 Python 的共享 JSON Schema 和测试样例 |

```bash
bash scripts/verify.sh           # Java 单测、集成测试与打包
bash scripts/verify-agent.sh     # Python 测试与共享契约
bash scripts/verify-frontend.sh  # 前端类型检查、测试与构建
```

- [现行教学与持久层架构](docs/09-教学Agent与持久层架构.md)涵盖服务边界、状态迁移、上下文及评测。
- [教学质量基线](docs/evals/dialogue-quality-v1-baseline.json)记录规划与节点的分项评分。
- [决策台账](docs/00-决策台账.md)和 [早期架构提案](docs/02-架构提案-1A.md)保留历史设计。
