# 设计：自然语言生成 spring-ai-alibaba-admin 工作流 JSON（Dify 生成逻辑的 Java 复刻）

> 状态：2026-12-19 头脑风暴已定案，按本文实施。实现期间遇到本文没覆盖且只有用户能定的问题才停下来问，其余由实现者裁决并记入台账。
> 事实依据（遇到冲突以它们为准）：
> - Dify 侧：`docs/dify-workflow-generation-源码梳理.md`；源码 `graph/dify/api/services/workflow_generation/runner.py`（@ `95ddb8fe8d`）。
> - admin 侧：`docs/admin-workflow-json-源码与数据核对.md`；源码 `graph/spring-ai-alibaba/spring-ai-alibaba-admin`；数据库样例 `docs/admin-db-snapshot/`。
> - 依赖原版：`docs/reference/json-repair-0.60.1/`、`docs/reference/graphon-0.9.0/reasoning.py`。

---

## 1. 意图

用户要做一个产品功能：在 spring-ai-alibaba-admin（下称 admin）里用自然语言生成工作流。Dify 的同类功能效果很好，所以要求**用 Java 严格复刻 Dify 生成 DSL 的 Python 逻辑**，产出 admin 的工作流 JSON（即 MySQL `application_version.config`）。第一步只做"自然语言 → AI → JSON"，用户手工导入数据库后调试运行；逻辑以后要并回 admin 产品复用。

## 2. 目标、非目标、反目标

**目标**
- G1 输入一条自然语言指令和一个选定的模型，输出一份完整的 admin 工作流 `config` JSON（`nodes` / `edges` / `global_config`）。
- G2 生成的 JSON 导入 admin 后**调试运行能跑出结果**，达到"Dify 建完应用直接能调试"的程度。
- G3 与 Dify 逐函数可追溯：阶段顺序、重试预算、错误码语义不变；每个 Java 类/方法注明对应的 Dify 源码位置。
- G4 核心是纯 Java（不依赖 Spring、数据库、HTTP 服务），以后可作为模块并入 admin。

**非目标（本期不做）**
- 不做界面、不做 HTTP/SSE 接口、不写数据库。
- 不做 refine（修改已有流程）、不做 chatflow/advanced-chat 模式。
- 不支持 Dify 插件工具；工具只认 admin 的 MCP 和插件。
- 不自动导入 admin，也不自动触发调试运行。

**反目标（做出来也算失败）**
- Dify 会 fail-closed 的地方，这里靠猜"修好"了。
- JSON 过了生成器自己的校验，却在 admin 运行时才炸。
- 把密钥、某个工作区专有的 id 写进代码或文档。
- 偏离 Dify 的地方没有记录在 §9 的映射表里。

## 3. 约束

- Java 17，Maven；依赖只有 Jackson（`2.18.2`）和 JUnit 5（`5.11.4`，test）。HTTP 用 JDK 自带 `java.net.http`。
- 工程位置：`<fork>/spring-ai-alibaba-admin/spring-ai-alibaba-admin-generator`，包根 `com.alibaba.cloud.ai.studio.generator`。代码注释用中文；给大模型的提示词用英文（与 Dify 一致）。
- Dify 依赖的 `json-repair 0.60.1` 是 MIT 许可，移植时在源文件头保留其版权声明。
- 复刻 Dify 的测试可作为 Java 测试的用例来源：`graph/dify/api/tests/unit_tests/services/workflow_generation/test_runner.py`。

## 4. 方案与已定决策

**考虑过的做法**
- A. 逐函数移植 Dify 流水线 + 一个 admin 引擎适配层。**选定。** 可追溯、可对照 Dify 升级；admin 专有规则集中可见。
- B. 让 Dify 生成 Dify DSL，再用 admin 现成的 `DifyDSLAdapter` 转换。否决：该适配器把 variable-aggregator、tool、template-transform、answer 标为不支持，且产品要依赖一个跑着的 Dify。
- C. 只借 Dify 思路重写。否决：不满足"严格按照 Dify"。

**头脑风暴定下的决策（2026-12-19）**

| 事项 | 决定 |
|---|---|
| 成功标准 | 导入 admin 后调试运行能跑出结果 |
| 流程 | 先选模型，再输入指令生成；选定的模型既驱动生成，也写进生成的大模型类节点（同 Dify） |
| 冒烟指令 | Dify 推荐示例的第 3 条「查询知识库，然后以 Markdown 格式输出答案」，第 2 条「把文本翻译成多种语言」 |
| 模型与密钥 | `GLM-5.3-Flash`，provider `9ec8c04a`，OpenAI 兼容接口 `https://open.bigmodel.cn/api/paas/v4`；密钥运行时从 Claude Code 的 `~/.claude/settings.json`（`env.ANTHROPIC_AUTH_TOKEN`）读，不打印、不落盘 |
| 代码位置 | 沿用现有独立工程 |
| Dify Builder 外层重试 | 纳入（最多 3 次，带错误反馈） |
| 首期范围 | 词表含全部 18 种可选节点类型；只做从零生成 |
| 资源目录 | 从 admin 库导出一份不含凭据的 JSON 作为输入 |
| json_repair | 完整移植 0.60.1 的解析器 |
| 节点配置知识来源 | A：手写速查片段（Dify 的做法），数据库样例只用于测试，并加一致性检查 |

