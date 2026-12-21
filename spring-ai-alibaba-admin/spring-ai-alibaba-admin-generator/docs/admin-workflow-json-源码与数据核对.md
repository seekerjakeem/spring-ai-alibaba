# spring-ai-alibaba-admin 工作流 JSON：源码与数据库核对

> 目的：为"自然语言 → admin 工作流 JSON"的生成器提供**以源码和数据库为准**的事实底稿。
> 源码基线：`graph/spring-ai-alibaba` @ `4c213a89a`（含工作区未提交改动），模块 `spring-ai-alibaba-admin`。
> 数据基线：本机 docker `mysql`（端口 3306，库 `admin`）`application_version` 表 28 条记录，已只读导出到 `admin-db-snapshot/application_version/<id>.json`（不含任何凭据）。
> 参考文档 `graph/workflow-node-config-reference-v2.md`（下称 v2 手册）逐项核对过：结构、字段、handle 规则均与源码一致；本文只记录**补充**和**需要特别强调的运行时强约束**。
> `Input`、`AppComponent` 两个节点没有数据库样例，且本轮未逐行读处理器，标为"未核对"。

路径简写：
- `RUNTIME` = `spring-ai-alibaba-admin-server-runtime/src/main/java/com/alibaba/cloud/ai/studio/runtime/domain/workflow`
- `CORE` = `spring-ai-alibaba-admin-server-core/src/main/java/com/alibaba/cloud/ai/studio/core`
- 处理器在 `CORE/workflow/processor/impl/<Type>ExecuteProcessor.java`

---

## 1. 存储位置

- 草稿/发布的图都存在 `application_version.config`（longtext，JSON 字符串）；表另有 `app_id`、`workspace_id`、`status`、`version`、`description`、`creator`、`modifier`。
- 应用元信息在 `application`（`app_id` 唯一、`name`、`description`、`icon`、`type=workflow`、`status`、`source`）。**`application` 表没有 config 列**（v2 手册提到的 `config_str / pub_config_str` 是实体上的非持久化字段）。
- `application_version.status` 取值在库里见到 0/1/2/3（含义未核对枚举，生成器不依赖）。

数据库样例（按节点类型取最新一版）：

| 节点类型 | 样例 version.id | 应用名 |
|---|---|---|
| Start + End 空壳 | 10012 | Workflow_bIlw |
| LLM | 10020 | LLMNode（v4） |
| Script | 10005 | ScriptADD（v2） |
| Retrieval | 10026 | Workflow_KB（v2） |
| Judge（+2×VariableAssign） | 10018 | Workflow_ifElse |
| Classifier（+3×VariableAssign） | 10024 | Workflow_intend（v2） |
| Iterator（block 内 VariableHandle） | 10021 | Workflow_LOOP |
| Parallel（block 内 2×LLM） | 10025 | Workflow_branch |
| VariableHandle（template） | 10014 | Workflow_Variable Processing |
| VariableAssign | 10016 | Workflow_Variable Assignment |
| ParameterExtractor | 10027 | Workflow_parameterExetractor（v2） |
| MCP | 10007 | Workflow_MCP |
| API | 10015 | Workflow_API（v2） |
| Plugin | 10011 | Workflow_Plugin（v2） |

---

## 2. 结构（`RUNTIME/Node.java`、`Edge.java`、`CommonParam.java`、`CORE/workflow/WorkflowConfig.java`）

```jsonc
{
  "nodes": [{
    "id": "LLM_9V8G", "name": "LLM1", "type": "LLM",
    "config": { "input_params": [...], "output_params": [...], "node_param": {...} },
    "position": { "x": 482, "y": 12 }, "width": 320
  }],
  "edges": [{ "id": "A-A-B-B", "source": "A", "source_handle": "A", "target": "B", "target_handle": "B" }],
  "global_config": {
    "history_config": { "history_switch": false, "history_max_round": 5 },
    "variable_config": { "conversation_params": [ { "key", "type", "desc", "default_value" } ] }
  }
}
```

- 参数项 `CommonParam`：`key`、`type`、`desc`、`value`、`value_from`（`refer | input | clear`）、`required`、`default_value`；`OutputParam` 多一个 `properties[]`。
- 类型枚举 `ParameterTypeEnum`：`String`、`Number`、`Boolean`、`File`、`Object`、`Array<String|Number|Boolean|Object|File>`。
- `NodeTypeEnum` 24 个值；有处理器的 22 个见 §5。`AppCustom`、`AgentGroup` 无普通工作流处理器，不能生成。
- `position / width / height / parent_id` 只给画布用，运行时不读（容器子节点的 `parent_id` 也是画布元数据，运行时读的是 `node_param.block`）。

