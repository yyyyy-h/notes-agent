# 阶段 1B · 数据模型与 API 契约草案

> 状态：**草案，待批准**
> 本批次**不含**：具体数据库产品、迁移工具、ORM/查询层、API 协议形态（REST/GraphQL/RPC）、缓存、队列 —— 全部属 1C。
> 依赖决策：D1–D12、M4、M10–M16（见 [00-决策台账](00-决策台账.md)）

## 0. 本批次的边界

| 本批次给出 | 本批次不给 |
|---|---|
| 表清单、字段、约束、唯一键 | 具体列类型细节（由 1C 的数据库与迁移工具决定写法） |
| RLS 策略**语义** | RLS 的具体 SQL 与连接池配置 |
| 操作的语义契约（输入/输出/守卫/错误） | 传输协议、路由风格、序列化格式 |
| 拒绝原因码与规则映射 | 日志框架、追踪后端 |

## 1. 数据模型

### 1.1 建模原则

| 编号 | 原则 | 由哪条决策派生 |
|---|---|---|
| P-1 | **每张业务表都有 `owner_id`**，且强制参与 RLS | D2 / D5 |
| P-2 | **内核不生成 ID、不读时钟**：ID 与 `now` 由调用方注入，内核保持纯函数 | M11 |
| P-3 | **派生状态不落库**（如 frontier、可用动作集），由数据推导；只存位点与事实 | M11 / 恢复一致性 |
| P-4 | **证据只追加**，不 UPDATE 判定结论；改判 = 新增一条记录并标注 | D7 / M1 |
| P-5 | **术语状态按用户全局**，队列按会话 | 规则 7（可续学） |
| P-6 | **双图同表**：`edges.layer` 区分计划边与知识边；提升 = 加一行 + 指向来源 | M10 |
| P-7 | **软删除只用于材料/笔记**；术语不软删（有证据链），只能归档或合并 | D1 / M1 |

### 1.2 表清单（含首次出现的切片）

> 切片编号按阶段 3 的 11 片：0=认证隔离，1=笔记 CRUD，2=节点/边/队列持久化，3=状态机，4=术语预算与未定义词，5=复述与只纠错，6=依赖图与顺序，7=会话恢复，8=检索/术语卡库，9=前端，10=可观测性。

| # | 表 | 用途 | 首次出现 |
|---|---|---|---|
| 1 | `users` | 账号 | 0 |
| 2 | `auth_sessions` | 登录会话（token 哈希、过期、吊销） | 0 |
| 3 | `materials` | 学习材料抽象（`kind`: note / 未来 pdf、web） | 1 |
| 4 | `note_docs` | 笔记正文（与材料 1:1，便于未来接入其他材料类型） | 1 |
| 5 | `note_tags` | 标签 | 1 |
| 6 | `terms` | 术语节点（状态、定义） | 2 |
| 7 | `term_names` | 规范名 + 别名（**统一唯一键**） | 2 |
| 8 | `edge_types` | 边类型封闭枚举（迁移种子数据） | 2 |
| 9 | `edges` | 计划边 / 知识边 | 2 |
| 10 | `term_queue` | 待解释队列（按会话、有序） | 2 |
| 11 | `study_sessions` | 学习会话（位点、状态、版本号） | 3 |
| 12 | `session_steps` | **教学段**（术语预算的计量单位，Q4） | 4 |
| 13 | `recitations` | 复述提交 | 5 |
| 14 | `judgements` | 判定记录（内核 / LLM / 用户，双结论并存） | 5 |
| 15 | `agent_invocations` | 每次 LLM 调用的审计与成本基线 | 5 |
| 16 | `agent_proposals` | LLM 产出的结构化提案（可审计、可拒绝） | 5 |
| 17 | `provenance` | 材料 ↔ 节点/边的来源链（D1） | 7 |
| 18 | `rejections` | 拒绝原因（P9 第 37 步） | 10 |
| 19 | `idempotency_keys` | 幂等（所有变更操作） | 0 |

> 说明：`agent_invocations` 与 `agent_proposals` 放在切片 5，但**表结构从切片 0 的迁移里就可以建**——表建了不用不构成范围扩张；反之切片 5 再补表会触发迁移连锁。

