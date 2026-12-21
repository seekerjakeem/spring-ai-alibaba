# Dify「自然语言生成工作流」源码梳理（以代码为准）

> 基线：`graph/dify` @ `95ddb8fe8d`（`git describe` = `1.21.0-161-g95ddb8fe8d`，提交时间 2026-12-18）。
> 本机 Dify 部署镜像是 `1.21.0`，比这份检出落后 161 个提交——以**检出源码**为准。
> 依赖（`api/pyproject.toml` / `api/uv.lock`）：`json-repair==0.60.1`、`graphon==0.9.0`（GitHub archive @ `58e5c31`）、`jinja2`。
> 行号均指 `dify/api/services/workflow_generation/runner.py`，除非另行标注。
> 本文取代同目录早先的 `dify-workflow-generation-梳理.md`（内容更全，并更正了那边的疏漏）。

---

## 0. 一页总览

Dify 不是"一次 LLM 吐整张图"，而是一条流水线：

```
边界守卫 → 工具目录路由 → Planner(1 次 LLM) → 每节点 Builder(每节点 1 次 LLM，并发≤6)
        → 装配 → 工具节点水合 → 确定性后处理 → fail-closed 结构校验
```

一句话的设计哲学（代码注释原话的意译）：**LLM 只做语义决策（选哪些节点、每个节点怎么配）；一切结构正确性由确定性代码保证；修不了的绝不静默放行。**

三条可靠性支柱，后面逐条展开：

1. **小输出空间**：Planner 只写拓扑（节点 id/类型/标签/目的 + 边），Builder 只写单个节点的配置；画布包装（id 消毒、坐标、宽高、边 id、默认值）全归代码。
2. **计划即契约**：Planner 的 `start_inputs` / `node_outputs` / `node_output_contracts` 让彼此看不见的并行 Builder 对"变量叫什么名"事先达成一致。
3. **确定性修复 + fail-closed**：后处理只做"被迫且无歧义"的修复；剩下的交给校验器报结构化错误，宁可不给图，也不给运行时才炸的图。

---

## 1. 调用链

```
前端 ⌘K → /create 或 /refine → WorkflowGeneratorModal
  → POST /console/api/workflow-generate/stream（SSE；失败回退阻塞端点 /workflow-generate）
    → controllers/console/app/generator.py :: WorkflowGenerateStreamApi.post
        · _workflow_instruction_guard：空指令 → 400 EMPTY_INSTRUCTION；指令或 ideal_output > 10000 字符
          → 400 INSTRUCTION_TOO_LONG（在花 LLM 之前拒绝）
    → services/workflow_generator_service.py :: WorkflowGeneratorService.generate_workflow_graph_stream
        · _resolve_generation_context：解析模型实例、completion_params、租户工具目录、installed_tools
    → services/workflow_generation/runner.py :: WorkflowGenerator._iter_generation_events
        · 事件流：先 "plan"（Planner 一返回就发），最后恰好一个 "result"
```

- 阻塞版 `generate_workflow_graph`（runner.py:602-686）与流式版（:688-730）**共用同一个事件生成器**，行为逐位一致；阻塞版只是丢弃 `plan` 事件。
- 流里的提供者错误（鉴权/配额/调用失败）不以 HTTP 错误返回，而是折叠成单个 `result` 事件（`code: MODEL_ERROR`，graph 为 `nodes: []`, `edges: []`）——保证前端流解析器总能拿到结果（generator.py:780-794）。
- 前端落库（`web/app/components/workflow/workflow-generator/apply.ts`）：新建 App（`POST /apps` → 同步草稿，失败回滚删 App）或覆盖当前草稿（带 hash 乐观锁，409 → 冲突弹窗）。生成器本身不碰数据库。

---

## 2. 数据契约（`core/workflow/generator/types.py`）

**请求**（`WorkflowGeneratePayload`，generator.py:112-134）

```jsonc
{
  "mode": "workflow | advanced-chat | auto",   // auto：由 Planner 顺带决定，无额外分类调用
  "instruction": "自然语言描述",
  "ideal_output": "",                           // 可选：期望输出样例
  "model_config": { "provider", "name", "mode", "completion_params" },
  "current_graph": { nodes, edges, viewport } | null   // refine 模式才传
}
```

**结果信封**（`WorkflowGenerateResultDict`）

```jsonc
{ "graph": {nodes, edges, viewport}, "message", "app_name", "icon", "error", "errors": [ {code, detail, node_id?} ], "mode" }
```