---

## 3. 变量引用与解析（`CORE/utils/common/VariableUtils.java`）

- 写法 `${表达式}`（`VAR_EXPR_PATTERN` = `\$\{([^}]*)\}`，:61）。表达式合法性 `[0-9a-zA-Z\-\._\[\]]+`（`VALID_EXPRESSION_PATTERN`，:58）——**不含空格、`#`、`{}`、`$`**。
- `value_from=refer` 的取值（`getValueFromContext` :177-205）：先去掉 `${}` 取表达式 → 先按整个表达式查变量表顶层键 → 查不到再用 OGNL 逐层下钻（`[` `]` 被换成 `{` `}` 以支持数组取值）。`value_from` 为空时按 `refer` 兜底，但 `constructInputParamsMap`（`AbstractExecuteProcessor.java:579-610`）直接 `valueFrom.equals(...)`，为 null 会 NPE → **生成时 `value_from` 必须显式写出**。`getExpressionFromBracket` 也接受不带 `${}` 的裸表达式。
- 文本模板替换 `replaceTemplateContent`（`AbstractExecuteProcessor.java:618-641`）：找出全部 `${key}`；取到 null → 替换成空串；Map/List → JSON 串；其它 → 字符串。
- End/Output 的文本模板走 `OutputExecuteProcessor.handleTextTemplate`（:86-205）：按第一个 `.` 切出源节点 id，`sys.`/`conversation.` 直接取；否则查图里有没有该节点，再从该节点结果输出里按子路径取。所以 **`${源节点id.键}` 的源节点 id 段不能含 `.`**。
- 变量表写入：`handleVariables`（`AbstractExecuteProcessor.java:210-228`）在节点成功后把它的输出 Map 挂到 `variablesMap[节点id]`（Output 节点除外；End 也不写）。所以下游能引用什么 = 该节点**实际输出的键**。
- 命名空间：`sys.query`、`sys.history_list`（`CORE/workflow/constants/WorkflowConstants.java`）；`conversation.<key>`（`global_config.variable_config.conversation_params` 里声明的会话变量，Start 节点从 Redis 读初值）。
- **`sys.query` 在 admin 的工作流里总是存在**：`WorkflowController.debugInit`（server-start `admin/builder/controller/WorkflowController.java:205-250`）用 Start 的 `output_params` 生成调试表单，并**固定追加**一个 `source=sys` 的 `query` 输入。数据库里 Retrieval / Classifier / ParameterExtractor / MCP / Plugin 样例的输入全部是 `${sys.query}`。

---

## 4. 运行时语义（决定生成器必须保证什么）

出处：`CORE/workflow/runtime/WorkflowExecuteManager.java`、`CORE/workflow/WorkflowInnerService.java`、`AbstractExecuteProcessor.java`。

| # | 约束 | 出处 | 违反后果 |
|---|---|---|---|
| R1 | **节点 id 前缀**：`End_`、`IteratorEnd_`、`ParallelEnd_` 开头的节点才豁免"必须有出边"检查 | `preCheck` :179-190 | 其它类型无出边 → "the current node has no successor node" |
| R2 | 每个非终止节点**至少一条出边** | 同上 | 同上 |
| R3 | 图是 JGraphT `DirectedAcyclicGraph`；边的端点必须是已加入的顶点 | `constructGraph` :383-390 | 端点不存在或自环 → `IllegalArgumentException`；成环 → `GraphCycleProhibitedException` |
| R4 | 同一对 `(source, target)` **可以**有多条边（2026-12-19 用 jgrapht-core 1.5.2 按 `constructGraph` 的构造方式实测）；Judge 的多个分支汇到同一个节点是允许的 | 同上 | — |
| R5 | 结束判定取**第一个** id 以 `End_`/`IteratorEnd_`/`ParallelEnd_` 开头的节点，它成功即停 | `needStop` :491-520 | 多个终止节点时行为依赖遍历顺序；建议**恰好一个**终止节点（含 block 内） |
| R6 | 多入边节点要等所有前驱到终态；前驱 FAIL 则自己永不执行 | `canExecute`、`executeNodeWork` :529-625 | 分支汇合处需要各分支都能走到 |
| R7 | 分支节点未选中本节点的，本节点 SKIP | `executeNodeWork` :563-594 | 正常的分支语义 |
| R8 | `processorMap.get(type + "ExecuteProcessor")` | :605 | type 不在枚举内 → NPE → FAIL |
| R9 | 调试/发布校验 `checkWorkflowConfig`（:794-809）= 构图 + 逐节点 `checkNodeParam` | `AppController` 发布时调用 | 见 §5 每类的校验列 |
| R10 | `sys`、`conversation` 之外没有自动变量；用户输入只在调用方真的传了时才挂在 Start 节点 id 下 | `StartExecuteProcessor` :69-142 | 引用未提供的输入 → 取到 null |