### 1.3 关键表结构

#### terms（术语节点）

| 字段 | 说明 |
|---|---|
| `id` | UUID（调用方注入） |
| `owner_id` | 归属（D2） |
| `definition` | 定义文本（可为空 = 尚未解释完） |
| `status` | `unknown / queued / explained / judging / confirmed / blocked / parked / declared_known`（图3 七态 + 自评锚点，见 3.5） |
| `status_changed_at` | 状态最近变更时间（由调用方注入） |
| `explained_at` / `confirmed_at` | 关键里程碑 |
| `parked_reason` | 仅 `parked` 时非空（M13 要求必填理由） |
| `archived_at` | 归档（替代硬删） |
| `version` | 乐观锁（防双开/双击） |
| `created_at` / `updated_at` | 时间戳 |

**状态与三态标签的映射**（与工作区学习规范对齐）：

| 术语状态 | 学习三态 |
|---|---|
| `unknown` | 未学 |
| `queued` / `explained` / `judging` / `blocked` | 看过（未验证） |
| `confirmed`（必须有证据） | 掌握（有验证证据） |
| `declared_known`（自评已会，见 3.5） | 看过（未验证）——**不得计入掌握** |
| `parked` | 看过（未验证），且带放弃理由 |

#### term_names（规范名 + 别名，Q5 的落地）

统一一张表，让"别名不能撞别人规范名"这一约束**用一条唯一索引解决**：

| 字段 | 说明 |
|---|---|
| `id` / `owner_id` | — |
| `term_id` | 指向术语 |
| `name_key` | **归一化后的键**（`normalize_v1` 输出，见 Q5） |
| `display` | 原始显示名 |
| `kind` | `canonical` / `alias` |
| `normalizer_version` | 归一化函数版本（可测试、可回溯） |

约束：
- `UNIQUE (owner_id, name_key)` —— 同一用户内，任何名字（规范名或别名）唯一；
- 部分唯一索引 `UNIQUE (term_id) WHERE kind='canonical'` —— 一个术语只有一个规范名；
- **不跨用户唯一**（不同用户的"幂等"是各自独立的节点）。

#### edges（双图）

| 字段 | 说明 |
|---|---|
| `id` / `owner_id` | — |
| `layer` | `plan`（计划边）/ `knowledge`（知识边） |
| `type_code` | 引用 `edge_types`（封闭枚举） |
| `from_term_id` / `to_term_id` | 有向 |
| `status` | `proposed / active / rejected` |
| `created_by` | `agent` / `user`（审计用，不授予不同权限） |
| `promoted_from_edge_id` | 计划边提升为知识边时指向源边 |
| `promoted_at` | 提升时间 |

守卫（内核判定，非数据库约束）：
- `plan` 层：类型 ∈ 依赖类；两端可未确认；**无环**；
- `knowledge` 层：两端 `confirmed`；类型 ∈ 全枚举；无环；无自环；
- 重复的活跃边拒绝：`UNIQUE (owner_id, layer, type_code, from_term_id, to_term_id) WHERE status='active'`。

#### study_sessions（位点）

| 字段 | 说明 |
|---|---|
| `id` / `owner_id` | — |
| `material_id` / `topic` | 学习对象（D1 双向：可来自材料，也可直接给主题） |
| `status` | `active / paused / completed / abandoned` |
| `current_term_id` | 当前停滞点所在术语 |
| `current_phase` | 状态机相位（与术语状态一致或更细） |
| `current_step_id` | 当前教学段 |
| `back_edge_enabled` | **默认 false**（M4 预留回边开关） |
| `version` | 乐观锁（防双推进） |
| `last_active_at` | 恢复用 |

> 不存 frontier / 可用动作集 —— 由 `edges` + `terms.status` 推导（P-3）。

#### session_steps（教学段 = 术语预算的计量单位）

| 字段 | 说明 |
|---|---|
| `id` / `owner_id` / `session_id` | — |
| `seq` | 会话内序号，唯一 |
| `objective_term_id` | 本段要讲解的目标节点（通常 1 个） |
| `introduced_term_ids` | 本段引入的新术语（**内核计算的最终结果**） |
| `new_term_count` | 冗余存储计数，用于约束与审计对齐 |
| `opened_at` / `closed_at` | 段生命周期 |
| `status` | `open / closed` |