- 成功：`error == ""` 且 `errors == []`。
- 失败：Planner/空计划/Builder 阶段失败 → graph 是 `_empty_result()`（`nodes: []`、`edges: []`、viewport `{0,0,0.7}`）；
  **结构校验失败则保留整张图**（`_result_with_errors(result, errors)`），调用方可展示或抢救。

**错误码**（`WorkflowGenerateErrorCode`，types.py:33-55；前端按码做本地化，改码必须同步 i18n）

| 码 | 触发点 |
|---|---|
| `EMPTY_INSTRUCTION` / `INSTRUCTION_TOO_LONG` | 控制器边界守卫 |
| `EMPTY_PLAN` | Planner 返回零节点 |
| `INVALID_JSON` | 两次尝试都解析不出 JSON 对象 |
| `INVALID_SCHEMA` | Planner/Builder 契约不符；图无节点；原生 HTTP 条件算符问题 |
| `MODEL_ERROR` | LLM 调用本身失败，或阶段内其它异常 |
| `MISSING_START` / `MISSING_TERMINAL` | start ≠ 1；无 end（workflow）/ answer（advanced-chat） |
| `DUPLICATE_NODE_ID` / `DANGLING_EDGE` / `GRAPH_CYCLE` | 结构校验 |
| `UNKNOWN_NODE_REFERENCE` | `parentId`/`start_node_id`/`iteration_id`/`loop_id` 或变量引用指向不存在的节点 |
| `INVALID_CONTAINER` | iteration/loop 容器拓扑破损 |
| `UNKNOWN_TOOL` | 计划阶段（builder 之前）与最终校验各拦一次 |
| `UNRESOLVED_REFERENCE` | 变量引用指向不声明该变量的节点 |
| `INVALID_BRANCH_HANDLE` | 分支边挂在节点未声明的 handle 上 |
| `INVALID_HTTP_BODY` | json/raw-text/binary body 的 item 数 ≠ 1 |

**Planner 输出**（`PlannerResultDict`）

```jsonc
{
  "title", "description", "mode", "app_name", "icon",
  "start_inputs": [ {variable, label, type} ],
  "nodes": [ {id, label, node_type, purpose, parent?, action?, tool?} ],
  "edges": [ {source, target, source_handle?, target_handle?} ],
  "node_outputs": { "<node id>": ["<output name>", ...] },
  "node_output_contracts": { "<node id>": { "<name>": {meaning, representation} } }
}
```

---

## 3. 主流程 `_iter_generation_events`（runner.py:732-914）

```
planner_tool_catalogue_text = _resolve_prompt_tool_catalogue(...)      # 0. 路由

plan, plan_err = _run_stage("Planner", _run_planner)                    # 1. Planner
if plan_err: yield result(_empty_result + [plan_err], mode=_fallback_mode(mode)); return

resolved_mode = _resolve_generation_mode(mode, plan)                    # auto → 具体模式
plan_nodes = plan["nodes"]
if not plan_nodes: yield result(EMPTY_PLAN "Planner returned no nodes"); return
selection_errors = _planned_tool_selector_errors(plan_nodes, 全量目录)   # tool 身份先拦一次
if selection_errors: yield result(...); return
plan_edges  = plan["edges"] 里的 dict 项
start_inputs = plan["start_inputs"] 里 variable 非空的 dict 项
node_outputs = _parse_node_outputs(plan["node_outputs"], plan_nodes)
node_output_contracts = normalize_output_contracts(...)
yield "plan", _build_plan_event(...)                                    # 先把大纲吐给前端

graph, build_err = _run_stage("Builder", _run_parallel_node_builders)    # 2. Builder
if build_err: yield result(_empty_result + [build_err]); return

_hydrate_tool_nodes(graph, plan_nodes, 全量目录)                         # 3. 水合
graph = _postprocess_graph(graph, resolved_mode)                        # 4. 后处理
result = { graph, message: plan.description, app_name, icon, error: "", errors: [] } + mode
structural_errors = _validate_structure(graph, resolved_mode, installed_tools)   # 5. 校验
if structural_errors: yield _result_with_errors(result, structural_errors); return   # 图保留
yield result
```

`_run_stage`（:916-942）统一把异常翻译成错误信封：`_StageJSONError → INVALID_JSON`，`_StageSchemaError → INVALID_SCHEMA`，其它 → `MODEL_ERROR`（detail = `"Failed to plan workflow: {e}"` 之类的兜底文案）。

`_resolve_generation_mode`（:368-389）：显式请求永远优先；`auto` 时信任 Planner 回显的 `mode`，否则按终止节点推断（有 `answer` → advanced-chat，有 `end` → workflow），再否则默认 advanced-chat。

---

## 4. LLM 调用与解析（三层可靠性）

