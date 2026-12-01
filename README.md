# A-note

A-note 是一个个人笔记与学习工作台。你可以直接提问、采用学习路径逐个学节点，也可以从自己的笔记中选一段开始学。

## 从哪里开始

| 你想做什么 | 可以这样开始 |
| --- | --- |
| 弄清眼前的问题 | 在对话中问「为什么 Agent 有了长期记忆，还需要管理上下文窗口？」Agent 可以直接解释，你可以顺着答案继续追问。 |
| 系统学一个主题 | 说「我想系统学上下文工程」。查看路径卡中的顺序、前置关系和各节点用途，采用后开始学习。 |
| 从自己的笔记继续学 | 在笔记正文中选中一段，点击「学习选中内容」。对话带上这段原文，并保留回到笔记的入口。 |
| 把一段讲解留下来 | 正式学习时在对话中说「帮我记笔记」。查看草稿，决定是否采用。 |

## 笔记、图谱和复盘

- **笔记工作台**支持笔记本分类和全屏编辑。自由文本框可拖动和调宽，图片可拖放、缩放或右键删除，画笔可以在文字和图片上做标注。
- **资料检索**在配置嵌入服务后，为笔记建立向量索引。教学可以引用当前用户的相关笔记作为参考，讲解中出现的参考链接可回到原文。
- **术语与图谱**展示概念及它们之间的关系。学习路径和笔记草稿中的概念关系在用户采用后进入图谱。
- **学习复盘**根据实际学习记录汇总最近一周的掌握情况、卡住的节点和待学内容。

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

### 同一个概念为什么会有不同讲法

以 CAS 为例。用它实现原子计数器时，一个节点的重点可以是「读到的旧值已被别人改过，为什么要重读后再试」。学无锁队列时，重点会转向「更新指针成功之后，其他线程看到的是哪个状态」。规划 Agent 交代后续用途，节点 Agent 据此决定先讲哪条关系。

如果你问「比较失败是不是说明这次加一已经丢了」，节点 Agent 可以从「失败」与「丢了」之间的推论入手，结合刚才的机制步骤解释重试。若对话表明确实卡在前置概念，正式答疑可查询一次现有术语、关系或笔记，补齐后回到这次加一的问题。

### 谁决定下一步

| 环节 | 决策与记录 |
| --- | --- |
| 自然对话 | 规划 Agent 理解全局问题，节点 Agent 回应当前卡点。局部追问沿用已有任务，用户纠正核心意图时可以重排。 |
| 正式路径 | 规划 Agent 提议顺序和教学任务，用户采用后，Workflow 保存计划版本并初始化进度。 |
| 掌握与续学 | Workflow 根据复述判定和确认，或自认掌握，记录不同来源。重新打开会话可以继续当前路径。 |

自然对话的共享 Harness 用同一请求 ID 记录规划与节点调用，包含模型、提示词版本、耗时和调用结果。持续画像的可确认更新、段落级召回和跨回合补课返回点仍待接入。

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

### 日常使用

```bash
docker compose --env-file .env.docker ps               # 查看服务状态
docker compose --env-file .env.docker logs -f backend  # 查看 API 和网关日志
docker compose --env-file .env.docker logs -f agent    # 查看 Python 教学日志
docker compose --env-file .env.docker down             # 停止服务，保留数据库卷
```

浏览器访问 Java 的默认端口 8080，Python 教学服务通过 Compose 内网连接。可在 `.env.docker` 中调整应用端口、模型与嵌入服务。默认配置用于本机开发。

正式学习依赖 Python Workflow。Compose 会初始化教学数据库角色并配置两个服务的连接。单独部署时，需要先运行教学数据库初始化脚本，并在 Java 和 Python 配置同一个内部网关凭证 `TEACHING_SCENE_TOKEN`。

## 开发和验证

| 目录 | 内容 |
| --- | --- |
| `frontend/` | React 和 TypeScript 界面 |
| `backend/` | Java 21 服务、数据库迁移、单端口部署 |
| `agent-service/` | Python 3.12 教学服务、Harness、评测 |
| `contracts/` | Java 与 Python 的共享 JSON Schema 和测试样例 |

### 前端开发

先用 Compose 启动服务，再从仓库根目录执行：

```bash
cd frontend
npm ci
npm run dev
```

开发页面默认在 [localhost:5173](http://localhost:5173)，`/api` 代理到本机 8080。Java、Python 和前端的独立验证命令如下。

```bash
bash scripts/verify.sh           # Java 单测、集成测试与打包
bash scripts/verify-agent.sh     # Python 测试与共享契约
bash scripts/verify-frontend.sh  # 前端类型检查、测试与构建
```

## 教学评测

- **流程评测**检查普通问题是否直接回答、局部追问是否复用任务，以及用户更正核心意图后是否重新规划。
- **质量评测**给两层分别评分。上层看是否识别权衡、引用用户原话和正确调整任务。节点看是否理解当前意图、给出判断条件，并在合适的时候反馈给上层。节点分别使用人工参考任务和模型规划结果跑同一组样例，方便判断问题出在规划还是讲解环节。

```bash
docker compose --env-file .env.docker exec -T agent python -m app.dialogue_eval
docker compose --env-file .env.docker run --rm --no-deps -T agent python -m app.dialogue_quality_eval
```

质量评测需要配置模型密钥。仓库中的首版基线用了 5 条合成案例，可用于对照后续回归。样例、分数与评分理由见[教学质量基线](docs/evals/dialogue-quality-v1-baseline.json)。

## 延伸阅读

- [现行教学与持久层架构](docs/09-教学Agent与持久层架构.md)涵盖服务边界、状态迁移、上下文及评测。
- [Agent Harness 架构](docs/10-Agent-Harness架构.md)记录运行层职责、选定的历史压缩方案，以及工具、插件和 Skill 的接入设计。
- [决策台账](docs/00-决策台账.md)和 [早期架构提案](docs/02-架构提案-1A.md)保留历史设计。