---

## 5. 逐节点核对表

格式：`node_param` 字段 → 运行时输出键 → 发布校验。`input_params` 的元素都是 `CommonParam`。

| type | `node_param` | 输出键 | 发布校验（`checkNodeParam`） | 样例 |
|---|---|---|---|---|
| **Start** | `{}` | 用户输入挂在 `StartId.<key>`（`output_params` 只是声明/表单来源） | 无额外 | 10020 |
| **LLM** | `sys_prompt_content`、`prompt_content`、`model_config{model_id, model_name, mode, provider, params[], vision_config}`、`short_memory`、`retry_config`、`try_catch_config` | `output`；有思考内容时加 `reasoning_content` | `model_config.model_id` 非空；`prompt_content` 与 `sys_prompt_content` 不同时为空（前端两者都要求非空） | 10020 |
| **Retrieval** | `knowledge_base_ids[]`、`prompt_strategy`（默认 `topk`）、`top_k`、`similarity_threshold`、`short_memory` | `chunk_list` | `input_params` 的 value 非空 | 10026 |
| **Script** | `type`、`script_type`（`python`/`javascript`）、`script_content`（须定义 `main()`，处理器在末尾追加 `\nmain()`）、`script_params`（运行时未读；入参来自 `config.input_params`，脚本里用 `params['<key>']`） | 返回的 dict **按 `output_params` 投影**后的键 | `input_params` value 非空；`script_content` 非空 | 10005 |
| **Judge** | `branches[{id, label, logic: and\|or, conditions[{operator, left: InputParam(refer), right: InputParam}]}]`；默认分支 = `id` 恰为 `"default"` 且无 conditions 的那一项 | 无可用数据输出（只有一句"Hit branch target node…"） | 每个非 default 分支要有出边且有 conditions；default 分支要有出边 | 10018 |
| **Classifier** | `model_config`、`instruction`、`conditions[{id, subject, examples?}]`、`mode_switch`（`advanced`/`efficient`）、`short_memory` | `subject`、`thought` | `model_config.model_id` 非空；`conditions` 非空；非 default 条件 `subject` 非空 | 10024 |
| **Iterator** | `iterator_type`（`byArray`/`byCount`）、`count_limit`、`variable_parameters[]`、`terminations[]`、`block{nodes, edges}` | `output_params` 各键的 `value` 表达式求值结果 | `byArray` → `input_params` 必填；`byCount` → `count_limit` 必填 | 10021 |
| **Parallel** | `concurrent_size`（1–10）、`batch_size`、`block{nodes, edges}` | 同 Iterator | `input_params` value 非空 | 10025 |
| **IteratorStart / IteratorEnd / ParallelStart / ParallelEnd** | `{}` | `{"result":"success"}` 之类的标记 | — | 10021 / 10025 |
| **VariableHandle** | `type`（`template`/`json`/`group`）、`template_content`、`json_params[]`、`groups[{group_id, group_name, output_type, variables[]}]`、`group_strategy`（`firstNotNull`/`lastNotNull`） | template → `output`；json → `json_params` 各 key；group → 各 `group_name` | template → `template_content` 非空；json → `json_params` 非空；group → `groups` 非空 | 10014 |
| **VariableAssign** | `inputs[{id, left: InputParam(refer), right: InputParam}]` | `result` | `inputs` 非空；每项 `left.value` 非空 | 10016 |
| **ParameterExtractor** | `model_config`、`instruction`、`extract_params[{key, type, desc, required}]`、`short_memory` | 模型返回的 JSON 原样（提示词要求含各 `extract_params` 键 + `_is_completed` + `_reason`） | `model_config.model_id` 非空；`instruction` 非空 | 10027 |
| **MCP** | `server_code`、`server_name`、`tool_name` | `output`（样例） | `input_params` value 非空 | 10007 |
| **API** | `method`、`url`、`authorization{auth_type: NoAuth\|ApiKeyAuth\|BearerAuth, auth_config}`、`headers[]`、`params[]`、`body{type, data}`、`output_type`（`json`/`primitive`）、`timeout{read}`、`retry_config`、`try_catch_config` | `json` → 响应按 `output_params` 投影；`primitive` → `output` | `params`/`headers` 的 value 非空；`method` ∈ get/post/put/delete/patch | 10015 |
| **Plugin** | `plugin_id`、`tool_id`、`tool_name`、`plugin_name`（样例里的 `retry_config`/`try_catch_config`/`plugin_desc` 运行时未读） | 工具声明的输出（`output_params`） | `input_params` value 非空 | 10011 |
| **AppComponent** | `code`、`type`、`output_type`、`stream_switch`、`short_memory` | **未核对** | `input_params` value 非空 | 无 |
| **Output** | `output`、`stream_switch` | 不写变量表（中间展示） | `output` 非空 | 无 |
| **End** | `output_type`（`text`/`json`）、`text_template`、`json_params[]`、`stream_switch` | 不写变量表（任务结果） | `text` → `text_template` 非空；`json` → `json_params` 非空 | 10020 |
| **Input** | — | **未核对**（运行中暂停等待输入） | — | 无 |