### 4.1 瞬态错误重试 `_invoke_with_retry`（:1106-1155）
- 最多 **3 次尝试**（1 原始 + 2 重试），退避 **0.5s、1.5s**。
- 只重试**瞬态错误**：连接错误、5xx、限流（`InvokeConnectionError / InvokeServerUnavailableError / InvokeRateLimitError`）。
- 鉴权、bad request 等永久错误**不重试**——第一次就抛，由所在阶段映射为 `MODEL_ERROR`。

### 4.2 一次性纠正重试 `_invoke_and_parse_json`（:1157-1249）
- **2 次尝试**；JSON 解析失败和 schema 校验失败**共享**这一次重试预算。
- 纠正提示作为**末尾 user 消息**追加（system 消息放在 user 之后会被部分 provider 丢弃/重排）：
  `{"instruction": _JSON_RETRY_HINT, "stage", "code", "detail"}`。
- 只重试一次的原因（注释原意）：每次调用都是完整 prompt，开环重试只会烧配额；一次纠正足以处理 markdown 围栏/尾随文字这类主要失败。
- 解析异常的 detail **不含响应原文**：`"JSON parse failed: {异常类名}"`；非对象：`"Non-object JSON: {类型名}"`。
- 最后一次拒绝决定最终是 `INVALID_JSON` 还是 `INVALID_SCHEMA`。

### 4.3 响应解析 `parse_workflow_generator_response`（`services/workflow_generator_response.py`）
1. `lstrip()`；只要以 `<think` 开头（不分大小写）就找第一个 `</think>`：
   - 截出这段信封交给 `graphon.nodes.llm.reasoning.split_reasoning(envelope, "separated")`；
   - 若剥完还有正文 → 说明"推理owner"没把它认成信封，**整段原样保留**（避免误删 JSON 字符串里的字面标签）；
   - 没有闭合标签 → 认为没有回答，`answer = ""`；
   - 否则去掉信封继续看下一段。
2. `json_repair.loads(answer)`。

`split_reasoning(text, "separated")`（graphon 0.9.0 `nodes/llm/reasoning.py:172-202`）：删除 `<think[ 属性]>…</think>` 块（开标签属性 ≤ 512 字符、不分大小写、DOTALL），丢弃尾部未闭合的 `<think…>`，把 `\n\s*\n` 折叠成 `\n\n` 后 strip。

### 4.4 `json_repair.loads`（0.60.1）
`repair_json(return_objects=True)`：先 `json.loads` 快路径（合法 JSON 原样返回）；失败才走 `JSONParser(json_str).parse()` 的修复解析器（约 2000 行：字符串/对象/数组/数字/注释/括号各自的修复启发式）。**它是一个真正的解析器，不是正则去围栏。** 源码已存档在 `reference/json-repair-0.60.1/`。

### 4.5 参数钳制
- `_clamp_for_planner`（:3663-3698）：temperature 默认 0.2，> 0.5 压回 0.2；`max_tokens` 未指定时注入 16384（若模型 schema 的 max 更小则取其值）；显式指定的值一律保留。
- `_clamp_for_tool_router`（:3701-3706）：temperature 0.1，`max_tokens` 256。
- Builder 用调用方传入的 `model_parameters`，不钳制。

---

## 5. 工具目录与路由

**构建** `build_tool_catalogue`（`core/workflow/generator/tool_catalogue.py:126-233`）：枚举租户已安装的 builtin/plugin/api/mcp 工具 → `ToolCatalogueEntry`（provider_name、provider_type、tool_name、tool_label、description、parameters、output_schema…），按 (provider_name, tool_name) 排序。**单个 provider 失败只跳过，不拖垮整体。**
服务层构建失败 → 目录置空且 `installed_tools = None`（哨兵：关闭工具校验，而不是空集误杀所有 tool 节点）。

**路由** `_resolve_prompt_tool_catalogue`（runner.py:947-1040）：

| 目录规模 | 做法 |
|---|---|
| 已有预格式化文本 | 直接用（兼容覆盖） |
| 0 个 | 不注入 |
| ≤ `DIRECT_TOOL_INJECTION_LIMIT`(24) | 全量直接注入 |
| > 24 | 先跑 **Tool Router**（1 次 LLM，≤ 5 条能力查询、每条 ≤ 8 个关键词）→ 确定性打分选子集；路由失败/有未匹配查询 → 回退"legacy 80 个"（置顶 + 目录顺序前 N 个），**永不阻塞生成** |