约束：同一会话至多一个 `status='open'` 的段；`new_term_count` 默认上限 2（可配置，见 Q4）。

#### recitations / judgements（证据模型，双结论并存）

`recitations`：`id`、`owner_id`、`session_id`、`term_id`、`text`、`idempotency_key`、`created_at`。

`judgements`：

| 字段 | 说明 |
|---|---|
| `id` / `owner_id` / `recitation_id` | 一次复述可有多条判定 |
| `stage` | `kernel`（确定性前置）/ `llm` / `user` |
| `verdict` | `pass / fail / blocked` |
| `missing_elements` | LLM 给出的缺失要素（结构化） |
| `rubric_version` / `model_id` / `raw_output` | 可追溯（D3） |
| `override_of_judgement_id` | 用户推翻时指向被推翻的那条（D7） |
| `override_reason` | 推翻理由 |
| `created_at` | 只追加（P-4） |

**掌握 = 存在 `stage='llm' verdict='pass'` 且 `stage='user' verdict='pass'`，或用户 override。** 该规则不写成数据库 CHECK（跨行约束），由内核判定 + 验收断言保证。

#### agent_proposals / agent_invocations（Q6 的落地）

`agent_invocations`：`role`（propose/judge/correct）、`model_id`、`prompt_version`、`input_digest`、`output_json`、`schema_ok`、`latency_ms`、`token_in`、`token_out`、`cost_micros`、`error_code`。
→ 同时满足"可审计"与"成本基线"两项门禁要求。

`agent_proposals`：`invocation_id`、`session_id`、`payload_json`、`status`（`proposed / committed / rejected / expired`）、`committed_at`、`reject_reason`。
→ LLM 的产出落成一行"提案"，**不是**直接的状态变更；提交时由内核校验并写业务表。

#### provenance（D1 双向的来源链）

| 字段 | 说明 |
|---|---|
| `id` / `owner_id` | — |
| `material_id` | 出处材料 |
| `subject_type` / `subject_id` | `term` / `edge` |
| `derivation` | `agent_generated` / `extracted` / `manual` |
| `stale` / `stale_reason` / `stale_at` | D8-A：材料变更只标记 |
| `derived_at` | 派生时间 |

约束：`UNIQUE (material_id, subject_type, subject_id)` —— 同一材料的重复派生幂等（P8 第 35 步）。

#### rejections（P9 第 37 步）

`owner_id`、`reason_code`、`rule_no`（1–8）、`conflict_id`（C1–C5，可空）、`resource_type`、`resource_id`、`context_json`、`request_id`、`created_at`。

### 1.4 RLS 策略语义（写法属 1C）

- 每张业务表：`owner_id = 当前租户`，`USING` + `WITH CHECK` 都要有（防"读不到但写得进"）。
- 租户上下文由**业务角色**注入；迁移角色 DDL 时绕过；运维角色 `BYPASSRLS` 且业务代码零引用（P2 第 9 步断言）。
- **RLS 兜底但应用层过滤仍然必做**（D5 双层）：漏写 where 时 RLS 挡住，但应用层漏写本身必须被测试发现。

### 1.5 迁移与回滚要求（工具属 1C）

1. 每次迁移必须提供可执行的回滚路径；
2. 涉及唯一键变更（如 `UNIQUE(规范名)` → `UNIQUE(owner_id, name_key)`）必须附数据回填脚本与回滚脚本；
3. 迁移在**迁移角色**下执行，不在请求路径；
4. 阶段 3 每个切片结束跑一次"回滚 → 前滚"验证（P1 第 2 步）。

## 2. API 契约草案

### 2.1 契约约定（协议无关）

