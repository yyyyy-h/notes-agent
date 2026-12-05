# A-sage

A-sage 是一个个人学习 Agent。规划 Agent 帮你理清目标和前置知识，节点 Agent 负责讲解、答疑和引导复述。你可以直接带着问题来，也可以采用一条学习路径逐步深入。笔记、知识图谱和记忆帮助 Agent 延续前面的学习。

## 从哪里开始

| 你想做什么 | 可以这样开始 |
| --- | --- |
| 弄清眼前的问题 | 在对话中问「为什么 Agent 有了长期记忆，还需要管理上下文窗口？」Agent 可以直接解释，你可以顺着答案继续追问。 |
| 系统学一个主题 | 说「我想系统学上下文工程」。查看路径卡中的顺序、前置关系和各节点用途，采用后开始学习。 |
| 从自己的笔记继续学 | 在笔记正文中选中一段，点击「学习选中内容」。对话带上这段原文，并保留回到笔记的入口。 |
| 把这次学习留下来 | 在对话中说「把这次学的内容整理成笔记，加一张思维导图」。确认草稿后，正文和导图一同保存到「Agent 生成」。正式学习中也可以针对当前或上一节点写笔记。 |
| 按日期回顾笔记 | 在对话中问「我今天都写了什么笔记」或「上周关于睡眠的笔记有哪些」。写了按创建时间查，更新过按更新时间查。 |

## 当前架构

```mermaid
flowchart LR
    UI["React · 对话、笔记和图谱"] --> J["Java · 鉴权、API、笔记与知识库"]
    J -->|转发教学请求| P["Python · 教学 Workflow 与对话"]
    P --> Planner["规划 Agent"]
    P --> Tutor["节点 Agent"]
    Planner -.-> H["对话 Harness · 预算、执行与追踪"]
    Tutor -.-> H
    J --> DB[("PostgreSQL + pgvector")]
    P --> DB
    J -.->|后台同步生效画像| G["Python · Graphiti"]
    G --> Neo[("Neo4j · 画像证据")]
    G -.->|当前授权的多来源线索| Tutor
```