**确定性打分** `score_tool_relevance`（tool_catalogue.py:519-572）：
`短语奖励(标识符 8 / 标签 6 / 描述 2) + 名字重合×5 + 标签重合×3 + 描述重合×1 + 能力重合×0.5 + 模糊比(SequenceMatcher, 名字/标签取大)`；
"可信"= 名字/标签/描述/能力有词重合，或模糊比 ≥ 0.72。每查询取前 3，每 provider 最多 4，总共最多 16；指令里点名的工具和 refine 图里已有的工具**置顶且不被裁掉**。

**目录文本** `format_tool_catalogue`：`- <provider>/<tool> (<label>) [provider_id="…"; tool_name="…"; provider_type="api|mcp"] — <描述≤120>`——显式 JSON 引号避免"按最后一个斜杠切分"的歧义。

---

## 6. Planner（runner.py:1254-1352；提示词 `prompts/planner_prompts.py`）

**system** = `PLANNER_SYSTEM_PROMPT`（角色 + 节点类型清单 + 17 条规则 + 输出 schema，import 时再拼四段共享规则）`+ "\n\n" + native_constant_output_system_rules()` `+ 回复语言指令`。
**user** = `PLANNER_USER_PROMPT`：`# Mode` / `# User instruction` / `[现有图]` / `[理想输出]` / `[相关已安装工具]` / `Return the JSON plan now.`

17 条规则里直接决定 JSON 形状的：

| # | 要点 |
|---|---|
| 1-2 | 恰好一个 start；以 end（workflow）或 answer（advanced-chat）结束 |
| 3-4 | 简单流程 3–6 个节点；**复杂场景优先用控制流节点**而不是把逻辑塞进 prompt（分支→if-else/question-classifier；逐项→iteration；直到条件→loop；多知识源→每源一个 knowledge-retrieval + template-transform 汇聚 + 一个 llm） |
| 5 | **已安装工具优先**：能匹配工具就不用 llm/http-request/code |
| 6-7 | label ≤ 25 字符 Title-Case；purpose 一句话；tool 节点必须带结构化 `tool` 选择器且 purpose 里点名 `provider/tool` |
| 8 | 容器先列容器、再按 `parent` 列子节点 |
| 9 | `app_name`（≤ 30）和恰好一个 emoji `icon` |
| 10 | `start_inputs`：凡下游会引用的用户输入都要声明，否则运行时 variable not found |
| 11 | id 只用字母数字下划线；create 模式用 `node1, node2…` |
| 12 | 边只写 source/target；**分支节点才加 `source_handle`**；不要产出合成的容器 start 节点 |
| 13 | refine 模式每个保留节点标 `keep / update / add` |
| 14 | 严格 JSON |
| 15 | `mode` 回显；auto 时自己判断 |
| 16 | `node_outputs`：**只有输出名由自身配置决定的类型**才声明（code 的 outputs 键、parameter-extractor 的参数名、human-input 的变量名、loop 的 loop_variables、llm 的 structured_output 字段、原生 Agent 的自定义输出）；每个 Builder 是孤立生成的，消费者只能引用这里声明的名字 |
| 17 | `node_output_contracts`：给声明输出补"含义/表示方式"，让生产者和消费者对齐 |

**契约校验** `_validate_planner_schema`（:1317-1352）：`nodes` 必须是数组（可为空 → 上层报 EMPTY_PLAN）；每个节点是 dict、有 `node_type`、**不能是** `iteration-start`/`loop-start`（容器起始标记归生成器所有）、`id` 非空字符串且唯一；`edges` 必须非空，每条 source/target 都是字符串且引用已声明节点。

**重试**（:1304-1315）：第一次 `_invoke_and_parse_json`（不带 validate）→ 校验 schema；失败则在原消息后追加一条 user 消息 `_PLANNER_SCHEMA_RETRY_HINT` 再来一次。所以 Planner 最坏情况 2(JSON) × 2(schema) = 4 次调用。

**`node_outputs` 的防御性解析** `_parse_node_outputs`（:423-480）：只接受 `{"<id>": ["<name>", …]}`；id 必须是 `_DECLARABLE_OUTPUT_NODE_TYPES`（code / parameter-extractor / human-input / llm / agent / loop）里的节点；名字必须匹配 `[a-zA-Z_][a-zA-Z0-9_]{0,29}`（可被运行时引用）；去重保序。`normalize_output_contracts`（`output_contracts.py`）再限：≤ 10 个生产者、每个 ≤ 6 个输出、meaning ≤ 160 / representation ≤ 240 字符，且 `action: keep` 的生产者不参与。

---

## 7. Node Builder（runner.py:1357-1610；提示词 `prompts/node_builder_prompts.py` + `builder_prompts.py`）

