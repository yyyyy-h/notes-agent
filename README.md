# 笔记 + 学习 Agent 平台

> 状态：**阶段 0 已冻结（v1.1） · 阶段 1 全部批准 · 阶段 2 进行中（骨架可构建可启动）**
> 仓库：`ssh://git@ssh.github.com:443/yyyyy-h/notes-agent.git`（GitHub 私有）
> 更新：2025-11-23

一个个人使用的知识笔记平台，内置「概念节点化学习 Agent」。

**定性：workflow-first，局部有界自主**——代码掌握教学循环（建图/停滞/推进），模型只在被调用的站点上拥有有限自由（是否查资料、判定结论）。它不是 ReAct Agent，也不做自主规划。

它的核心不是"带 AI 的笔记软件"，而是把**教学过程当状态机跑**、把**"学会"当带证据的事务提交**：

- 术语是节点，关系是带类型标签的边；
- 新术语必须先入队、解释完才能使用；
- 学习者复述通过 + 本人确认，状态机才允许推进；
- 所有状态落库，换会话可续；
- 复述检查阶段只纠错，不产生任何新内容。

## 三条铁律

1. **前端零规则** —— 按钮禁用不算校验，所有约束在服务端。
2. **LLM 零写权** —— 模型输出只是提案，必须过校验层才能改变状态。
3. **内核零 IO** —— 领域内核不碰网络 / 数据库 / 时钟 / LLM，因此可被单测穷举。

## 文档索引

| 文档 | 内容 |
|---|---|
| [决策台账](docs/00-决策台账.md) | 所有已批准的决策（D/M 编号）、变更记录、未决问题 || [阶段 0 范围冻结](docs/01-阶段0-范围冻结.md) | 用户故事、三层范围清单（L0/L1/L2）、派生约束 |
| [阶段 1A 架构提案](docs/02-架构提案-1A.md) | 上下文与信任边界、模块划分、状态机、C1–C5 冲突解法 |
| [验收剧本 v3](docs/03-验收剧本-v3.md) | 37 步可执行验收标准（MVP 达成的唯一标准） |
| [阶段 1B 数据模型与 API 契约](docs/04-数据模型与API契约-1B.md) | 19 张表草案、24 个操作、16 个原因码、Q4/Q5/Q6 方案 |
| [阶段 1C 技术选型](docs/05-技术选型-1C.md) | 13 个领域六维对比、完整依赖清单、12 项待批决策 |
| [阶段 1D Agent Harness 设计](docs/06-Agent-Harness设计-1D.md) | M4.1–M4.8（含工具层）、上下文分区与注入防护、评测回归、剧本 v5→v6 |
| [阶段 1E 诊断式教学（知识体检）](docs/07-诊断式教学提案-1E.md) | 联网查依赖 → 与图谱求差 → 只补缺口；缺节点/缺边两种教法；剧本 v7（55 步） |
| [开发环境与远程推送](docs/08-开发环境与推送.md) | 本机实测记录：JDK 21、代理、CA 路径坑、SSH over 443、新机器恢复清单 |

## 架构图

- [图1 · 系统上下文与信任边界](docs/diagrams/图1-系统上下文与信任边界.png)（[SVG](docs/diagrams/图1-系统上下文与信任边界.svg)）
- [图2 · 模块划分与依赖方向](docs/diagrams/图2-模块划分与依赖方向.png)（[SVG](docs/diagrams/图2-模块划分与依赖方向.svg)）
- [图3 · 节点状态机](docs/diagrams/图3-节点状态机.png)（[SVG](docs/diagrams/图3-节点状态机.svg)）
- [图4 · Agent Harness 调用生命周期](docs/diagrams/图4-Agent-Harness调用生命周期.png)（[SVG](docs/diagrams/图4-Agent-Harness调用生命周期.svg)）
- [图5 · 工具层与有界检索](docs/diagrams/图5-工具层与有界检索.png)（[SVG](docs/diagrams/图5-工具层与有界检索.svg)）
- [图6 · 知识体检与缺口诊断](docs/diagrams/图6-知识体检与缺口诊断.png)（[SVG](docs/diagrams/图6-知识体检与缺口诊断.svg)）