- **Java（Spring Boot）**负责用户认证、笔记和附件、术语与图谱，以及用户资料的检索与授权。浏览器通过同一个 Java 入口访问教学服务。
- **Python（FastAPI）**负责模型生成和教学流程。Python Workflow 管理学习路径采用、续学、节点推进、复述与掌握确认。Java 执行正式首讲的业务校验和原子提交，并提供图谱录入及知识库查询。
- **PostgreSQL + pgvector**承载笔记、个人画像、教学数据及学习知识图谱。教学会话、计划版本与掌握证据使用独立的 `teaching_workflow` schema。笔记授权、画像确认及更正由 PostgreSQL 记录。
- **Graphiti + Neo4j**在后台关联已生效画像的来源。节点 Agent 在自然对话和正式讲解时可以读取由多份当前授权证据共同支撑的线索。[画像证据同步与查询](docs/09-教学Agent与持久层架构.md#个人画像与证据图)

## 教学怎么工作

- **节点 Agent**负责自然对话、正式首讲、答疑和识别规划意图。不同任务共用教学原则，结合当前进度、已确认的记忆和对话，按需检索。
- **规划 Agent**在收到节点转交的学习规划请求，或用户从输入框主动开启规划时介入。它结合用户原话、学习目标与已有图谱，生成或调整路径，交代每个节点的学习理由、重点和后续用途。
- 采用学习路径后，系统按进度展开讲解。你可以复述后确认，也可以点「我确实懂了」继续。想留笔记时，在对话中说「帮我记笔记」，再决定是否采用草稿。

### 同一个概念为什么会有不同讲法

以 CAS 为例。用它实现原子计数器时，一个节点的重点可以是「读到的旧值已被别人改过，为什么要重读后再试」。学无锁队列时，重点会转向「更新指针成功之后，其他线程看到的是哪个状态」。规划 Agent 交代后续用途，节点 Agent 据此决定先讲哪条关系。

如果你问「比较失败是不是说明这次加一已经丢了」，节点 Agent 可以从「失败」与「丢了」之间的推论入手，结合刚才的机制步骤解释重试。若对话表明确实卡在前置概念，正式答疑可查询一次现有术语、关系或笔记，补齐后回到这次加一的问题。

### 谁决定下一步

| 环节 | 决策与记录 |
| --- | --- |
| 自然对话 | 节点 Agent 理解意图、回答并在本轮调整讲法。涉及系统学习或明确要求改路线时才发起上层规划。 |
| 正式路径 | 规划 Agent 提议顺序和教学任务，用户采用后，Workflow 保存计划版本并初始化进度。 |
| 掌握与续学 | Workflow 根据复述判定和确认，或自认掌握，记录不同来源。重新打开会话可以继续当前路径。 |

对话 Harness 用同一请求 ID 记录模型、提示词版本、耗时和调用结果。长对话支持按 Token 预算压缩和召回原话证据。正式答疑支持跨回合恢复补课返回点，学习偏好由用户确认保存后跨会话使用。

## 笔记、图谱和复盘

- **笔记工作台**支持笔记本分类和全屏编辑。自由文本框可拖动和调宽，图片可拖放、缩放或右键删除，画笔可以在文字和图片上做标注。
- **资料检索**在配置嵌入服务后，为笔记建立向量索引。教学可以引用当前用户的相关笔记作为参考，讲解中出现的参考链接可回到原文。
- **术语与图谱**展示概念及它们之间的关系。学习路径和笔记草稿中的概念关系在用户采用后进入图谱。
- **学习复盘**根据实际学习记录汇总最近一周的掌握情况、卡住的节点和待学内容。
- **对话界面**可收起会话列表。桌面记住开合状态，手机用浮层打开。回复的「已完成处理」可展开查看意图判断、检索及生成等阶段耗时，输入框下方显示最近一轮的模型用量。

## 本地启动

需要 Docker 和 Compose。在仓库根目录执行：

```bash
cp .env.docker.example .env.docker
# 在 .env.docker 中设置 ACCOUNT_KEY_ENCRYPTION_KEY，登录后填写个人 DeepSeek API Key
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

### 启用账户自带 DeepSeek 密钥

在 `.env.docker` 设置独立的 `ACCOUNT_KEY_ENCRYPTION_KEY`，使用随机生成的 64 位十六进制字符。备份和迁移时需保留同一个加密密钥。用户从账号区域进入「用户中心」，保存并启用自己的 DeepSeek API Key。聊天、讲解、规划、复述判定、笔记草稿、自动记忆提取和索引摘要使用该账户的密钥，固定连接 DeepSeek 官方地址。未配置或停用密钥时，模型请求会提示先去用户中心配置。登录、浏览、编辑笔记等基础功能可继续使用。公网部署应通过 HTTPS 提供用户中心。

### 日常使用

```bash
docker compose --env-file .env.docker ps               # 查看服务状态
docker compose --env-file .env.docker logs -f backend  # 查看 API 和网关日志
docker compose --env-file .env.docker logs -f agent    # 查看 Python 教学日志
docker compose --env-file .env.docker down             # 停止服务，保留数据库卷
```

浏览器访问 Java 的默认端口 8080，Python 教学服务通过 Compose 内网连接。可在 `.env.docker` 中调整应用端口、模型与嵌入服务。默认配置用于本机开发。

聊天、笔记、图谱、复盘和术语库使用 `/chat`、`/notes`、`/graph`、`/review`、`/terms`。具体对话和笔记可用 `/chat/<对话 ID>`、`/notes/<笔记 ID>` 直达，登录后按账户权限读取内容。

正式学习依赖 Python Workflow。Compose 会初始化教学数据库角色并配置两个服务的连接。单独部署时，需要先运行教学数据库初始化脚本，并在 Java 和 Python 配置同一个内部网关凭证 `TEACHING_SCENE_TOKEN`。

### 启用画像证据图

在 `.env.docker` 设置独立的 `PROFILE_GRAPH_PASSWORD`（至少八位）。Graphiti 的新证据合并使用账户模型和嵌入服务。只有部署者显式设置 `SHARED_EMBEDDING_ENABLED=true` 并配置 `EMBEDDING_API_KEY` 时，共享向量化才会产生调用和费用。

```bash
docker compose --env-file .env.docker -f docker-compose.yml -f docker-compose.graphiti.yml up -d --build
```

Graphiti 在内网使用独立 Neo4j，数据库有自己的持久卷。已有图关系仍可读取，撤回来源可在 Neo4j 内清理。关闭共享向量化时暂停新证据入图，笔记仍可按关键词或日期查询。笔记权限、确认和撤回由 A-sage 管理。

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

### 网页搜索

自然对话和正式学习答疑都可以直接说「先查一下官方资料，再解释虚拟线程」。节点 Agent 也可以在涉及近期事实或需要核实公开资料时主动搜索。搜索时显示「检索网页」，回复下方列出可打开的网页来源。网页搜索、笔记检索和正式答疑的前置查询目前共享每轮一次查询额度。

网页搜索使用当前用户的 DeepSeek Key。设置 `WEB_SEARCH_ENABLED=false` 可关闭搜索。计费规则见 [DeepSeek Search API](https://api-docs.deepseek.com/guides/search/#billing)。

## 教学评测

- **流程评测**检查普通问题是否直接回答、局部追问是否复用任务，以及用户更正核心意图后是否重新规划。
- **质量评测**比较节点直接回答与节点使用人工参考任务时的表现。旧对话规划提示词保留为离线对照。

```bash
docker compose --env-file .env.docker exec -T agent python -m app.dialogue_eval
docker compose --env-file .env.docker run --rm --no-deps -T agent python -m app.dialogue_quality_eval
```

质量评测需要配置模型密钥。仓库中的首版基线用了 5 条合成案例，可用于对照后续回归。样例、分数与评分理由见[教学质量基线](docs/evals/dialogue-quality-v1-baseline.json)。

## 延伸阅读

- [现行教学与持久层架构](docs/09-教学Agent与持久层架构.md)涵盖服务边界、状态迁移、上下文及评测。
- [Agent Harness 架构](docs/10-Agent-Harness架构.md)记录实际使用的上下文、记忆、工具执行与观测机制。