**并发** `_run_parallel_node_builders`（:1357-1465）：线程池 `max_workers = min(6, 节点数)`（6 来自配置 `WORKFLOW_GENERATOR_NODE_BUILDER_MAX_WORKERS`）；`keep` 且 id 命中现有图的节点**跳过 LLM、深拷贝复用**；**任一 builder 失败立即整体失败**并取消排队中的任务（fail-fast）。`plan_json`（完整计划 + start_inputs 的紧凑 JSON）只算一次，所有 builder 共享。

**单节点 prompt** `_run_node_builder`（:1467-1610）：

```
system = _NODE_BUILDER_HEAD + 该类型的配置速查片段 + (code/tool 才有的参数/输出语义规则)
         + 回复语言指令 + 常量生产者规则 + HTTP 规则 + API Code 规则
user   = # Target node (id/type/label/purpose)
         # User instruction
         [理想输出] [App 模式] [选中模型] [工具目录/选中工具上下文] [Start inputs(仅 start 节点)]
         [现有配置(refine)] [声明输出契约] # Normalized plan and topology (plan_json)
         Return {"config": {...}} for target node <id> now.
```

- `model_section` 只给 llm / question-classifier / parameter-extractor："provider=…, name=…, mode=…（copy verbatim）"。
- `format_node_outputs_section`：对目标节点说"**必须**恰好暴露这些输出名"；对其它节点说"只能引用这些名字"，且 llm 生产者要写成 `structured_output.<field>`（引擎只能这样寻址）。
- 配置速查片段 `_NODE_SNIPPETS`（builder_prompts.py:118-415）**逐条镜像前端 `web/app/components/workflow/nodes/<type>/default.ts` 的默认值**，让模型只输出有意义的字段；片段里还写了硬规则（操作符全集、handle 契约、file 类型必填项等）。未知类型回退 `"- {type}: emit the minimum valid config fields."`。

**`validate_config`**（:1569-1596，在纠正预算内）：`config` 必须存在且是对象；**不许有 `config.data`**（画布包装器，字段必须直接放在 config 里）；template-transform 的 `template` 必须是字符串且能过 Jinja 语法解析；agent 节点要过原生配置校验。

---

## 8. 装配 `_assemble_parallel_graph`（:1718-1859）

对每个计划节点：
```
config = dict(builder 结果)，去掉 type/title/desc/selected 四个共享键
新建 llm 节点时 config.setdefault("reasoning_format", "separated")
data = { "type": node_type, "title": label or id, "desc": purpose, **config }
node = deep copy(现有节点)  或  { "id": node_id }
```
- `parent` 字段按 label 或 id 解析成容器 id；子节点补 `parentId`、容器内位置、`isInIteration/iteration_id` 或 `isInLoop/loop_id`；容器被删则剥掉这些标记回归顶层。
- 容器节点（iteration/loop）：`data.start_node_id = "<id>start"`，宽 808 高 204，并**合成** `<id>start` 节点（`custom-iteration-start` / `custom-loop-start`）。
- 边：`{source, target, sourceHandle?, targetHandle?}`。
- **合成每个容器的入口边** `<容器id>start → 第一个子节点`（refine 时若现有入口目标仍是子节点则沿用）。

---

## 9. 工具节点水合 `_hydrate_tool_nodes`（:1612-1717）

模型只负责"选哪个工具 + 变量绑定"；身份与 schema 来自可信目录：`provider_id/provider_name/provider_type/tool_name/tool_label/tool_description/tool_node_version="2"`、`plugin_id`、`paramSchemas`、`output_schema`；`tool_parameters` 只保留目录声明的 LLM 参数，`tool_configurations` 只保留 form 参数并补默认值；原生 API 的字符串入参改写成 mixed 占位符。再过一次 `_planned_tool_selector_errors`（有歧义的身份在改图之前就抛错）。

---

## 10. 确定性后处理 `_postprocess_graph`（:1864-2031，纯代码，无 LLM）

按执行顺序：