## 5. 总体架构

```
com.alibaba.cloud.ai.studio.generator
├─ jsonrepair/     json-repair 0.60.1 的移植：JsonRepair.loads(String)
├─ llm/            LlmClient 接口、OpenAiCompatClient、Message、LlmResponse、LlmException
├─ engine/         WorkflowEngine：引擎适配接口（admin 专有事实的唯一入口）
├─ admin/          AdminEngine 实现、节点速查片段、发布校验镜像
├─ generator/      Dify runner 的移植：流水线、提示词、工具目录、装配、后处理、校验
├─ builder/        Dify Builder 的外层重试循环
└─ cli/            命令行测试用例、工作区资源文件读取
```

依赖方向：`cli → builder → generator → engine ← admin`，`generator → llm`、`generator → jsonrepair`。`generator` 包里不允许出现 admin 的节点类型名、handle 格式、id 格式、`${}` 语法——这些只能通过 `WorkflowEngine` 取。

### 5.1 WorkflowEngine（引擎适配接口）

Dify 把这些事实硬编码在 runner 里；移植时收进接口，admin 提供唯一实现。按关注点分五组，聚合为一个接口（方法签名由计划给出）：

| 组 | 承担的 Dify 事实 |
|---|---|
| 词表 | 节点类型清单、容器类型（`_CONTAINER_TYPES`）、生成器拥有的标记类型、使用模型的类型（`_MODEL_NODE_TYPES`）、可声明输出的类型（`_DECLARABLE_OUTPUT_NODE_TYPES`）、工具节点类型 |
| id | 合法 id 的判定与消毒（`_INVALID_ID_CHARS_RE`、`_sanitize_node_ids` 的目标语法） |
| 引用 | 引用的收割与改写（`_VAR_REF_RE`、`_collect_refs_in_data`、`_rewrite_*`）、输出声明表（`_declares_variable`）、别名表（`_OUTPUT_ALIASES`）、唯一输出表（`_sole_declared_variable`）、恒定可解析的命名空间 |
| 分支 handle | 声明的 handle（`declared_branch_handles`）、别名集（`_ELSE_ALIASES` 等）、最终 handle 的拼装 |
| 节点形状 | 装配包装字段、画布默认值与布局常量、容器标记的合成、缺失 start 变量的注入形状、最终序列化 |

### 5.2 内部图表示（流水线期间）

为了逐函数照搬 Dify 的算法，流水线期间用与 Dify 相同的 JSON 树形状（`Map` / `List` / 标量，Jackson 解析，保留字段顺序）：

```
节点  { "id", "type", "position", "parentId"?, "width"?, "height"?,
        "data": { "type", "title", "desc", "selected", "input_params"?, "output_params"?, "node_param"? } }
边    { "id", "source", "sourceHandle", "target", "targetHandle" }
图    { "nodes": [...], "edges": [...], "viewport"?, "global_config"?: {...} }
```

- `data` = Dify 的共享键（type/title/desc/selected）+ admin 节点 `config` 的三个键。Builder 返回的 `config` 原样就是这三个键。
- 容器子节点在流水线期间是**平铺**的（带 `parentId`，边也在同一个 `edges` 列表里），和 Dify 一致；最后一步 `toAdminConfig` 才把子节点和内部边收进容器的 `node_param.block`，并输出 admin 的字段名（`name`、`parent_id`、`source_handle`、`target_handle`）。
- JSON 数值的 Java 类型由 Jackson 决定（`Integer`/`Long`/`BigInteger`/`Double`），流水线不对数值做类型改写。

## 6. 结果信封与错误码

```java
record GenerateResult(Map<String,Object> config,   // admin 的 {nodes, edges, global_config}；失败时为 {nodes:[], edges:[], global_config:默认}
                      String appName, String icon, String message,
                      String error, List<GenerateError> errors)
record GenerateError(String code, String detail, String nodeId)   // nodeId 可为 null
record PlanEvent(String title, String description, String appName, String icon,
                 List<Map<String,Object>> nodes, List<Map<String,Object>> startInputs)
```

- 成功：`error == ""` 且 `errors` 为空。
- Planner/空计划/Builder 阶段失败：`config` 为空骨架。结构校验失败：**保留整张图**并附错误（同 Dify）。
- `error` 是全部 `errors[].detail` 用 `"; "` 拼接（同 Dify `_errors_to_str`）。

**错误码**：Dify 的 17 个原样保留（`INVALID_JSON`、`INVALID_SCHEMA`、`EMPTY_INSTRUCTION`、`INSTRUCTION_TOO_LONG`、`DUPLICATE_NODE_ID`、`GRAPH_CYCLE`、`EMPTY_PLAN`、`UNKNOWN_NODE_REFERENCE`、`INVALID_CONTAINER`、`UNRESOLVED_REFERENCE`、`UNKNOWN_TOOL`、`MISSING_TERMINAL`、`MISSING_START`、`DANGLING_EDGE`、`INVALID_BRANCH_HANDLE`、`INVALID_HTTP_BODY`、`MODEL_ERROR`）。
admin 运行时要求而新增 6 个（来源见 §9.7）：