| 约定 | 内容 |
|---|---|
| 身份 | 所有操作基于已认证的租户上下文；未认证一律拒绝 |
| 幂等 | 所有变更操作必须带 `Idempotency-Key`；同键重复提交返回同一结果，不重复执行 |
| 并发 | 变更操作携带 `version`（乐观锁）；版本不匹配 → 拒绝并提示刷新 |
| 错误 | 统一错误体：`{code, message, rule_no?, context, request_id}`；`code` 见 2.4 |
| 不预取 | 会话类操作**不得**返回未来教学步骤；只返回当前位点、队列与可用动作 |
| 分页 | 列表操作统一游标分页（不用 offset，避免翻页时漂移） |

### 2.2 操作清单

#### A. 认证（切片 0）

| 编号 | 操作 | 说明 |
|---|---|---|
| A1 | `login(username, password)` | 成功返回会话 token |
| A2 | `logout(session)` | 吊销 |
| A3 | `change_password(old, new)` | 需重新登录 |
| — | ~~`register`~~ | **不存在**（D9 / P2 第 5 步） |

#### B. 笔记与材料（切片 1）

| 编号 | 操作 | 说明 |
|---|---|---|
| N1 | `create_note(title, body, tags[])` | 创建材料（kind=note）+ 正文 |
| N2 | `update_note(id, version, fields)` | 乐观锁 |
| N3 | `delete_note(id)` | 软删除；学习记录不被静默销毁 |
| N4 | `list_notes(tag?, cursor)` | — |
| N5 | `search_notes(q, cursor)` | 关键词（M8） |

#### C. 学习会话（切片 3/7）

| 编号 | 操作 | 输入 | 输出 | 守卫 |
|---|---|---|---|---|
| S1 | `start_session` | `material_id` 或 `topic` | 会话 + **术语前置清单** + 计划图（无正文） | 材料归属 |
| S2 | `get_session` | `id` | 位点、当前术语、待解释队列（有序）、可用动作 | 不返回未来步骤 |
| S3 | `next_step` | `id, version` | **仅一段**讲解 + 新增队列项 | 停滞未确认 → 拒绝 |
| S4 | `submit_explanation` | `session, term, text, idem` | 出队 + 节点进入 `explained` | 白名单校验 |
| S5 | `submit_recitation` | `session, term, text, idem` | **判定三段结果**（内核 / LLM / 待用户确认） + 纠错（若有） | 幂等；不产生任何新实体 |
| S6 | `confirm_mastery` | `recitation_id` | 节点 → `confirmed` + 证据 | LLM 必须 pass 或用户 override |
| S7 | `decline_mastery` | `recitation_id, reason` | 保持停滞 | — |
| S8 | `override_judgement` | `recitation_id, reason` | 新增一条 user 判定，翻转结论 | 必须留痕（D7） |
| S9 | `retry_blocked` | `term_id` | 重跑判定流水线 | 仅 `blocked` 态 |
| S10 | `abandon_term` | `term_id, reason` | → `parked` | 理由必填；**永不自动**（M13） |
| S11 | `re_explain` | `term_id` | 换讲法重讲（计入 2 次上限） | M13 |

#### D. 术语（切片 2/8）

| 编号 | 操作 | 说明 |
|---|---|---|
| T1 | `list_terms(filter, cursor)` | 术语卡库 |
| T2 | `get_term(id)` | 含证据摘要与来源 |
| T3 | `add_name(term_id, name, kind)` | 归一化冲突 → 拒绝并提示已有节点（Q5） |
| T4 | `merge_terms(source, target, reason)` | **只能人工合并**，留痕，改挂 provenance 与证据 |

#### E. 边与图（切片 2/6）

| 编号 | 操作 | 说明 |
|---|---|---|
| E1 | `create_plan_edge(from, to, type)` | 建会话时由提案提交；可端点未确认 |
| E2 | `create_knowledge_edge(from, to, type)` | 两端必须 `confirmed` |
| E3 | `promote_edge(plan_edge_id, type)` | 提升后仍需全量校验，不自动通过 |
| E4 | `get_graph(session \| term, depth)` | 返回双图（分层标注） |

#### F. 审计（切片 10）

| 编号 | 操作 | 说明 |
|---|---|---|
| R1 | `list_rejections(filter)` | P9 第 37 步 |
| R2 | `get_evidence(term_id)` | 复述原文 + 全部判定（含 override） |
| R3 | `list_invocations(filter)` | 成本与质量基线 |