| # | 步骤 | 做什么 |
|---|---|---|
| 1 | `_sanitize_node_ids`（:2751-2829） | 运行时占位符正则只接受 `[a-zA-Z0-9_]` 的节点 id。去掉非法字符，冲突加 `_2/_3`，全是非法字符则 `node_N`；**同步重写**边的 source/target、`parentId`、`start_node_id/iteration_id/loop_id`、`{{#id.var#}}`、`["id","var"]`。先改名再修引用，且只改 id 不改变量名 |
| 2 | `_insert_multi_retrieval_context_templates`（:2866-2964） | ≥ 2 个 knowledge-retrieval 直连同一个 llm 且 context 只选了其一 → 插入一个 template-transform 做扇入，把 context 指向它 |
| 3 | `_layout_top_level_nodes`（:3044-3098） | 顶层节点按拓扑分层：x = 最长路径深度，y = 层内 lane；环上节点停在最深层 + 1。常量 x=80+320d，y=280+160·lane |
| 4 | 默认值（:3247-3268） | 节点：`type="custom"`、title、desc、selected、position、width 244、height 100、sourcePosition/targetPosition；边：`type="custom"`、`sourceHandle="source"`、`targetHandle="target"` |
| 5 | `_repair_branch_edge_handles` | 见 §11 |
| 6 | 边去重 + 边 id | 键 `(source, sourceHandle, target, targetHandle)`；id = 四段拼接 |
| 7 | 边 `data` | `sourceType/targetType`；两端同属一个容器时补 `isInIteration/isInLoop` + 容器 id + zIndex |
| 8 | `_normalize_sys_query_references`（:2037-2120） | advanced-chat 保留 `sys`；workflow 没有 `sys.query` → 改写成 start 节点变量（随后的调和会把它补成表单输入） |
| 9 | `_reconcile_variable_references` | 见 §12 |
| 10 | start 变量规范化 + 共享修复集 | file/file-list 补 `allowed_file_types` 等；无选项的 select 降级为 text-input；`heal_nodes_for_preflight`（`>=`→`≥`、数值条件值转字符串、http body item 类型、authorization 补 type、parameter-extractor 的 query 解包）；`derive_if_else_var_types` |

共享修复集 `heal_nodes_for_preflight`（`graph_normalizers.py:836-874`）是"图在校验前要做的全部确定性修复"的**唯一定义**，生成器和 Dify Builder 的修复通道都调它，防止两边各修各的。

---

## 11. 分支 handle 修复（`graph_normalizers.py:690-799`）

分支节点只按自己声明的 handle 路由：if-else = 各 `case_id` + 隐式 `false`；question-classifier = 各 class id；human-input = 各 action id + 隐式 `__timeout`；任何节点设了 `error_strategy: "fail-branch"` 则加 `fail-branch`（普通节点的成功边仍在 `source` 上）。

Planner 在 Builder 选定 id **之前**就给边起了 handle 名，所以常对不上。修复**只做被迫的**，对每个分支节点三遍：

1. **精确 / 别名 / 名称 / 词干匹配**（`else`→`false`，类别名→class id，`approved`→`approve`；别名匹配和词干匹配冲突时判为不可解）；
2. 仍未匹配的边**共用同一个未知 handle**、且恰好只剩一个未用 handle → 归到它（"一条手臂用自创的名字扇出"）。普通 fail-branch 节点和 fail-branch 手臂还没连线的节点不适用；
3. 走默认 `source` 的边，未用 handle 够分 → 按声明顺序分配。

"未使用"永远不算 `__timeout` 和 `fail-branch`（它们因配置而存在，本就常不接线）。其余歧义情况**原样保留**并返回，交给校验器报 `INVALID_BRANCH_HANDLE`——猜错把 IF/ELSE 对调，比留着报错更糟。

---

## 12. 变量引用调和（runner.py:2037-2749）

**引用的两种写法**：占位符 `{{#node_id.var#}}`（正则 `_VAR_REF_RE` :2156，与运行时 `VARIABLE_PATTERN` 同源）和选择器 `["node_id","var"]`（全字符串二元列表；llm 的结构化输出是三段 `["id","structured_output","field"]`）。
`_collect_refs_in_data`（:2420-2474）递归收割；`_NON_SELECTOR_LIST_KEYS`（default/options/structured_output/required/enum/type…）下的子树不把二元字符串列表当选择器——否则 JSON Schema 的 `required: ["a","b"]` 会被当成引用。

**`_ordered_refs`**（:2325-2343）：收割结果是集合，但下游一律**排序后**处理。注释里写明教训：集合迭代顺序受 `PYTHONHASHSEED` 影响，曾让同一个修复变成"随机成功/随机中止"。

**两遍调和** `_reconcile_variable_references`（:2207-2323）：
- **PASS 1**：引用到 start 节点上未声明的变量 → `_inject_start_variable` 补一个 `paragraph` 输入。先全部声明完，再让第二遍读声明。
- **PASS 2**：仍未解析的引用：
  - start 节点上的带点引用（`docs.url`）：根名是已声明输入 → 修成根；根名什么都不是 → 保留报错（带点的名字永远不会被注入成表单项）。
  - 其它节点：先查已知别名 `_OUTPUT_ALIASES`（http 的 `response`→`body`；llm 的 `output/result/structured_output…`→`text`，且仅当该 llm 没开结构化输出），再退到"**唯一输出**"修复 `_sole_declared_variable`。**code 节点永不猜**（输出名承载代码契约）；iteration/loop 也没有"唯一输出"可猜。
  - 0 个或多个候选输出 → 不动，留给校验器。