补充事实：

- **Judge 算子**（`CORE/workflow/JudgeOperator.java`，17 个）及左值类型作用域：`equals/notEquals`（String/Number/Boolean）、`isNull/isNotNull`（全部类型）、`greater/greaterAndEqual/less/lessAndEqual`（Number）、`isTrue/isFalse`（Boolean）、`lengthEquals/lengthGreater/…`（String 与 Array*）、`contains/notContains`（String/Array*/Object）。左值 `type` 不在算子作用域内 → 条件**静默为假**。
- **Judge 执行**：按 `branches` 顺序取第一个命中的非 default 分支；没有命中走 default；default 不存在且无命中 → FAIL；选中的分支没有出边 → FAIL。
- **Classifier 执行**（`ClassifierExecuteProcessor.java:160-210`）：提示词给非 default 条件编号 `1..n`（`-1` = 其它），但取分支时用的是 **`conditions.get(序号)` 对整个列表取下标**。所以 **`default` 条目必须排在 `conditions[0]`**，否则序号与条目错位（样例 10024 正是 default 在首位）。
- **容器**（Iterator :107-400、Parallel :115-250）：每次迭代把 `input_params` 各数组的第 i 项、`variable_parameters`、`index`（从 1 开始）挂到 `variablesMap[容器id]`，用**深拷贝的上下文**跑 `block` 这个子流程。子节点因此能引用 `${容器id.<入参key>}`、`${容器id.index}`、外部变量和同级输出。容器输出 = 对 `{容器id: 最后一轮对象, 子节点id: [各轮输出 Map]}` 按 `output_params[].value` 做 OGNL 求值，样例里的 `${子节点id.[output]}` 是 OGNL 列表投影（`[`→`{`）。`byArray` 轮数 = 各数组长度取最小且 ≤ 500；Parallel ≤ 100。
- `retry_config` / `try_catch_config` 只对 Script / API / Plugin / MCP 生效（`CORE/config/CommonConfig.java:96-103`）。`failBranch` 策略的失败边 handle 是 `{节点id}_fail`，成功边仍是 `{节点id}`（`handleTryCatch` :302-377）。
- 前端每个节点的默认配置与校验在 `frontend/packages/main/src/pages/App/Workflow/nodes/<Type>/schema.tsx` 和 `constant/index.ts`——这是 Dify 速查片段所镜像的 `default.ts` 的 admin 对应物。

---

## 6. 边与分支 handle（源码确认）

| 场景 | `source_handle` | `target_handle` |
|---|---|---|
| 普通节点 | `{源节点id}` | `{目标节点id}` |
| Judge 条件分支 | `{源}_{branch.id}` | 同上 |
| Judge 默认分支 | `{源}_default` | 同上 |
| Classifier 分类 | `{源}_{condition.id}` | 同上 |
| Classifier 默认 | `{源}_default` | 同上 |
| failBranch 的失败边 | `{源}_fail` | 同上 |

边 id 约定 `{source}-{source_handle}-{target}-{target_handle}`（后端不校验，前端这样生成）。

---

## 7. 生成器必须遵守的硬规则（从上面推出的结论）