| 码 | 含义 |
|---|---|
| `MISSING_SUCCESSOR` | 非终止节点没有出边（运行时 preCheck 报错） |
| `MULTIPLE_TERMINAL` | 顶层 `End` 节点多于一个（运行时在第一个成功的终止节点处停止） |
| `INVALID_NODE_ID` | 节点 id 不符合 `{Type}_[A-Za-z0-9]{4}` |
| `MISSING_DEFAULT_BRANCH` | Judge / Classifier 没有 default 分支（运行时无命中即失败或抛异常） |
| `UNWIRED_BRANCH` | 某个已声明的分支/分类/default 没有出边 |
| `UNKNOWN_RESOURCE` | 引用了资源目录里不存在的知识库、模型、MCP 工具或插件工具 |

## 7. 流水线（与 Dify `_iter_generation_events` 逐阶段对应）

```
边界守卫 → [1] 工具目录路由 → [2] Planner → [3] 工具身份预检 → [4] 并行 Builder
→ [5] 装配 → [6] 工具水合 → [7] 后处理 → [8] 结构校验 →（外层）Dify Builder 重试循环
```

**边界守卫**（Dify `_workflow_instruction_guard`）：指令去空白后为空 → `EMPTY_INSTRUCTION`；指令或理想输出超过 10000 字符 → `INSTRUCTION_TOO_LONG`。不调用模型。

**[1] 工具目录路由**（Dify `_resolve_prompt_tool_catalogue`）：目录 ≤ 24 直接注入；> 24 先跑 Tool Router（≤ 5 条查询、每条 ≤ 8 个关键词，temperature 0.1、max_tokens 256），再确定性打分选子集；路由失败回退"置顶 + 目录前 80 个"，永不阻塞生成。目录为空则不注入。

**[2] Planner**（Dify `_run_planner`）：system = 角色与规则 + 输出 schema + 共享规则；user = 指令 + 理想输出 + 工具目录 + 知识库列表。参数钳制同 Dify：temperature 默认 0.2、大于 0.5 压回 0.2；`max_tokens` 未指定时 16384。`_validate_planner_schema` 失败则追加一条 user 纠正消息再试一次。

**[3] 工具身份预检**（Dify `_planned_tool_selector_errors`）：计划里的 tool 选择器无法在目录中唯一解析 → `UNKNOWN_TOOL`，不进 Builder。

**[4] 并行 Builder**（Dify `_run_parallel_node_builders` / `_run_node_builder`）：每个计划节点一次模型调用，线程池 `min(6, 节点数)`，任一失败立即整体失败并取消排队任务。每节点最多 2 次尝试，JSON 解析失败与 `validate_config` 失败共享这一次纠正预算。模型调用本身的瞬态错误另按 3 次 / 0.5s、1.5s 退避重试。

**[5] 装配**（Dify `_assemble_parallel_graph`）：`data = {type, title: label, desc: purpose, **config}`（去掉 config 里的 type/title/desc/selected）；处理 `parent`；容器合成标记节点与出入边；按计划生成边。

**[6] 工具水合**（Dify `_hydrate_tool_nodes`）：MCP / Plugin 节点的身份字段、入参集合、输出声明以资源目录为准覆盖。

**[7] 后处理**（Dify `_postprocess_graph`，纯代码）：
1. id 消毒并改写全部交叉引用（`_sanitize_node_ids`）；
2. 顶层分层布局（`_layout_top_level_nodes`）；
3. 节点与边的默认值（`_fill_node_defaults` / `_fill_edge_defaults`）；
4. 分支 handle 修复（`repair_branch_edge_handles`，三遍，只修被迫的）；
5. 边去重 + 生成边 id（`{source}-{sourceHandle}-{target}-{targetHandle}`）；
6. 变量引用调和（`_reconcile_variable_references`，两遍，引用列表先排序）；
7. 共享修复集（`heal_nodes_for_preflight` 的 admin 成员）。
Dify 的多检索扇入修复、`sys.query` 改写、start 的 file/select 规范化不适用，见 §9.6。

**[8] 结构校验**（Dify `_validate_structure` + admin 追加项，全部命中即收集）：见 §9.7。

**外层循环**（Dify Builder `build_nodes`，`_MAX_GENERATION_ATTEMPTS = 3`）：生成结果有错误时，把**全部**结构化错误（码、detail、node id）拼成纠正指令前缀后重新生成，最多 3 次，首次无错即返回。

## 8. LLM 调用与解析