**`_declares_variable`（:2503-2634）** 是"某节点是否暴露某变量"的唯一事实表：

| 节点类型 | 判定依据 |
|---|---|
| start | `data.variables[].variable`（带点引用只在 file/json_object 类型下允许） |
| llm | 固定 `text/reasoning_content/usage/finish_reason/files`；`structured_output.<field>` 仅在开启且 schema 非空时 |
| agent / code | 自身配置声明（原生契约 / `outputs` 键） |
| knowledge-retrieval / template-transform / variable-aggregator | 固定 `result` / `output` / `output` |
| parameter-extractor / human-input | `parameters[].name` / `inputs[].output_variable_name` |
| http-request | `body/status_code/headers/files` |
| iteration / loop | `output,item,index` / `output,loop_round` + loop 变量 |
| question-classifier / document-extractor / list-operator | `class_id,class_name` / `text` / `result,first_record,last_record` |
| if-else、容器 start 标记等 | 不产出输出 |

---

## 13. 结构校验 `_validate_structure`（:3275-3415，fail-closed）

按顺序，全部命中即收集（不是遇错即停）：

1. 无节点 → `INVALID_SCHEMA`；2. id 重复；3. start ≠ 1；4. 无终止节点；5. 边端点不存在；6. 环（Kahn；自环单独报，`_collect_edge_cycle_errors` :3417-3463）；7. `parentId/start_node_id/iteration_id/loop_id` 悬空；8. 容器拓扑（无子节点、parent 指向非容器、parent 链成环，:3502-3572）；9. 未安装工具（目录为 `None` 时跳过）；10. 未声明 handle 的分支边；11. http body item 数；12. 未解析的变量引用（`_collect_unresolved_refs` :3612-3660，排序后输出，同一张图错误列表稳定）；13. 原生 HTTP status_code 用了字符串算符。

**逐节点配置校验（模型、prompt 形状等）不在这里**——延后到 `WorkflowService.sync_draft_workflow` 落库时做。

---

## 14. Refine 模式（`/refine`）

`current_graph` 非空即进入：Planner 的 user prompt 多一段"现有图摘要"（只给 id/type/title + 边端点含 sourceHandle，并强指令"指令没提到的原样保留"）；每个保留节点标 `action`；`keep` 节点零 LLM 调用，`update` 节点的现有 data 进 prompt；装配时容器入口边沿用现有目标。输出契约不能为 `keep` 的生产者新增。

---

## 15. 第二条路径：Dify Builder 的外层重试

除了 ⌘K，Dify Builder（对话式建应用）的 `build_nodes`（`services/dify_builder/agent/build.py:1767-1959`）**复用同一个生成器**，但在外面套了一层：

- 指令前缀：拓扑硬指令 + `APPROVED PLAN:`（已批准的计划条目）+ 可选的原始需求/选中的知识库/Agent 绑定；
- `_MAX_GENERATION_ATTEMPTS = 3`：生成 → 补全资源绑定 → `preflight.vet_intents` 审查 + 完整性检查 → 有拒绝就带着**全部结构化错误**（码 + detail + node id）重生成（`_terminal_retry_instruction` :1621-1641；对 `UNRESOLVED_REFERENCE` 另附专门的修法指引）；
- 成功后 `graph_translate.to_intents`（`agent/graph_translate.py`）把图翻译成 `create_node` + `connect` 变更意图。

也就是说：⌘K 路径是"单趟、失败即止"；Builder 路径是"单趟生成器 + 最多 3 次带错误反馈的外层重试"。

---

## 16. 提示词设计要点（为什么效果好）

1. **Planner 刻意短**：只提交最小拓扑，重的（配置 schema、默认值）留给 Builder。
2. **Builder 每次只看一个类型**：system prompt = 通用头 + 该类型速查片段，输出只有 `{"config": {…}}`。
3. **每个 Builder 都能看到完整计划**（`plan_json`）和声明输出契约——并行的孤立调用因此不会各猜各的变量名。
4. **速查片段镜像前端默认值**：生成物与手工拖出来的节点形状一致，能过落库校验和运行时实体校验。
5. **片段里直接写硬规则**：操作符全集（≥/≤/≠ 不写 `>=`）、handle 契约（case_id 必须取计划里已有的 `source_handle`）、"示例输出块里不要写占位符"这类踩过坑的经验。
6. **App 模式段落**防止模型在 chatflow 里凭空发明 start 变量。

---

## 17. 测试资产（Java TDD 的用例来源）