## 阶段与门禁

| 阶段 | 状态 |
|---|---|
| 0 需求澄清与范围冻结 | ✅ 已冻结 v1.1 |
| 1 架构提案 | 🟢 1A/1B 已批准；1C/1D/1E 已按推荐批准；仅剩 C1/C2（是否启动阶段 2、是否装 JDK 21） |
| 2 工程脚手架 | ✅ 完成：后端空壳 + PG/Flyway/三角色/Testcontainers + Harness 六块骨架 + ArchUnit + 前端 React 空壳 + 双 job CI |
| 3 核心领域实现 | 🟡 切片 0/1/2/3a/3b/4 ✅、**9（前端）✅**；下一步：切片 6（依赖图顺序）、5（复述纠错细化）、7（会话恢复）、10（可观测） |
| 4 上线准备 | ⏸ 未开始 |

**当前仓库只有文档，没有任何可运行代码、包管理文件或依赖。** 这是刻意的：技术选型未批准前不写任何配置。

## 本地跑起来

**依赖**：JDK 21（`~/.jdks/jdk-21.0.13.1`，可用 `JAVA_HOME_21` 覆盖）、Maven 3.9+、Node 20.19+/22.12+（本机 24）、Docker（含 Compose）、bash。

```bash
# 1) 起数据库（首次会创建 app_business / app_migrator / app_ops 三个角色）
docker compose up -d db

# 2) 门禁
bash scripts/verify.sh            # 后端：编译 + 单测 + Testcontainers 集成测试 + 打包
bash scripts/verify-frontend.sh   # 前端：类型检查 + 单测 + 构建

# 3) 起后端
JAVA_HOME=~/.jdks/jdk-21.0.13.1 \
  java -jar backend/target/notes-agent-backend-0.1.0-SNAPSHOT.jar --server.port=8080

# 4) 起前端（另一个终端）
cd frontend && npm run dev        # http://localhost:5173 ，/api 已代理到 8080
```

**当前能力边界**：认证、笔记 CRUD、术语与名称、计划层边、待解释队列、学习会话 + 状态机 + 强制停滞、真实模型判定（rubric v1）、**术语预算（每段 ≤2，累计不重置）与未定义词拦截**。
**还没有**：笔记生成与采用入图谱、思维导图、检索（RAG）、会话历史持久化。

> **目标分解已可用**：说一句「我想学线程」，Agent 会判断前置、排出顺序、生成路径卡，
> 你点头后自动建节点/边并排队；不需要手动建术语或点入队。

> 规则 2/3 现在是**硬拦截**：讲解里引用了未解释的术语、或一段引入超过 2 个新术语，服务端直接 409，且拒绝时不产生任何副作用。

> 判定需要 `LLM_ENABLED=true` + `LLM_API_KEY`；未启用时系统自动 fail-closed（谁都到不了 confirmed）。
> 密钥只从环境变量读，本仓库不含任何密钥。

## 启用真实判定

```bash
# backend/.env.local（已被 .gitignore 忽略，绝不入库）
LLM_API_KEY=sk-...              # 聊天/判定（DeepSeek）
EMBEDDING_API_KEY=sk-...        # 嵌入（SiliconFlow，bge-m3，1024 维）

# 启动时
set -a; . backend/.env.local; set +a
LLM_ENABLED=true java -jar backend/target/notes-agent-backend-0.1.0-SNAPSHOT.jar
```

## 创建账号（注册已关闭）

D9 决定关闭注册，账号只能经管理入口创建：