- `LlmClient.chat(messages, params)`：OpenAI 兼容 `POST {baseUrl}/chat/completions`，非流式，消息只有 system/user。超时连接 10s、请求 300s。只取 `choices[0].message.content` 作为正文（`reasoning_content` 不参与解析）。
- 选定模型默认同时驱动生成（Dify ⌘K 路径）；可用 `--generator-model` 指定另一个模型来驱动 Planner/Builder（Dify Builder 路径的 cognition model 做法），写进节点的仍是选定模型。
- 已实测 `GLM-5.3-Flash` 是推理模型：`max_tokens` 过小时额度被思考占尽、正文为空。因此 Builder 调用不主动设小的 `max_tokens`；正文为空按 `INVALID_JSON` 进入既有的纠正重试。
- 错误分类（2026-12-22 修正，改为严格贴 Dify）：Dify 核心只认三个异常类，`InvokeConnectionError`、`InvokeServerUnavailableError`、`InvokeRateLimitError` 重试，其余不重试（`api/services/workflow_generation/runner.py:266-269`）；状态码到异常类的映射由供应商插件决定，这里采用 GLM（智谱）插件的规则（`dify-official-plugins` 的 `models/zhipuai/models/_common.py:49-81`，留档在 `docs/reference/dify-plugins/`）：连接失败/超时、HTTP 429、HTTP ≥ 500 为瞬态（`TransientLlmException`）；其余状态码（400、401、403、404、408、409、422、425 等）为永久（`PermanentLlmException`）。瞬态最多 3 次尝试，退避 0.5s、1.5s；永久不重试。响应解析结果为非对象的 JSON（或 200 但响应体不是 JSON 对象）按 Dify 的基类 `InvokeError` 处理，即不重试。
- 响应解析 `parseWorkflowGeneratorResponse(text)` = Dify `parse_workflow_generator_response`：先按 graphon `split_reasoning(text, "separated")` 的规则剥离开头成对的 `<think>…</think>` 信封，再交给 `JsonRepair.loads`。未闭合的 `<think>` 视为没有回答。剥离后仍有正文则整段原样保留。
- `JsonRepair.loads`：先按标准 JSON 解析（接受 `NaN`/`Infinity`，重复键后者覆盖），失败才走移植的修复解析器。解析器异常信息里不夹带响应原文。
- 密钥解析顺序（CLI）：环境变量 `SAAGEN_LLM_API_KEY` → `~/.claude/settings.json` 的 `env.ANTHROPIC_AUTH_TOKEN` → `--api-key-file`。任何日志、输出文件、异常信息里不得出现密钥。

### 8.1 为什么不用仓库里现成的 OpenAI 通路（可选替换路径）

仓库里已经有三样东西能发 OpenAI 兼容请求，都查过（2026-12-22）：

| 现成物 | 位置 | 是什么 |
| --- | --- | --- |
| `OpenAiApi` / `OpenAiChatModel` / `OpenAiChatOptions` | Spring AI 框架（admin 的 `server-core`、`server-start` 已依赖 `spring-ai-openai`） | 官方的 OpenAI 兼容实现，`baseUrl` + `apiKey` + 模型名即可指向任何兼容端点 |
| `OpenAiChatClientFactory` | `spring-ai-alibaba-admin-server-start/.../service/client/` | admin 自己包的一层，把参数映射到 `OpenAiChatOptions` |
| `ModelFactory` + `ModelExecuteManager` | admin `server-core` | admin 的统一模型入口，按 provider 取 `ChatModel`；`ModelExecuteManager.stream(...)` 执行调用 |

**为什么不换**（三条，按重量排序）：

1. **分层约束**：`generator-core` 只依赖 Jackson，`GeneratorLayeringTest` 机械禁止它 import admin 与 Spring。换成 Spring AI 的 `OpenAiChatModel` 会把 Spring 拖进 core，直接违反这条边界。
2. **逐函数可核对性**：`OpenAiCompatClient` 要承载 Dify 的三个行为——① 把 HTTP 错误分成瞬态/永久（§8 的 GLM 映射）；② 异常文案先把密钥涂成 `***` 再截断；③ 取出 token 用量与 `finish_reason`。这三件事在现成通路里都没有：`ModelExecuteManager` 里没有任何 retry / 429 / timeout / catch；Spring AI 抛的是它自己的异常类型，要映射到 Dify 的四类得另写一层；异常里的服务端返回体要自己涂密钥。换掉之后，"与 Dify 一致"会从"能逐行核对"变成"需要论证"。
3. **测试成本**：现在的测试用本地 `HttpServer` 假服务，离线、能精确断言请求体与每种状态码的分类。换成 Spring AI 要接它的 mock 体系，验证更间接。

**要换的正确做法**：在 `generator-integration`（那一层本来就允许依赖 admin）里实现一个新的 `LlmClient`，内部走 `ModelFactory` / `OpenAiChatClientFactory`，而 §8 的错误分类与密钥涂改**继续留在外面**（即包住那个实现，或抽成装饰器）。`generator-core` 只认 `LlmClient` 接口，所以换实现不动 core——接口抽象就是为这个留的。

**两个适配注意**：admin 那套走 Spring AI 的流式接口（`Flux<AgentResponse>`），本设计是非流式，适配时要显式收流并取出正文与用量；`InvokeConnectionError` / `InvokeServerUnavailableError` / `InvokeRateLimitError` 的重试语义在 Spring AI 里没有对应物，不能指望它替我们重试。

## 9. admin 引擎适配规则

### 9.1 词表（Planner 可选的 18 种）

`Start`、`LLM`、`Retrieval`、`Script`、`Judge`、`Classifier`、`Iterator`、`Parallel`、`VariableHandle`、`VariableAssign`、`ParameterExtractor`、`MCP`、`API`、`Plugin`、`AppComponent`、`Input`、`Output`、`End`。

| 角色 | 类型 |
|---|---|
| 生成器拥有、Planner 不得产出 | `IteratorStart`、`IteratorEnd`、`ParallelStart`、`ParallelEnd` |
| 容器 | `Iterator`、`Parallel` |
| 使用选定模型 | `LLM`、`Classifier`、`ParameterExtractor` |
| 可声明输出（`node_outputs` 只对这些类型生效） | `Script`、`ParameterExtractor`、`VariableHandle` |
| 工具节点 | `MCP`、`Plugin` |
| 终止节点（豁免出边检查） | `End`、`IteratorEnd`、`ParallelEnd` |
| 不产出可引用输出 | `Judge`、`VariableAssign`、`Output`、`End`、四种容器标记 |