### 2.3 关键操作契约（三段判定的响应形状）

`submit_recitation` 的响应必须让前端能回答三个问题：**内核拦了吗 · 模型怎么说 · 现在等我做什么**。

```
响应（示意）：
{
  recitation_id,
  kernel: { passed: false|true, code?, message? },      // 确定性前置
  llm: null | { verdict: "pass"|"fail"|"blocked",
                missing_elements: [...],
                rubric_version, model_id },
  user_action_required: "none"|"confirm_mastery"|"retry"|"await_service",
  correction: null | { text }                            // 仅 fail 时
}
```

- `kernel.passed=false` → `llm` 必为 null（**没调模型**，P6 第 25 步可断言）；
- `llm.verdict="blocked"` → `user_action_required="await_service"`（fail-closed）；
- `correction.text` 必须只含白名单词汇（M14），违规即判定失败。

### 2.4 拒绝原因码（与 8 条规则映射）

| 原因码 | 含义 | 规则 | 冲突 |
|---|---|---|---|
| `TERM_BUDGET_EXCEEDED` | 一段内新术语超上限 | R2 | C1 |
| `TERM_UNDEFINED_USED` | 使用了未出队/未确认术语 | R3 | C3 |
| `TERM_NOT_DECLARED` | 疑似术语但未声明（告警级，默认不阻断） | R3 | C3 |
| `STALL_NOT_CONFIRMED` | 停滞点未确认就推进 | R5 | C4 |
| `AREA_NOT_READY` | 依赖未满足 | R4 | C1 |
| `EDGE_TYPE_INVALID` | 类型不在枚举 | R6 | — |
| `EDGE_ENDPOINT_NOT_CONFIRMED` | 端点未确认建知识边 | R1/R5 | C2 |
| `EDGE_CYCLE` / `EDGE_SELF_LOOP` | 成环 / 自环 | R4/R6 | — |
| `RECITATION_NEW_CONTENT` | 复述阶段引入新内容 | R8 | C5 |
| `RECITATION_WHITELIST_VIOLATION` | 纠错文本越界 | R8 | C5 |
| `JUDGE_UNAVAILABLE` | 判定服务不可用 → 挂起 | D6 | — |
| `BACKEDGE_DISABLED` | 回边开关关闭时发起跃迁 | M4 | — |
| `TERM_NAME_CONFLICT` | 归一化名冲突 | Q5 | — |
| `IDEMPOTENCY_CONFLICT` | 同键不同内容 | — | — |
| `VERSION_CONFLICT` | 乐观锁冲突 | — | — |
| `AUTH_REQUIRED` / `TENANT_FORBIDDEN` | 未认证 / 越权 | D2 | — |

### 2.5 契约如何体现"不可预取"

- `get_session` 的返回结构中**没有**未来步骤字段（不是省略，而是契约里不存在）；
- `next_step` 一次只返回一段，且该段必须**在返回前**完成预算校验与入队；
- 任何操作都不得通过 `depth` 类参数拿到未确认节点的讲解正文（`get_graph` 只返回结构与名称）。

## 3. 决策点（Q4 / Q5 / Q6 + 1A 遗留）

### 3.1 Q4 · 术语预算的「段」单位与计数口径

| 选项 | 做法 | 致命问题 |
|---|---|---|
| A 一次 LLM 输出 | 以每次模型返回为一段 | **重试即洗白**：拆分多次输出可绕过预算；重试产生的多份候选各算一段 |
| **B 教学段实体（推荐）** | 以 `session_steps` 为段，跨多次输出连续计数，重试**不重置** | 需要系统自动闭段规则，复杂度略高 |
| C 笔记小节 | 以笔记小节为段 | 只适用"笔记→学习"方向，双向不通用 |
| D 用户手动切段 | 用户点"继续"即新段 | 把规则执行权交给用户 = 可绕过 |

**推荐 B**，配套口径：