```bash
JAVA_HOME=~/.jdks/jdk-21.0.13.1 \
  java -jar backend/target/notes-agent-backend-0.1.0-SNAPSHOT.jar \
  --spring.profiles.active=create-user \
  --create-user.username=demo \
  --create-user.password='至少8位'
```

然后登录：

```bash
curl -X POST http://127.0.0.1:8080/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"demo","password":"至少8位"}'
# → {"token":"...","expiresAt":"...","user":{...}}

curl -H "Authorization: Bearer <token>" http://127.0.0.1:8080/api/me
```

## 仓库结构

```
backend/          Java 21 + Spring Boot：状态机、强制停滞、RLS、术语预算、证据链（内核）
frontend/         React 19 + TS：聊天式学习界面
agent-service/    Python 3.12 + FastAPI：上下文装配、提示词、模型调用（思考层，不碰数据库）
contracts/        两端共用的 JSON Schema 与 fixtures（唯一契约真相）
docs/             决策台账、架构、验收剧本、数据模型
scripts/          verify.sh / verify-frontend.sh / verify-agent.sh / push.sh
```

## 依赖披露（后端）

除 Spring Boot 官方 starter 外，只增加了这些有明确理由的依赖：

| 依赖 | 用途 | 许可 |
|---|---|---|
| networknt json-schema-validator | 输出契约校验 | Apache-2.0 |
| spring-security-crypto + bcprov | Argon2id 密码哈希 | Apache-2.0 / MIT |
| **opencc4j** | **繁简体字形查重（幂等/冪等）** | **Apache-2.0** |
| Testcontainers / ArchUnit | 测试基础设施 | MIT / Apache-2.0 |

## RAG（用你自己的笔记当材料）

讲解和答疑之前，系统会先在你**自己的笔记**里做一次语义检索：

```
讲解「线程」
  → bge-m3 把"线程"编码成向量
  → pgvector 在你的笔记里找最相近的（阈值 0.45）
  → 作为「参考材料」放进提示词的 Z4 区（声明为不可信数据）
  → 讲解结束返回 materials: ["线程与进程的区别"]
```

- 笔记**保存即建向量**，失败不影响保存；检索前会懒回填历史笔记的向量；
- 材料有**条数上限（3）与字数上限（800）**，避免挤掉讲解本身；
- 相似度低于 0.45 的一律丢掉（实测：相关约 0.65，无关 0.34–0.39）；
- 检索接口 `GET /api/notes/search?q=` 也可以直接用来搜自己的笔记。

## 复盘周报（确定性统计）

`GET /api/review/weekly` 返回最近 7 天：

| 字段 | 含义 |
|---|---|
| `newTerms` | 新接触的概念 |
| `masteredThisWeek` / `masteredTotal` | 本周掌握 / 累计掌握 |
| `stuck` | 卡住的（blocked / parked） |
| `nextUp` | 待解释队列的前 5 个 |
| `stats` | 讲解 / 复述 / 判定 / 通过率 / 新增笔记 |

**全部由内核 SQL 算出**，不调模型——学习进度不能由模型"编"。

## 容器化部署（一条命令起全套）

```bash
cp .env.docker.example .env.docker   # 填入 LLM_API_KEY / EMBEDDING_API_KEY（可留空，功能会降级）
bash scripts/docker-up.sh
# → http://localhost:8080
```

| 服务 | 镜像 | 说明 |
|---|---|---|
| `db` | `pgvector/pgvector:pg17` | PostgreSQL 17 + pgvector，首次启动建三个角色 |
| `agent` | 本地构建（python:3.12-slim） | Python 思考层，**不对外暴露端口**，只有 backend 能访问 |
| `backend` | 本地构建（三阶段：node → maven → jre） | Java 内核 + 前端静态资源，对外只有 8080 |

要点：

- 前端在镜像构建阶段用 `vite build` 产出，打进 jar 的 `resources/static`；
- 容器内访问思考层用服务名 `agent:8001`，不是 `127.0.0.1`；
- 数据库口令、LLM 密钥全部走环境变量，**不写进镜像**；
- `.env.docker` 已在 `.gitignore` 里，不会被提交。