`AppComponent` 仅在资源目录列出应用组件时才可选。

### 9.2 节点 id

- 最终 id 必须匹配 `^{Type}_[A-Za-z0-9]{4}$`（手工绘制的样例是大小写混合，如 `LLM_9V8G`；生成器自己产出的后缀一律小写）。`End_`、`IteratorEnd_`、`ParallelEnd_` 前缀是 admin 运行时的强约束；字母开头的下划线形式保证 OGNL 路径安全。
- 消毒规则（对应 Dify `_sanitize_node_ids`）：Planner 的 id（如 `node1`）已合法**且未被占用**则保留；否则新 id 的后缀 = `CRC32(旧id 的 UTF-8 字节)` 当作无符号 32 位整数、转 36 进制（小写 `0-9a-z`）**左补零到 7 位再取前 4 位**（补零不能省：`node2` 的 base36 只有 6 位，不补零会得 `80oc` 而非 `080o`）；候选被占用时对 `旧id + "#" + 序号`（序号从 1 起）重新哈希——注意**第一个候选就是 `suffixFor(旧id)` 本身**，"合法但已被占用"的 id 也走这条；无论走哪条分支，最终 id 都要写进 `used`；合成标记与容器同后缀（容器 `Iterator_k3q9` → `IteratorStart_k3q9` / `IteratorEnd_k3q9`）。id 在整张图（含容器子节点）内唯一。
- 同步改写：边的 source/target、`parentId`、所有字符串里的 `${…}` 引用、`value_from=refer` 的裸表达式、边 handle 里的节点 id。

### 9.3 变量引用

- 写法 `${表达式}`，表达式字符集 `[0-9a-zA-Z\-\._\[\]]+`。来源节点 id 段不含 `.`。
- 命名空间：`sys.query`、`sys.history_list` 恒定可解析；`conversation.<key>` 必须在 `global_config.variable_config.conversation_params` 中声明；其余以节点 id 为根。
- 容器子节点可引用 `${容器id.<入参key>}`、`${容器id.index}`、`${容器id.<variable_parameters 的 key>}`。容器 `output_params[].value` 里的 `${子节点id.[key]}` 是跨轮投影，按"子节点 + key"校验声明。
- 数据库样例 LLMNode（version 10002、10020）的 End 节点引用了工作流里不存在的 `Script_kAXJ`——样例自身的小瑕疵；校验器对它必须报且只报这一条 `UNKNOWN_NODE_REFERENCE`，作为真实反例使用。
- 收割范围：节点 `data` 下所有字符串里的 `${…}`，以及 `value_from=refer` 且不带 `${}` 的 `value` 字符串。带点的引用只校验根，深度留给运行时。

**输出声明表**（Dify `_declares_variable` 的 admin 版）

| 类型 | 判定依据 |
|---|---|
| Start、Input | `output_params[].key` |
| LLM | 固定 `output`、`reasoning_content` |
| Classifier | 固定 `subject`、`thought` |
| Retrieval | 固定 `chunk_list` |
| MCP | 固定 `output` |
| Script、Plugin、AppComponent | `output_params[].key` |
| Iterator、Parallel | `output_params[].key` ∪ `input_params[].key` ∪ `{index}` ∪（Iterator 的）`variable_parameters[].key`——后三项只在容器体内可见，但引用收割不携带"引用者是谁"，与 Dify 对 iteration 的处理一致，全部接受 |
| ParameterExtractor | `extract_params[].key` ∪ `{_is_completed, _reason}` |
| VariableHandle | template → `output`；json → `json_params[].key`；group → `groups[].group_name` |
| API | `output_type=primitive` → `output`；否则 `output_params[].key` |
| Judge、VariableAssign、Output、End、容器标记 | 不声明任何输出 |

**别名表**（Dify `_OUTPUT_ALIASES` 的 admin 版）：仅 LLM 的 `text`/`result`/`output_text` → `output`。**唯一输出表**：LLM → `output`；Retrieval → `chunk_list`；MCP → `output`；VariableHandle(template) → `output`。其余类型不猜（Script、ParameterExtractor、VariableHandle(json/group) 的输出名承载自身契约，同 Dify 对 code 的处理）。

**两遍调和**：PASS 1 把指向 Start 未声明 key 的引用补成 Start 输入 `{key, type: "String", desc: 首字母大写的 key}`；带点的引用不注入。PASS 2 对仍未解析的引用：Start 上带点且根已声明 → 修成根；其它节点按别名表、再按唯一输出表修复；都不行则保留给校验器。`sys` 命名空间跳过。

### 9.4 分支 handle

Planner 的边用 `source_handle` 写**分支键**；Builder 必须让 Judge 的 `branch.id`、Classifier 的 `condition.id` 与计划里的分支键一致（Dify 的 HANDLE CONTRACT）。default 分支的键固定为 `default`，失败分支的键固定为 `fail`。