`api/tests/unit_tests/services/workflow_generation/test_runner.py`（7959 行，约 200 个用例）覆盖：动态工具路由、并发上限与 fail-fast、有界片段恢复、推理信封解析、声明输出、auto 模式、Planner schema、装配、变量引用（自动注入 start 变量、sys.query、多检索扇入）、id 消毒（连字符/点/空格、冲突后缀、层叠布局）、分支 handle 修复、环检测、重复 id、流式、文件变量、fail 分支与 http body、原生 HTTP/常量契约消息等。另有 `core/workflow/generator/` 下的 prompts / tool_catalogue / output_contracts 测试。

---

## 18. 对现有参考文档的勘误

- `dify-ai-workflow-generation-源码详解.md` 头部写"2.0.0-beta 系列主线，2025-12"：实际检出是 `1.21.0-161-g95ddb8fe8d`（2026-12-18）。其余章节与代码逐项吻合（行号引用也对）。
- 同文档 §4.2 称失败时"graph 是空骨架（单个 start 节点）"：代码里 `_empty_result()`（runner.py:315-324）返回的是 `nodes: []`、`edges: []`，**没有** start 节点（runner 的 docstring 也这么误写，以代码为准）。
- 该文档未展开的部分本文补上：响应解析（think 信封 + json_repair）、Dify Builder 外层重试、`split_reasoning` 的确切正则。

---

## 19. 复刻清单（逐函数；★ = 必须逐行移植，△ = 换成 admin 引擎语法，✕ = admin 无对应物）

| Dify 函数 | 行号 | 处置 | 说明 |
|---|---|---|---|
| `_iter_generation_events` / `_run_stage` | 732-942 | ★ | 主流程与错误信封原样 |
| `_invoke_with_retry` | 1106-1155 | ★ | 3 次 / 0.5s、1.5s / 只重试瞬态 |
| `_invoke_and_parse_json` | 1157-1249 | ★ | 2 次 / 末尾 user 纠正消息 |
| `parse_workflow_generator_response` + `split_reasoning` | — | ★ | 含 think 信封的正则 |
| `json_repair.loads` | — | ★ | 移植 0.60.1 的解析器（非正则） |
| `_clamp_for_planner` / `_clamp_for_tool_router` | 3663-3706 | ★ | |
| 工具目录构建/格式化/路由/打分 | tool_catalogue.py | △ | 目录 = admin 的 MCP + 插件工具 |
| Planner 提示词 17 条规则 + schema | planner_prompts.py | △ | 节点类型清单与规则按 admin 重写 |
| `_validate_planner_schema` + schema 重试 | 1317-1352 | ★ | 容器起始标记换成 IteratorStart 等 |
| 并行 Builder + fail-fast | 1357-1465 | ★ | |
| Builder 提示词装配 + `validate_config` | 1467-1610 | △ | 速查片段按 admin 重写 |
| `_assemble_parallel_graph` | 1718-1859 | △ | 包装字段换成 admin 节点结构；容器合成换成 block |
| `_hydrate_tool_nodes` | 1612-1717 | △ | MCP/插件节点按目录补身份 |
| `_sanitize_node_ids` | 2751-2864 | △ | admin 的 id 语法更强（见 admin 核对文档） |
| `_layout_top_level_nodes` + 默认值 | 3044-3098, 3247-3268 | △ | 常量按 admin 画布 |
| `_repair_branch_edge_handles` | graph_normalizers.py:690-799 | △ | handle 规则换成 `{id}_{branch}` / `{id}_default` / `{id}_fail` |
| `_reconcile_variable_references`（两遍）+ `_ordered_refs` | 2207-2474 | △ | 引用语法换成 `${id.key}`；声明表换成 `output_params` |
| `_declares_variable` | 2503-2634 | △ | |
| `_insert_multi_retrieval_context_templates` | 2866-2964 | 待定 | admin 无 llm context 概念，头脑风暴定 |
| `_normalize_sys_query_references` | 2037-2120 | ✕ | admin 的 `sys.query` 本就存在 |
| start file/select 规范化 | 3118-3222 | ✕ | admin 无对应类型 |
| `heal_nodes_for_preflight` 共享修复集 | graph_normalizers.py:836-874 | △ | 成员换成 admin 的"引擎拒绝→接受"修复 |
| `_validate_structure` 全部检查 | 3275-3660 | △ | 外加 admin 运行时强约束（见核对文档） |
| refine 模式 | 多处 | 待定 | 是否纳入首期，头脑风暴定 |
| Dify Builder 外层 3 次重试 | build.py:1580-1641 | 待定 | 头脑风暴定 |

> 本表的"处置"是初判，最终以头脑风暴确认后的设计文档为准。