## 两条门禁（都必须绿）

```bash
bash scripts/verify.sh           # Java 内核：92 个测试
bash scripts/verify-frontend.sh  # 前端：类型检查 + 测试 + 构建
bash scripts/verify-agent.sh     # Python：19 个测试（含跨语言契约测试）
```

## 启动 agent-service

```bash
cd agent-service
python -m venv .venv
./.venv/Scripts/pip install -r requirements.txt    # Windows
# ./.venv/bin/pip install -r requirements.txt     # macOS/Linux
LLM_API_KEY=sk-...              # 聊天/判定（DeepSeek）
EMBEDDING_API_KEY=sk-...        # 嵌入（SiliconFlow，bge-m3，1024 维） ./.venv/Scripts/python -m uvicorn app.main:app --port 8001
```

向量能力（pgvector）：
```bash
# 首次在已有库上建扩展（需要超级用户）
docker exec notes-agent-db psql -U notes -d notes -c "CREATE EXTENSION IF NOT EXISTS vector;"

# 回填现有术语的向量
curl -X POST http://localhost:8080/api/embeddings/backfill -H "Authorization: Bearer <token>"

# 查相似术语（阈值 0.70）
curl "http://localhost:8080/api/terms/<id>/similar?k=5" -H "Authorization: Bearer <token>"
```

> 当前 Java 内核**尚未切到** Python 服务（P3 灰度未做），线上链路仍走 Java 实现；
> Python 服务已可独立运行并通过真机验证（`/v1/teach`、`/v1/judge`）。

## 部署（单端口）

前端构建产物打进 Java jar，浏览器只开一个地址：**http://localhost:8080**

```bash
# 1) 数据库
docker compose up -d db

# 2) Python 规划服务（另一个进程）
cd agent-service && ./.venv/Scripts/python.exe -m uvicorn app.main:app --port 8001

# 3) 构建 + 打包（前端 → jar）
bash scripts/build-standalone.sh

# 4) 启动
set -a; . backend/.env.local; set +a
LLM_ENABLED=true AGENT_ENABLED=true AGENT_BASE_URL=http://127.0.0.1:8001   ~/.jdks/jdk-21.0.13.1/bin/java -jar backend/target/notes-agent-backend-0.1.0-SNAPSHOT.jar --server.port=8080
```

同一局域网内的设备可访问 `http://<本机IP>:8080`。
**注意**：现在是 HTTP 明文 + 单机单账号，别把端口暴露到公网。

改完前端要重新执行 `build-standalone.sh` 再重启 jar（不像 dev 模式那样热更新）。

## 界面怎么用

1. 起数据库 + 后端（见上面第 1、3 步），再起前端：`cd frontend && npm run dev`
2. 打开 http://localhost:5173
3. 登录（账号用 `create-user` 建）
4. **术语台**：新建术语 → 入队 → 开始学习
5. **学习会话**按状态推进：
   - `queued` → 写一段讲解（可声明最多 2 个新术语）
   - `explained` → 写复述
   - `judging` → 判定已通过，点"我确实会了"
   - `blocked` → 判定不可用，可重试
   - `confirmed` → 点"下一个"

![登录页](docs/screenshots/登录页.png)

> 界面只暴露当前状态允许的动作，但**服务端才是安全边界**——绕过界面直接调 API 一样会被拒。

## 协作约定

- 技术选型、架构变更、新增依赖：**必须先提案、经产品负责人明确批准**。
- 小步交付：一个可验证切片一轮，给出「改了什么 / 为什么 / 怎么验证 / 风险」。
- 不得假装完成：没跑过的测试不说通过，没验证的功能不说可用，不确定标注「未验证」。
- 每个切片的质量门禁：类型检查、lint、单元测试、关键路径集成测试、构建、文档更新。