- 修复在**分支键**层面照搬 Dify 的三遍算法：声明键 = 非 default 的分支/分类 id + 隐式的 `default`；`else / otherwise / default…` → `default`；只有一个条件分支时 `if / then / yes / true…` → 该分支；分类按 `subject` 名称匹配；`success / ok…` → 默认 handle；`fail / error / timeout…` → `fail`（仅 try_catch 为 failBranch 的节点）。歧义保留给校验器。
- 修复后拼装最终 handle：普通成功边 → `{源节点id}`；分支键 `default`（Judge/Classifier 的默认分支）→ `{源节点id}_default`；其它分支键 k → `{源节点id}_{k}`；`fail` → `{源节点id}_fail`。`target_handle` 恒为 `{目标节点id}`。
- `fail` 分支只对 `node_param.try_catch_config.strategy == "failBranch"` 的 `Script` / `API` / `Plugin` / `MCP` 节点有效。

### 9.5 节点装配、容器、布局

- 顶层节点：`width` 320；布局 x = 12 + 470 × 最长路径深度，y = 12 + 340 × 层内序号（Kahn 分层，环上节点停在最深层 + 1，同 Dify）。
- 容器：`height` 400；标记节点相对位置 `IteratorStart`/`ParallelStart` = (50, 152)，`IteratorEnd`/`ParallelEnd` = (375 + 430 × n, 152)，第 i 个子节点 = (375 + 430 × i, 152)；`width` = 375 + 430 × n + 260（n 为真实子节点数）。容器宽高仅为画布显示。
- 装配容器时合成：一个起始标记、一个结束标记、边 `起始标记 → 第一个子节点`、以及**容器内没有出边的每个子节点 → 结束标记**（admin 需要显式的结束标记，Dify 没有）。
- 最终序列化 `toAdminConfig`：节点 `{id, name, type, desc?, config: {input_params, output_params, node_param}, position, width, height?, parent_id?}`；子节点与"两端同属该容器"的边收进 `node_param.block`；边 `{id, source, source_handle, target, target_handle}`；顶层输出 `{nodes, edges, global_config}`。
- `global_config`：`history_config: {history_switch: false, history_max_round: 5}`；`variable_config.conversation_params` 来自计划的 `conversation_variables`（见 §10）。

### 9.6 后处理的取舍

| Dify 步骤 | admin 处置 | 原因 |
|---|---|---|
| 多检索扇入插入 template-transform | 不做 | admin 没有 LLM context 选择器；一个 Retrieval 可挂多个知识库 |
| `sys.query` 改写为 start 变量 | 不做 | admin 调试表单固定提供 `sys.query` |
| start 的 file/select 规范化 | 不做 | admin 无对应类型 |

**共享修复集**（admin 成员，只把"引擎拒绝的形状"变成"引擎接受的形状"，歧义不动）：
1. `normalizeValueFrom`：`input_params` / `json_params` 元素缺 `value_from` 时，字符串 `value` 含 `${` → `refer`，否则 → `input`。
2. `normalizeClassifierDefaultFirst`：`default` 条目不在首位时移到下标 0。
3. `stampSelectedModel`：LLM / Classifier / ParameterExtractor 的 `node_param.model_config` 里 `model_id`、`provider` 以选定模型覆盖，`mode` 缺省补 `chat`，`params` 缺省补 `[]`，`vision_config` 缺省补 `{enable: false, params: []}`。

### 9.7 结构校验清单

Dify 原样移植：无节点、id 重复、start ≠ 1、无终止节点、边端点不存在、环（Kahn，自环单独报）、`parentId` 悬空、容器拓扑（无子节点、parent 指向非容器、parent 链成环）、未安装工具（未提供目录时跳过）、未声明 handle 的分支边、未解析的变量引用（排序后输出）。

admin 追加（都带 node id）：
- 每个非终止节点至少一条出边 → `MISSING_SUCCESSOR`；顶层 `End` 恰好一个 → 否则 `MULTIPLE_TERMINAL`。
- id 不符合 §9.2 → `INVALID_NODE_ID`。
- Judge / Classifier 必须有 default 分支 → `MISSING_DEFAULT_BRANCH`；每个已声明分支/分类/default 至少一条出边 → `UNWIRED_BRANCH`。
- 容器边必须两端同属一个容器；子节点的 `parentId` 必须指向容器。
- `knowledge_base_ids`、MCP/插件工具、选定模型必须存在于资源目录（提供目录时）→ `UNKNOWN_RESOURCE`。
- **发布校验镜像**：逐节点复刻 admin 各处理器 `checkNodeParam` 的规则（清单见 admin 核对文档 §5），失败 → `INVALID_SCHEMA`。

Dify 的 `INVALID_HTTP_BODY` 与原生 HTTP 条件检查不适用（admin 的 API 节点结构不同）。

### 9.8 节点速查片段（Dify `_NODE_SNIPPETS` 的 admin 版）

每种 Planner 可选类型一段，内容 = 最小合法的 `config` JSON 示例 + 硬规则，依据三处写成：前端 `frontend/packages/main/src/pages/App/Workflow/nodes/<Type>/schema.tsx` 与 `constant/index.ts` 的默认值、数据库样例、处理器源码。**每段片段必须满足的自检**：示例 JSON 能解析；能过 §9.7 的发布校验镜像；字段名与数据库样例一致。