| 口径 | 规则 |
|---|---|
| 计入 | 本段内**首次使用**、且不在该用户 `confirmed` 集合中的术语 |
| 不计入 | 已确认锚点；同一术语重复出现；被解释后出队的术语本身 |
| 上限 | 默认 2（可配置，最小 1） |
| 重试 | LLM 重试产生的多个候选，取**最终提交版本**计数；若重试引入更多新术语 → 超额拒绝 |
| 闭段 | 系统在"目标节点讲解完成"时闭合；**Agent 不得自行开新段** |

### 3.2 Q5 · 术语同一性 / 归一化

| 选项 | 做法 | 问题 |
|---|---|---|
| A 严格同名 | 逐字节比较 | "幂等" 与 "幂等 " 变两个节点；不可用 |
| B 别名表 | 一节点多标识，人工登记 | 缺确定性归一化，同一名字不同写法仍分裂 |
| **C 别名表 + 确定性归一化（推荐）** | `normalize_v1` 纯函数 + 版本号 | 跨语言/同义词仍需人工，但**可测试、可复现** |
| D C + 模糊/语义自动合并 | 相似度或 embedding 自动并节点 | **不可复现**，误合并会污染证据链，不可接受 |

**推荐 C**。`normalize_v1` 的确定性规则（必须写成可测函数）：

1. Unicode **NFKC** 归一；
2. 去首尾空白，内部连续空白折叠为单空格；
3. **Unicode casefold**（不用简单 lowercase）；
4. 全角转半角（NFKC 已覆盖大部分）；
5. 连字符统一为标准 `-`。

**明确不做**（避免不可控）：单复数词形归并、中英互译合并、同义词扩展、模糊匹配。
→ 这些一律通过**人工登记别名**解决；`幂等` 与 `idempotency` 是两个 `name_key`，由人决定加别名或合并。
→ 合并只能人工（T4），留痕，且改挂 provenance 与证据。

### 3.3 Q6 · Agent 写入权限与契约形态

首先说明：1A 的模块设计已在结构上排除"Agent 直写库"（M4 只依赖 M3 接口，不持有数据库句柄）。所以 Q6 真正要决定的是**契约形态**：

| 选项 | 做法 | 优点 | 问题 |
|---|---|---|---|
| A 单端点 | 前端把 Agent 产出与用户意图打包成一次提交 | 往返少 | 提案不可审计；失败时产生半成品，难追溯 |
| **B 双阶段（推荐）** | LLM 产出先落 `agent_proposals`（可拒绝、可过期），提交时内核校验后写业务表 | 可审计、可拒绝、天然支持 fail-closed；"LLM 零写权"变成结构事实 | 多一张表、多一次状态 |
| C Agent 直连 | 模型侧直接调写接口 | 最简 | 违反 D12，直接否决 |

**推荐 B**，并明确：**对外仍暴露单一步骤**（如 `next_step` 内部即 propose → validate → commit），提案表用于审计与人工介入，不要求前端走两步。

### 3.4 1A 遗留 · frontier insertion 是否进 MVP

| 选项 | 说明 |
|---|---|
| A 进 MVP | 推进中发现新前置即可插队重排；体验完整，但要处理"已确认节点不受影响"的边界，工作量约 +1 切片 |
| **B 不进 MVP（推荐）** | MVP 采用"前置不足 → 拒绝并给出补学建议"（`AREA_NOT_READY` + 建议清单），由用户手动开新会话学前置；机制简单、可测 |
| C 折中 | 只允许插入"一阶前置"，不做级联重排 |

**推荐 B**：先把"拒绝 + 建议"做对，比做对"自动重排"便宜得多；且 B 完全满足验收剧本（P4 第 15/16 步只要求"先给依赖图与顺序"）。

### 3.5 新发现的空缺 · 已知锚点如何建立

1A 里"已知锚点"被当作既存事实用（锚点不计入术语预算、可作讲解基础），但**1B 设计时发现没有定义它怎么进入系统**。这不是小问题：规则 4 的拓扑序、规则 2 的预算口径都依赖"哪些算已知"。