1. 节点 id 用 `{Type}_{4 位字母数字}`；至少保证 **`[A-Za-z_][A-Za-z0-9_]*`**（OGNL 路径安全，不能以数字开头、不能有连字符），`End_` / `IteratorEnd_` / `ParallelEnd_` 前缀是运行时强约束；id 在**整张图（含 block 内）唯一**——子节点结果会按 id 写进父上下文。
2. Judge 的 `branches` 必须含 `id: "default"` 项，且 default 与每个条件分支都要有出边。
3. Classifier 的 `conditions[0]` 必须是 `default`。
4. 每个非终止节点至少一条出边；建议整图恰好一个 `End_` 节点。
5. 每个 `input_params` / `json_params` 元素显式写 `value_from`。
6. 所有引用写成 `${源节点id.键}`，源节点 id 段不含 `.`；引用的键必须是源节点**实际输出**的键（见 §5 输出列）。
7. 用到会话变量的地方，要在 `global_config.variable_config.conversation_params` 里声明。
8. `type` 只用 §5 里有处理器的值。
9. 容器的 `block` 是一个完整子流程：一个 `IteratorStart`（或 `ParallelStart`）作为入度 0 的起点，一个 `IteratorEnd`（或 `ParallelEnd`）作为终点，子节点 `parent_id` = 容器 id。

---

## 8. admin 内置的 Dify ↔ Studio 节点对照（权威映射）

admin 自带一个生成器子应用（`server-start …/admin/builder/generator/`，可独立启动也可挂进主服务），其中 `model/workflow/NodeType.java` 用三列枚举维护了对照关系：

| 中性类型 | Dify (`difyValue`) | Studio (`studioValue`) |
|---|---|---|
| START | start | Start |
| END | end | End |
| LLM | llm | LLM |
| CODE | code | Script |
| RETRIEVER | knowledge-retrieval | Retrieval |
| BRANCH | if-else | Judge |
| QUESTION_CLASSIFIER | question-classifier | Classifier |
| HTTP | http-request | API |
| PARAMETER_PARSING | parameter-extractor | ParameterExtractor |
| ASSIGNER | assigner | VariableAssign |
| ITERATION | iteration | **Parallel** |
| ITERATION_START / ITERATION_END | iteration-start / iteration-end | ParallelStart / ParallelEnd |
| MIDDLE_OUTPUT | middle-output | Output |
| MCP | （Dify 用 tool 表达） | MCP |
| ANSWER、AGENT、AGGREGATOR、DOC_EXTRACTOR、LIST_OPERATOR、TOOL、TEMPLATE_TRANSFORM | 各自的 Dify 类型 | **UNSUPPORTED** |
| HUMAN、EMPTY | — | UNSUPPORTED |

两点对生成器的影响：Dify 的 `iteration` 在 admin 里对应 **Parallel（批处理并发）**，而 admin 的 **Iterator（顺序循环）和 VariableHandle 在这张表里没有 Dify 对应物**；Dify 的 `variable-aggregator`、`template-transform`、`answer`、`tool` 没有直接对应（最接近的是 VariableHandle、Output、MCP/Plugin）。该子应用还提供 `POST graph-studio/api/dsl/import`（dialect = dify / studio / custom / saa-agent）——除手工改库外的另一条导入途径。

---

## 9. 工作区现有资源（生成器可引用的目录）

只读查询、排除凭据列的结果：

- **模型**（`model` 表，workspace 1）：通义系 preset 模型（qwen-max/plus/turbo、qwen3 系列、qwen-vl、qvq-max、deepseek-r1、embedding/rerank）+ 自定义 `GLM-5.3-Flash`（provider `9ec8c04a`，OpenAI 协议）。数据库样例里的 LLM/Classifier/ParameterExtractor 全用 `GLM-5.3-Flash` + provider `9ec8c04a`。
- **知识库**（`knowledge_base`）：`CompanyPolicies-verify`、`Regulations`（样例 10026 引用 kb_id `2133384050470051841`）。
- **MCP 服务**（`mcp_server`）：`qcc-risk`（企查查）、`Search`（样例 10007 用其 `bing_search`）。工具的参数 schema 不落库，运行时从 MCP 服务取。
- **插件工具**（`plugin` / `tool`）：`getPoem`（入参 `encode`，输出 `content/origin/author/category`，带 OpenAPI schema）。
- **应用组件**（`application_component`）：无记录。

---

## 10. 相对 v2 手册的补充

v2 手册的结构、字段、handle 规则与源码一致，以下是其未展开或需要强调的：

- Classifier 的 `default` 必须在下标 0（§5）——手册讲了 handle 规则，但没点出这个下标错位。
- JGraphT 对重复 `(source, target)` 的限制（R4，待实测）与"第一个终止节点成功即停"（R5）。
- VariableHandle 的 group 模式输出键是 `group_name`；Parallel 的 `error_strategy` 字段 `NodeParam` 里没有（写了不生效）。
- Plugin 的 `retry_config`/`try_catch_config` 写在样例里，但 `PluginExecuteProcessor.NodeParam` 未声明这两个字段。
- `application` 表没有 config 列。