片段里必须写明的硬规则（不限于）：
- 通用：`input_params` 每个元素显式写 `value_from`（`refer` / `input`）；引用一律 `${节点id.键}`；只用计划里的节点 id；不要写 `id`、`name`、`type`、`position`、`width`；容器节点不要写 `node_param.block`。
- Judge：`branches` 必须含 `{id: "default", label}`；非 default 分支的 `id` 必须取计划里该节点出边的 `source_handle`；`operator` 只能用 admin 的 17 个算子且左值 `type` 在其作用域内；`logic` 为 `and` / `or`。
- Classifier：`conditions[0]` 必须是 `{id: "default", subject: ""}`；其余 `id` 取计划的 `source_handle`；`subject` 非空。
- Iterator / Parallel：`input_params` 是数组来源；子节点用 `${容器id.键}` 取当前项；容器输出用 `${子节点id.[键]}` 收集。
- LLM：提示词是单串 `${}` 模板；示例输出块里不要写占位符（Dify 同款经验）。
- Script：必须定义 `main()` 并返回 dict；返回的键与 `output_params` 一致；`script_type` 为 `python` 或 `javascript`。
- End：`output_type` 为 `text` 时 `text_template` 非空，为 `json` 时 `json_params` 非空。
- API：`method` ∈ get/post/put/delete/patch；占位 URL 必须改成引用 start 变量。

## 10. 提示词体系（admin 版）

**Planner system**：Dify 的角色段 + admin 节点类型清单 + 规则 + 输出 schema + 共享规则。规则逐条对应 Dify 的 17 条，改写要点：

| Dify 规则 | admin 版 |
|---|---|
| 1-2 恰好一个 start；以 end/answer 结束 | 恰好一个 `Start`；恰好一个顶层 `End`；不要生成容器标记节点 |
| 3-4 精简；复杂场景用控制流 | 分支 → `Judge`（确定性取值判断）或 `Classifier`（语义/意图路由，必须给出分类及示例）；逐项处理且可并发 → `Parallel`；逐项处理且需要顺序或提前终止 → `Iterator`；字符串拼接/取第一个非空 → `VariableHandle`；跨分支传值 → 会话变量 + `VariableAssign`；中途展示 → `Output` |
| 5 已安装工具优先 | 资源目录里的 MCP / 插件工具能做的步骤必须用 `MCP` / `Plugin`，其次 `API`，再次 `Script`，最后才是 `LLM` |
| 6-7 标签与目的 | 标签 ≤ 25 字符；工具节点带结构化 `tool` 选择器 |
| 8 容器 | 容器先列，子节点用 `parent`；子节点只能连到同一容器内 |
| 9 应用名与图标 | 同 Dify |
| 10 start_inputs | 类型用 admin 的 `ParameterTypeEnum`（`String`、`Number`、`Boolean`、`File`、`Array<String>`…）；用户的 query 可直接用 `${sys.query}` |
| 11-14 id、边、action、严格 JSON | 同 Dify（action 本期不用） |
| 15 mode 回显 | 删除（admin 只有一种模式） |
| 16 node_outputs | 只对 `Script`、`ParameterExtractor`、`VariableHandle` 声明 |
| 17 node_output_contracts | 同 Dify |

admin 新增的输出键：`conversation_variables: [{key, type, desc, default_value?}]`（工作流需要跨节点共享的可变状态时声明）。Retrieval 节点的 `purpose` 里要点名要用的知识库名称。

**Planner user**：`# User instruction` / `[理想输出]` / `[相关工具]` / `[可用知识库]`（id、名称、描述）/ 结尾指令。

**Node Builder**：结构与 Dify 相同（通用头 + 该类型速查片段 + 用户消息各段）。admin 差异：`model_section` 给出 `provider` 与 `model_id`；Retrieval 节点多一段知识库列表；MCP / Plugin 节点给选中工具的身份与参数；`mode_section` 固定说明"`${sys.query}` 是用户输入，用户提供的其它输入只能来自 Start 声明的变量"。

**回复语言**：节点标题、目的、输入描述用 `--reply-language` 指定，默认 `zh-CN`；JSON 键、枚举、标识符、代码保持不变（同 Dify `_reply_language_instruction`）。

## 11. 资源目录与工具路由

- 输入是一份 JSON 文件（`--resources`），由脚本从 admin 库导出，**不含凭据**：
  ```jsonc
  { "models":            [ { "provider", "model_id", "mode" } ],
    "knowledge_bases":   [ { "kb_id", "name", "description", "document_count" } ],
    "tools":             [ { "provider_type": "mcp" | "plugin", "provider_name", "tool_name",
                             "tool_label", "description", "tool_id"?,
                             "parameters": [ { "key", "type", "required", "desc" } ],   // 可缺省 = 未知
                             "outputs": [ { "key", "type" } ] } ],
    "mcp_servers":       [ { "server_code", "name", "description" } ],   // 仅供参考，不可选
    "app_components":    [ { "code", "name", "description" } ] }
  ```
- 工具条目的键是 `(provider_name, tool_name)`：MCP 的 `provider_name` = `server_code`，插件的 `provider_name` = `plugin_id`。
- **`parameters` 缺省与 `[]` 含义不同**：字段缺失表示"参数未知"（MCP 工具的参数不在库里，导出时不写该字段），水合**不**过滤这类节点的 `input_params`；`parameters: []` 表示"该工具无入参"，水合把 `input_params` 过滤为空。这是对 Dify `_hydrate_tool_nodes` 的一处有意偏离（Dify 的目录总是带真实参数 schema）。
- 资源文件由控制者从 admin 库只读导出一次（只查不含凭据的列，查询语句收录在 `generator-core/tools/` 下备查）；实现者不连接数据库。
- Dify `tool_catalogue.py` 的格式化、打分、路由、查找逐函数移植，`provider_type` 取值改为 `mcp` / `plugin`。
- 工具名或参数未知的 MCP 服务不进 `tools`（Planner 无法正确使用），只列在 `mcp_servers` 里。实际导出结果见 `docs/workspace-resources.json`。
- 不提供资源文件时：工具目录为空且关闭工具与资源校验（同 Dify 目录构建失败的降级）。