| 选项 | 做法 | 问题 |
|---|---|---|
| A 锚点也必须走复述 | 与普通术语同流程 | 已确知的术语（如"变量"）也要复述一遍，摩擦极大，且违反"不默认对方不知道"的常识 |
| **B 允许自评声明为锚点（推荐）** | 新状态 `declared_known`：计入锚点、**不计入"掌握"统计、不产生证据**；日后遇到该术语可被复述升级为 `confirmed` | 需要两套口径（锚点 vs 掌握），查询时要分清 |
| C 自评即 `confirmed` | 直接把自评当掌握 | **违反 D12**（"看过/读过"不得当掌握证据），否决 |

**推荐 B**，并明确三条：
1. 自评锚点**可以**作为讲解基础、**不计入**术语预算；
2. 自评锚点**永远不计入**掌握统计与"已确认节点"计数；
3. 自评可被后续复述"升级"，升级后状态改为 `confirmed` 并产生证据（原自评记录保留）。

这与工作区学习规范的三态一致：`declared_known` 属于"看过（未验证）"，不是"掌握"。

## 4. 需我决策

| 号 | 决策 | 推荐 |
|---|---|---|
| **N9（Q4）** | 术语预算计量单位与口径 | **B：教学段实体，重试不重置** |
| **N10（Q5）** | 术语同一性规则 | **C：别名表 + `normalize_v1`，不做模糊匹配** |
| **N11（Q6）** | Agent 产出进入系统的契约形态 | **B：提案双阶段（对外单步）** |
| **N12** | frontier insertion 是否进 MVP | **B：不进，改为"拒绝 + 补学建议"** |
| **N13** | 边类型封闭枚举（首版 8 个） | 见下，可增删 |
| **N14** | 表清单是否接受 19 张表的草案（可按切片裁剪） | 接受草案，实现时按切片落地 |
| **N15** | 已知锚点如何建立（3.5 的新发现空缺） | **B：允许自评声明为 `declared_known`，但永不当作掌握** |

**N13 建议的边类型枚举**：

| 类型码 | 中文 | 允许层 |
|---|---|---|
| `prerequisite` | 前提 | plan + knowledge |
| `part_of` | 属于 | plan + knowledge |
| `derived_from` | 由…推出 | plan + knowledge |
| `used_for` | 用于 | knowledge |
| `contrast` | 对比 | knowledge |
| `causes` | 导致 | knowledge |
| `instance_of` | 实例 | knowledge |
| `equivalent_to` | 等价 | knowledge |

> 你的原始描述给了 4 个（属于/前提/用于/对比），其余 4 个是我按"学习场景常见关系"补的，可删可换。

## 5. 未验证项（明确标注）

- 19 张表在真实库上的迁移与回滚**未验证**（无工程）；
- RLS 策略与连接池的兼容性**未验证**（1C）；
- 教学段自动闭段规则的实际边界**未评估**（切片 4 才验证）；
- `normalize_v1` 的具体行为**未用真实术语样本测试**（建议切片 2 用你的真实术语做一批对照）；
- 提案双阶段的额外往返对体验的影响**未测**；
- 成本基线**未建立**（`agent_invocations` 是测量手段，不是基线）。

## 6. 风险与回滚

| 风险 | 影响 | 缓解 |
|---|---|---|
| 表设计一次建 19 张，实现时被压成"一次大迁移" | 违反小步交付 | 按 1.2 的"首次出现切片"分批迁移，每批可回滚 |
| 术语唯一键设计不当 | 后期迁移成本高 | `term_names` 统一键已把风险前置；切片 2 落地前先用真实术语验证 `normalize_v1` |
| `judgements` 跨行约束（双 pass）无法用数据库表达 | 可能被绕过 | 由内核强制 + 验收断言；禁止任何直接写 `terms.status='confirmed'` 的路径 |
| 提案表被当成"知识"写入 | 混淆事实与建议 | `agent_proposals` 与业务表物理分离；报表与查询只读业务表 |
| RLS 与迁移角色混用 | 数据泄露或迁移失败 | P2 第 9/10 步断言；角色常量集中定义 |

**回滚**：本批次是草案，任何一条被否只改文档；表结构按切片落地，每个切片迁移都可回滚。

## 7. 版本

| 版本 | 日期 | 内容 |
|---|---|---|
| v0.1 | 2025-11-23 | 首版草案：19 张表、24 个操作、16 个原因码、Q4/Q5/Q6 方案对比 |