## 12. 命令行测试用例

```
mvn -q exec:java -Dexec.mainClass=com.alibaba.cloud.ai.studio.generator.cli.GenerateWorkflowCli -Dexec.args=" \
  --instruction '查询知识库，然后以 Markdown 格式输出答案' \
  --model GLM-5.3-Flash --provider 9ec8c04a --base-url https://open.bigmodel.cn/api/paas/v4 \
  --resources docs/workspace-resources.json --out generated [--generator-model GLM-5.4] [--reply-language zh-CN]"
```

- 输出 `generated/<yyyyMMdd-HHmmss>-<指令前 20 字>/config.json`（admin 的 `config`）和 `result.json`（完整信封）。
- 控制台依次打印计划事件、每次模型调用的阶段与耗时、最终错误列表；不打印密钥。
- 退出码：成功 0，失败 1。

## 13. 测试策略与验收

**测试层次**
1. 单元测试（脚本化假模型，不联网）：移植 Dify `test_runner.py` 中对应的用例——重试预算、并发上限与 fail-fast、错误信封、Planner 契约、装配、布局、id 消毒、handle 修复、环检测、两遍调和、校验清单。
2. 黄金测试：`docs/admin-db-snapshot/` 里完整的数据库样例必须通过结构校验与发布校验镜像（草稿、单节点样例按已知失败处理）；每段速查片段通过自检。
3. `JsonRepair`：移植 json-repair 自带测试中的用例。
4. 实况测试（设 `SAAGEN_LIVE=1` 才运行）：真实调用 GLM-5.3-Flash。

**验收标准**
- `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test` 全绿。
- 实况运行 Dify 示例第 3 条与第 2 条各 3 次：每次输出都通过结构校验（`errors` 为空）至少 2 次；未通过的次数里不得出现校验器漏放的错误。
- 用户把一份输出导入 admin，调试运行得到结果。

## 14. 留给实现者决定

- `WorkflowEngine` 及各类的具体方法签名、包内类的拆分粒度（遵循 §5 的依赖方向）。
- 测试用例的具体写法与命名。
- 日志用 `java.util.logging`，格式参照 Dify 的日志文案。
- 速查片段的英文措辞（须覆盖 §9.8 列出的硬规则）。

## 附录：Dify 函数 → 本设计的对应

| Dify（runner.py 行号） | 对应章节 | 处置 |
|---|---|---|
| `_iter_generation_events` 732-914、`_run_stage` 916-942 | §7 | 原样 |
| `_invoke_with_retry` 1106-1155、`_invoke_and_parse_json` 1157-1249 | §7[4]、§8 | 原样 |
| `parse_workflow_generator_response` + `split_reasoning` | §8 | 原样 |
| `json_repair.loads` | §8 | 移植 |
| `_clamp_for_planner` / `_clamp_for_tool_router` 3663-3706 | §7[2] | 原样 |
| `tool_catalogue.py` 构建/格式化/打分/路由/查找 | §7[1]、§11 | `provider_type` 取值适配 |
| Planner 提示词与 `_validate_planner_schema` 1254-1352 | §10、§7[2] | 提示词按 admin 重写；校验原样（标记类型替换） |
| `_run_parallel_node_builders` / `_run_node_builder` 1357-1610 | §7[4]、§9.8 | 装配原样；速查片段与 `validate_config` 按 admin |
| `_assemble_parallel_graph` 1718-1859 | §7[5]、§9.5 | 包装字段与容器合成适配 |
| `_hydrate_tool_nodes` 1612-1717 | §7[6] | MCP / 插件适配 |
| `_sanitize_node_ids` 2751-2864 | §9.2 | id 语法适配 |
| `_layout_top_level_nodes` 3044-3098、默认值 3247-3268 | §9.5 | 常量适配 |
| `repair_branch_edge_handles`（graph_normalizers.py:690-799） | §9.4 | 键层面原样 + 拼装 |
| `_reconcile_variable_references` 2207-2323、`_ordered_refs`、收割/改写 2325-2474 | §9.3 | 语法与声明表适配；两遍与排序原样 |
| `_declares_variable` 2503-2634、别名/唯一输出 2641-2749 | §9.3 | 表适配 |
| `_insert_multi_retrieval_context_templates` 2866-2964 | §9.6 | 不做 |
| `_normalize_sys_query_references` 2037-2120、start file/select 规范化 3118-3222 | §9.6 | 不做 |
| `heal_nodes_for_preflight`（graph_normalizers.py:836-874） | §9.6 | 成员替换 |
| `_validate_structure` 3275-3660 | §9.7 | 原样 + admin 追加 |
| refine 相关逻辑 | — | 本期不做 |
| Dify Builder `build_nodes` 外层循环（build.py:1580-1641） | §7 | 纳入 |
