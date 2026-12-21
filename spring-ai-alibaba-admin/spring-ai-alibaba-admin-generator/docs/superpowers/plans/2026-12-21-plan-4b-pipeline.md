# 实施计划 4b：提示词、工具目录、阶段与主流程

> **构建约定（2026-12-21 迁入 fork 后）**：本模块是 spring-ai-alibaba-admin 的子模块。文中所有 `mvn` 命令都在 fork 的 `spring-ai-alibaba-admin/` 目录下执行，并带 `-pl :spring-ai-alibaba-admin-generator-core`；源码路径 `generator-core/src/…` 相对该目录下的 `spring-ai-alibaba-admin-generator/`。本文件与设计稿位于 `spring-ai-alibaba-admin-generator/docs/superpowers/`。

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 移植 Dify `WorkflowGenerator` 的其余部分——工具目录与路由、提示词模板与格式化函数、Planner 阶段、并行 Builder 阶段、图装配、工具水合、主流程 `_iter_generation_events`——并提供 admin 版提示词；最终能从"自然语言 + 脚本化假模型"跑出一份通过校验的 admin 工作流 JSON。

**Architecture:** 主流程与各阶段只含 Dify 的通用控制流，文本与引擎事实经 `WorkflowEngine`（计划 4a）和新的 `PromptTemplates` 取。与计划 4a 同样的两层证据：测试域里的 `DifyPromptTemplates`（Dify 提示词原文）+ `DifyTestEngine` 让上游 `test_runner.py` 里走端到端的测试原样移植；`AdminPromptTemplates` 走 admin 形状的端到端用例。

**Tech Stack:** Java 17、Jackson 2.18.2、JUnit 5.11.4（含 params）。

**Spec:** `docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md` §7、§10、§11。Dify 源码：`runner.py`、`core/workflow/generator/`（`prompts/*.py`、`tool_catalogue.py`）、`services/workflow_generation/output_contracts.py`。

**前置:** 计划 1、2、3、4a 已完成。

## Global Constraints

- 沿用计划 4a 的全部约束（图的内部形状、`generator` 包不得出现 admin 专有事实、上游测试移植规则、错误文案与 `repr`、排序、Maven 离线、提交规范）。
- **只做一种模式**（admin 没有 workflow / advanced-chat / auto 之分）：`DifyTestEngine` 按 advanced-chat 语义把 `sys` 视为恒定可解析；依赖模式切换、`sys.query` 改写、refine（`current_graph`）、auto 模式的上游测试列入未移植清单。
- 阶段名、重试预算、错误码映射、事件顺序与 Dify 一致：Planner 最坏 4 次调用（2 次 JSON × 2 次 schema）；Builder 每节点 2 次；瞬态错误 3 次 / 0.5s、1.5s；并发 `min(6, 节点数)`、任一失败整体失败并取消排队任务。
- 线程池、休眠、模型调用都经可注入的接缝（`Executor`、`Sleeper`、`LlmClient`），测试不真的等待。
- 提示词给大模型的文本用英文；代码注释与 Javadoc 用中文。

## Review Focus

1. Planner 契约校验或重试预算与 Dify 不一致，会让"模型第一次吐了坏计划"直接失败或无限重试：钉在任务 4 移植的 `test_planner_schema_retries_once_then_uses_single_builder_contract`、`test_planner_json_failure_retries_only_once_then_gives_up`。
2. 并行 Builder 的 fail-fast 失效（一个节点失败后其余节点还在烧配额）或并发上限失效：钉在任务 5 移植的 `test_failed_builder_cancels_queued_builders`、`test_builder_concurrency_caps_at_configured_workers`。
3. admin 提示词里残留 Dify 的节点类型名或 `{{#…#}}` 语法，会把模型带回 Dify 的写法：钉在任务 3 的 `AdminPromptTemplatesTest.noDifyVocabularyLeaksIntoTheAdminPrompts`。
4. 工具目录超过 24 个时路由失败会阻塞生成：钉在任务 7 移植的 `TestDynamicToolRouting`（尤其 `test_router_exception_falls_back_without_blocking_generation`）。
5. 事件顺序：失败时只发一个 `result`、成功时先 `plan` 后 `result`：钉在任务 7 移植的 `TestWorkflowGeneratorStream`。

## 测试辅助（任务 5 建立；在 `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/`）

- 测试里用到的 `PLAN` / `CONFIGS` / `request(...)` 来自任务 4 建立的 `AdminFixtures`。
- `ScriptedModel implements LlmClient`——对应上游 `_ParallelBuilderModel`（字段 `plannerCalls`、`builderCalls`、`calls`、`plannerMessages`、`messagesByNode`、`maxActiveBuilders`、可改写的 `plannerResponses` 对测试可见）：用 Planner 响应 JSON、`节点 id → config` 映射构造；system 提示含 `plannerMarker`（Dify 模式 `"workflow planner"`，admin 模式同样的标记——**admin 的 Planner system 提示词必须包含小写后可匹配的 `workflow planner`**）时返回 Planner JSON；否则从 user 提示里按 `id=<节点 id>, type=` 找到目标节点，返回 `{"config": …}`。能力：`barrierParties`（让前 N 个 Builder 卡在栅栏上以暴露并发）、`responsesByNode`（某节点逐次响应）、`invalidNodeId`、逐节点的消息列表与计数、`plannerCalls`、`maxActiveBuilders`。
- `RoutingScriptedModel`——对应上游 `_RoutingGraphFixtureModel`：对 Tool Router 的 system 提示（含 `route workflow requirements`）返回指定响应并记录调用。

---

### Task 1: 工具目录

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/catalog/{ToolCatalogueEntry,ToolCatalogue,ToolCandidateSelection,LegacyToolFallbackSelection,SequenceMatcher}.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/catalog/{SequenceMatcherTest,ToolCatalogueTest}.java`

**Interfaces:**
- Produces:
  - `public record ToolCatalogueEntry(String providerName, String providerType, String toolName, String toolLabel, String description, List<Map<String, Object>> parameters /* 可为 null = 未知 */, List<Map<String, Object>> outputs /* 可为 null */, Map<String, Object> extra)`；`toolEntryIdentifier()` = `("mcp".equals(providerType) ? "mcp:" : "") + providerName + "/" + toolName`。
  - `public final class ToolCatalogue`（全部静态）：
    - 常量：`MAX_PROMPT_TOOLS = 80`、`DIRECT_TOOL_INJECTION_LIMIT = 24`、`MAX_ROUTED_TOOL_CANDIDATES = 16`、`MAX_ROUTED_TOOLS_PER_QUERY = 3`、`MAX_ROUTED_TOOLS_PER_PROVIDER = 4`。
    - `static Set<String> installedToolKeys(List<ToolCatalogueEntry>)`（`provider/tool`，含 `mcp:` 前缀规则与 `toolEntryIdentifier` 一致）。
    - `static String formatToolCatalogue(List<ToolCatalogueEntry> entries, Integer maxTools)`（`null` = 不截断）。
    - `static Optional<ToolCatalogueEntry> findToolEntry(entries, String providerName, String toolName, String providerType /* 可空 */)`、`resolveToolEntry(entries, Map<String,Object> selector /* 可空 */, String purpose)`、`findToolEntryInText(entries, String text)`、`textMentionsToolIdentifier(String text, String providerName, String toolName, boolean ignoreCase)`。
    - `static double[] scoreToolRelevance(String queryText, String providerName, String toolName, String label, String description, String capability)`（返回 `{score, confident ? 1 : 0}`）。
    - `static ToolCandidateSelection selectToolCandidates(entries, List<ToolCapabilityQuery> queries, String explicitText, Map<String,Object> currentGraph /* 可空 */)`；`record ToolCandidateSelection(List<ToolCatalogueEntry> entries, List<String> unmatchedQueries, int pinnedCount)`。
    - `static LegacyToolFallbackSelection selectLegacyFallbackSelection(entries, String explicitText, Map<String,Object> currentGraph)`；`record LegacyToolFallbackSelection(List<ToolCatalogueEntry> entries, List<ToolCatalogueEntry> omittedEntries, int pinnedCount, int limit)` + `int overflowCount()`。
    - `static String formatToolBuilderContext(ToolCatalogueEntry entry)`。
    - `record ToolCapabilityQuery(String capability, List<String> keywords)`。
  - `public final class SequenceMatcher`：Python `difflib.SequenceMatcher(None, a, b, autojunk=False).ratio()` 的移植——`static double ratio(String a, String b)`。
- Consumes: 计划 2 的 `GenerateError`、`ErrorCode`（`_planned_tool_selector_errors` 在任务 4 用）。

- [ ] **Step 1: 写失败的测试（移植上游测试，断言照搬）**

`tests/unit_tests/core/workflow/generator/test_tool_catalogue.py`：`TestInstalledToolKeys`（68、71、80）、`TestFormatToolCatalogue`（89、92、105、113、121、131、139、146）、`TestSelectToolCandidates`（153、174 去掉其中 refine 图的部分、206、221、230、248、262、279）、`TestLegacyFallbackSelection`（294、305、310、322）、`TestToolBuilderContext`（332、339，其中依赖 Dify `needs_credentials` / `response_contracts` / `input_schema` 的断言按条目 `extra` 里给定的字段照搬，未给定的断言列入未移植清单）、`TestInstalledInventoryCatalogue` 的 `test_routing_matches_a_tool_by_its_provider_capability_metadata`（675）。`TestI18nText`、`TestToolDescription`、`TestBuildToolCatalogue` 与 `TestInstalledInventoryCatalogue` 的其余用例依赖 Dify 的 provider 框架——不移植，列入清单。`SequenceMatcherTest`：下面 12 组向量是 `python3 -I -c "import difflib; print(difflib.SequenceMatcher(None, a, b, autojunk=False).ratio())"` 的实跑结果，逐条写进参数化测试——
``("","")=1.0``、``("abc","abc")=1.0``、``("abc","xyz")=0.0``、``("kitten","sitting")=0.6153846153846154``、``("ababab","abab")=0.8``、``("web search","search the web")=0.5``、
``("translate","translation")=0.8``、``("a"×250, "a"×249+"b")=0.996``、``("google_search","bing_search")=0.6666666666666666``、``("知识库检索","知识库搜索")=0.8``、``("weather","whether")=0.8571428571428571``；
再加两条**不要**逐位相等的断言（容差 `1e-9`）：``("","abc")=0.0``、``("abc","")=0.0``。类 Javadoc 写明这行生成命令。

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='SequenceMatcherTest,ToolCatalogueTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

逐函数移植 `tool_catalogue.py`：`installed_tool_keys`（:236-248）、`format_tool_catalogue`（:251-283）、`tool_entry_identifier`（:286-289）、`find_tool_entry`（:297-312）、`resolve_tool_entry`（:315-339）、`find_tool_entry_in_text`、`_text_mentions_entry`、`text_mentions_tool_identifier`（:342-373，标识符左右边界正则照搬）、`select_tool_candidates`（:376-430）、`select_legacy_fallback_selection`（:433-454）、`_find_explicit_tool_keys` / `_find_current_graph_tool_keys`（:471-505）、`tool_capability_text`、`score_tool_relevance`（:508-572）、`_rank_tools_for_query`（:575-595）、`_normalize_search_text`（:598-600；NFKC 用 `java.text.Normalizer`，驼峰拆分与 `casefold` 用 `Locale.ROOT` 的小写作等价替代并在 Javadoc 注明差异）、`_search_tokens`、`_fuzzy_ratio`（:609-617）、`format_tool_builder_context`（:620-688）。常量与停用词集合逐字（:42-71）。`provider_type` 的取值对 admin 是 `mcp` / `plugin`（`format_toolCatalogue` 只对 `"api"`/`"mcp"` 追加 `provider_type` 字段的行为原样保留）。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/catalog generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/catalog
git commit -m "feat(admin): port the tool catalogue, scoring, routing selection and SequenceMatcher"
```

---

### Task 2: 提示词模板接口与通用格式化函数

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/prompts/{PromptTemplates,PromptFormatting,ReplyLanguage,OutputContracts}.java`
- Modify: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/engine/WorkflowEngine.java`（新增三个方法）、`admin/AdminEngine.java`、`generator-core/src/test/.../generator/engine/DifyTestEngine.java`
- Create (test): `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/prompts/DifyPromptTemplates.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/prompts/{DifyPromptTemplatesTest,PromptFormattingTest,OutputContractsTest}.java`

**Interfaces:**
- Produces:
  - `public interface PromptTemplates`（文本来源；全部只读）：
    ```java
    String plannerSystemPrompt();                                   // 完整 system 提示词（角色、规则、输出 schema、共享规则）
    String plannerToolCatalogueSection(String catalogueText);      // 空目录 → ""
    String nodeBuilderSystemPrompt(String nodeType);               // 通用头 + 该类型速查片段 + 该类型的附加规则
    String nodeBuilderToolCatalogueSection(String catalogueText);
    String modeSection();
    String modelSection(String provider, String modelId, String mode);   // 供使用模型的节点类型；其它返回 ""
    String declaredOutputsOwnSection(List<String> names);          // 对目标节点："必须恰好暴露这些输出名"
    String declaredOutputsOtherLine(String nodeId, String nodeType, List<String> names);   // 对其它节点："只能引用这些名字"
    String toolRouterSystemPrompt();
    String toolRouterUserPrompt(String instruction, String idealOutputSection);
    Optional<Map<String, Object>> parallelPlanExtras(List<Map<String, Object>> planNodes);   // Dify 的 native_variable_aggregator_contract 段；admin 返回 empty
    String knowledgeBasesSection(List<Map<String, Object>> knowledgeBases);                 // admin 用；Dify 返回 ""
    ```
  - `WorkflowEngine` 新增三个方法（两个实现同步补上）：
    - `Set<String> declarableOutputNodeTypes()`——"输出名由自身配置决定"的类型（runner.py:225-234；Dify `{code, parameter-extractor, human-input, llm, agent, loop}`；admin `{Script, ParameterExtractor, VariableHandle}`）。
    - `boolean usesSelectedModel(String nodeType)`——Dify `_MODEL_NODE_TYPES`（:209-215；admin 为 LLM / Classifier / ParameterExtractor）。
    - `Map<String, Object> nodeData(String nodeType, String title, String desc, Map<String, Object> config)`——装配时的 `data`（Dify `{type, title, desc, **config}`；admin 再保证 `selected: false` 与 `input_params` / `output_params` / `node_param` 三个键存在）。
  - `public final class PromptFormatting`（Dify 通用格式化函数的移植，文字经模板取）：
    - `static String formatIdealOutputSection(String idealOutput)`（← `planner_prompts.py:270-274`）
    - `static String formatParallelPlan(List<Map<String,Object>> planNodes, List<Map<String,Object>> planEdges, List<Map<String,Object>> startInputs, PromptTemplates templates)`（← `node_builder_prompts.py:103-137`；紧凑 JSON、`ensure_ascii=False` 等价于不转义非 ASCII、键序 `nodes, edges, start_inputs`，其中 `native_variable_aggregator_contract` 段只在 Dify 模板要求时输出——由 `templates` 的一个方法 `Optional<Map<String,Object>> parallelPlanExtras(List<Map<String,Object>> planNodes)` 提供，admin 返回 `Optional.empty()`）
    - `static String formatStartInputsSection(List<Map<String,Object>> startInputs, PromptTemplates templates)`（← `:162-175`）
    - `static String formatNodeOutputsSection(Map<String,List<String>> nodeOutputs, String targetNodeId, Map<String,String> nodeTypes, PromptTemplates templates)`（← `:178-232`；两半的句子取自模板，结构照搬）
    - `static String formatOutputContractsSection(Map<String, Map<String, Map<String,String>>> contracts, Map<String,String> nodeTypes)`（← `output_contracts.py:54-75`，文字原样）
    - `static List<String> quotedNames(Iterable<String> names)`（Python `repr` 风格，用 `PyRepr.repr`）
  - `public final class ReplyLanguage`：`static String instruction(String replyLanguage)`（← `runner.py:580-590`，文案原样；`null`/空 → `""`）。
  - `public final class OutputContracts`（与 `PromptFormatting` 同文件）：`static Map<String, Map<String, Map<String,String>>> normalizeOutputContracts(Object raw, Map<String,List<String>> nodeOutputs, List<Map<String,Object>> planNodes)`（← `output_contracts.py:14-51`）。
  - 测试域 `DifyPromptTemplates implements PromptTemplates`：把 Dify 四个提示词文件里的常量原样搬入（`PLANNER_SYSTEM_PROMPT`、`format_tool_catalogue_section`、`_NODE_BUILDER_HEAD`、`get_node_config_snippet`、`_CONTAINER_CONFIG_SNIPPETS`、`format_mode_section`（Java 单模式：返回 workflow 模式那段）、`format_node_outputs_section` 的两句、`NODE_BUILDER_USER_PROMPT` 模板、`TOOL_ROUTER_*`），`parallelPlanExtras` 按 `format_parallel_plan` 原样输出 `native_variable_aggregator_contract`。
- Consumes: 计划 4a 的 `PyRepr`。

- [ ] **Step 1: 写失败的测试（移植上游测试，断言照搬；`DifyPromptTemplatesTest` 用 `DifyPromptTemplates`）**

`tests/unit_tests/core/workflow/generator/prompts/test_planner_prompts.py`：`TestPlannerSystemPrompt`（30、35、43）、`TestFormatIdealOutputSection`（65、69）、`TestToolCatalogueSections`（78、82、89、92）、`TestNodeBuilderPrompt`（102、120、125；111 涉及 human-input / assigner——照搬）、`TestNodeBuilderUserSections`（133、142、145、155、164）、`TestModeSection` 的 `test_workflow_mode_forbids_system_variables`（192）、`TestNodeBuilderHandleContract`（218）。`TestModeSection.test_advanced_chat_documents_system_variables`（185）与 `TestExistingGraphSection`（199、214）依赖多模式与 refine——列入未移植清单。`PromptFormattingTest`：移植 `test_runner.py` 里直接调用格式化函数的断言（`test_output_representations_reach_both_builders_without_changing_runtime_data` 1509、`test_representation_contracts_preserve_parallel_call_count_and_public_events` 1526 中关于提示词内容的断言）。`OutputContractsTest`：`test_output_contracts.py` 三条（8、34、43）。

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='DifyPromptTemplatesTest,PromptFormattingTest,OutputContractsTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

- `PromptTemplates`：按 Interfaces；`DifyPromptTemplates.knowledgeBasesSection` 返回 `""`。`WorkflowEngine` 的三个新方法按上面的说明补进接口与两个实现。
- `PromptFormatting`：逐函数移植；字符串模板的占位顺序、空行、标题文字与 Dify 一致。
- `OutputContracts`、`ReplyLanguage`：原样移植。
- `DifyPromptTemplates`：原文搬入，类 Javadoc 写明"仅用于验证提示词管线的移植"。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/prompts generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/prompts
git commit -m "feat(admin): port the prompt templates seam and the generic prompt formatting"
```

---

### Task 3: admin 提示词

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin/AdminPromptTemplates.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin/AdminPromptTemplatesTest.java`

**Interfaces:**
- Produces: `public final class AdminPromptTemplates implements PromptTemplates`（无状态，默认构造器）。
- Consumes: 计划 3 的 `AdminNodeSnippets`、`AdminNodeTypeDescriptions`、`AdminNodeTypes`；任务 2。

- [ ] **Step 1: 写失败的测试**

```java
class AdminPromptTemplatesTest {
    private final AdminPromptTemplates templates = new AdminPromptTemplates();

    @Test void plannerSystemPromptCoversEverySelectableTypeAndTheOutputSchema() {
        String s = templates.plannerSystemPrompt();
        for (String type : AdminNodeTypes.plannerVocabulary()) assertTrue(s.contains("\"" + type + "\""), type);
        for (String key : List.of("\"title\"", "\"description\"", "\"app_name\"", "\"icon\"", "\"start_inputs\"", "\"nodes\"", "\"edges\"",
                "\"node_outputs\"", "\"node_output_contracts\"", "\"conversation_variables\"", "\"label\"", "\"node_type\"", "\"purpose\"", "\"source_handle\""))
            assertTrue(s.contains(key), key);
        assertTrue(s.contains("conversation"));                                  // 会话变量的用法（VariableAssign 的目标）
    }
    @Test void noDifyVocabularyLeaksIntoTheAdminPrompts() {
        String all = templates.plannerSystemPrompt() + templates.modeSection() + String.join("\n", AdminNodeTypes.plannerVocabulary().stream().map(templates::nodeBuilderSystemPrompt).toList());
        assertFalse(all.contains("{{#"), "placeholder syntax");
        for (String dify : List.of("\"llm\"", "\"if-else\"", "\"knowledge-retrieval\"", "\"http-request\"", "\"iteration\"", "\"question-classifier\"",
                "\"template-transform\"", "\"variable-aggregator\"", "\"code\"", "\"answer\"", "advanced-chat", "sys_query", "value_selector"))
            assertFalse(all.contains(dify), dify);
        assertTrue(all.contains("${"));
    }
    @Test void plannerRulesStateTheHardContracts() {
        String s = templates.plannerSystemPrompt();
        assertTrue(s.contains("exactly one")); assertTrue(s.contains("IteratorStart") || s.contains("marker"));     // 不得产出标记节点
        assertTrue(s.contains("MCP") && s.contains("Plugin"));                                                      // 已安装工具优先
        assertTrue(s.contains("default"));                                                                          // 分支的 default 约定
        assertTrue(s.contains("3") && s.contains("6"));                                                            // 精简：3–6 个节点
    }
    @Test void nodeBuilderPromptsAreSmallAndScoped() {
        String llm = templates.nodeBuilderSystemPrompt("LLM");
        assertTrue(llm.contains("{\"config\""));                                    // 输出形状
        assertFalse(llm.contains("- Judge:"));                                      // 只含目标类型
        assertTrue(templates.nodeBuilderSystemPrompt("Judge").contains("- Judge:"));
        assertEquals("- LLM: emit the minimum valid config fields.", templates.nodeBuilderSystemPrompt("AppCustom"));
        for (String type : AdminNodeTypes.plannerVocabulary()) assertTrue(templates.nodeBuilderSystemPrompt(type).length() < 6000, type);
    }
    @Test void sectionsComeFromTheAdminFacts() {
        assertEquals("", templates.plannerToolCatalogueSection(""));
        assertTrue(templates.plannerToolCatalogueSection("- a/b").contains("- a/b"));
        assertFalse(templates.modelSection("9ec8c04a", "GLM-5.3-Flash", "chat").isEmpty());
        assertEquals("", templates.knowledgeBasesSection(List.of()));
        String kb = templates.knowledgeBasesSection(List.of(Map.of("kb_id", "2133384050470051841", "name", "Regulations", "description", "公司规章制度")));
        assertTrue(kb.contains("2133384050470051841") && kb.contains("Regulations"));
        assertTrue(templates.modeSection().contains("sys.query"));
    }
}
```
- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='AdminPromptTemplatesTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

- `plannerSystemPrompt()`：以 Dify `PLANNER_SYSTEM_PROMPT` 为骨架（角色段、`# Available node types`、`# Rules`、`# Output schema`、共享规则），内容按设计文档 §10 的对照表改写：节点类型清单取 `AdminNodeTypeDescriptions.plannerTypeList()`；17 条规则逐条对应（删除 mode 回显；容器规则写 Iterator/Parallel 与"子节点只能连到同一容器内"；`start_inputs` 的类型取 admin 的 `ParameterTypeEnum`；`node_outputs` 只对 Script / ParameterExtractor / VariableHandle 声明）；输出 schema 增加 `conversation_variables: [{key, type, desc, default_value?}]`；共享规则保留 `CODE_FAILURE_POLICY_RULES`（原文，适用于 Script），`TOOL_PARAMETER_SEMANTICS_RULES` 按 `value_from` 的 `refer` / `input` 改写，`VARIABLE_AGGREGATOR_OUTPUT_RULES` 改写为 VariableHandle 的 group 模式契约，Dify 的 Tool 输出通道规则不保留。文本必须含小写的 `workflow planner`（测试夹具靠它识别 Planner 调用）。
- `nodeBuilderSystemPrompt(type)`：Dify `_NODE_BUILDER_HEAD` 的 admin 版（"You configure exactly ONE node in a spring-ai-alibaba-admin workflow. Return one JSON object with exactly this shape: {\"config\": {…}}"；`config` 只含 `input_params` / `output_params` / `node_param`；引用一律 `${node_id.key}`；不写 `id` / `name` / `type` / `position` / `width`；Emit strict JSON only）+ `AdminNodeSnippets.snippet(type)`；未知类型（不在 `plannerVocabulary()` 里）返回 `AdminNodeSnippets.fallbackSnippet(type)` 加通用头。使用模型的三类节点与 Script / MCP / Plugin 的附加规则按 Dify 的做法追加（Script 追加 `CODE_FAILURE_POLICY_RULES`）。
- `modeSection()`：固定一段——"workflow: `${sys.query}` is the user's request. Every other user-supplied value must come from a variable declared by the Start node."
- `modelSection`：`"# Selected model (copy verbatim)\n\nprovider=" + provider + ", model_id=" + modelId + ", mode=" + mode + "\n\n"`。
- `declaredOutputsOwnSection` / `declaredOutputsOtherLine`：Dify 两句话的 admin 版（输出名的来源改成 Script 的 `output_params`、ParameterExtractor 的 `extract_params`、VariableHandle 的输出键；去掉 structured_output / agent / human-input 的说法）。
- `knowledgeBasesSection`：`"# Available knowledge bases (copy the id into knowledge_base_ids)\n\n- <kb_id> — <name>: <description>\n…\n\n"`；空列表 → `""`。
- `plannerToolCatalogueSection` / `nodeBuilderToolCatalogueSection` / Tool Router 两段：结构同 Dify，去掉 Dify 专有措辞（`provider_id` 说法改为"copy the entry's identity fields verbatim"）。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin/AdminPromptTemplates.java generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin/AdminPromptTemplatesTest.java
git commit -m "feat(admin): add the admin planner and node-builder prompt templates"
```

---

### Task 4: Planner 阶段与计划解析

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/planner/{PlannerStage,PlanParsing}.java`
- Move/Modify: `generator/planner/PlannerContract.java`（并入 `PlannerStage` 后删除）
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/planner/{PlannerStageTest,PlanParsingTest}.java`（`@Nested`：`Upstream`、`Admin`）

**Interfaces:**
- Produces:
  - `public final class PlanParsing`：
    - `static Map<String, List<String>> parseNodeOutputs(Object raw, List<Map<String,Object>> planNodes, WorkflowEngine engine)`（← runner.py:423-480）
    - `static List<GenerateError> plannedToolSelectorErrors(List<Map<String,Object>> planNodes, List<ToolCatalogueEntry> entries)`（← :493-533）
    - `static List<Map<String,Object>> startInputs(Map<String,Object> plan)`（← :825-829：`variable` 非空的 dict 项）
    - `static List<Map<String,Object>> planEdges(Map<String,Object> plan)`（← :819）
    - `static PlanEvent buildPlanEvent(Map<String,Object> plan, List<Map<String,Object>> planNodes, List<Map<String,Object>> startInputs)`（← :392-420）
  - `public final class PlannerStage`：
    - `static final String SCHEMA_RETRY_HINT`（← `_PLANNER_SCHEMA_RETRY_HINT` :255-259，原文）
    - `static List<LlmClient.Message> plannerMessages(PlannerInput input)`（← :1267-1282；system = `templates.plannerSystemPrompt() + "\n\n" + ReplyLanguage.instruction(replyLanguage)`；user 依次为 `# User instruction\n\n{instruction 去首尾空白}\n\n`、理想输出段、`templates.plannerToolCatalogueSection(工具目录)`、`templates.knowledgeBasesSection(知识库)`、`Return the JSON plan now.`——单模式，没有 `# Mode` 段）
    - `static Map<String,Object> validatePlannerSchema(Map<String,Object> parsed, WorkflowEngine engine)`（← :1317-1352）
    - `static Map<String,Object> runPlanner(PlannerInput input)`（← :1254-1315）
    - `record PlannerInput(String instruction, String idealOutput, String toolCatalogueText, List<Map<String,Object>> knowledgeBases, String replyLanguage, LlmClient llm, Map<String,Object> modelParameters, Long modelMaxTokens, WorkflowEngine engine, PromptTemplates templates, Sleeper sleeper)`
- Consumes: 计划 2 的 `LlmInvoker`、`ParamClamp`、阶段异常、`ErrorCode`、`GenerateError`、`PlanEvent`；任务 1、2。

- [ ] **Step 1: 写失败的测试**

`Upstream`（`DifyTestEngine` + `DifyPromptTemplates` + `ScriptedModel`；上游这些测试经 `generate_workflow_graph` 端到端运行——**本任务先只写直接可测的部分**：`TestPlanDeclaredNodeOutputs` 的 1311、1317、1321、1329（直接调用 `_parse_node_outputs`）与 `TestPlannerSchemaValidation` 的 5 条（1933–1949，直接调用 `_validate_planner_schema`）；其余端到端的留到任务 7。）

`Admin`：
```java
@Test void plannerMessagesFollowTheDifyLayout() {
    PlannerInput in = input("Summarize text", "", "", List.of());
    List<LlmClient.Message> messages = PlannerStage.plannerMessages(in);
    assertEquals(2, messages.size());
    assertEquals("system", messages.get(0).role());
    assertTrue(messages.get(0).content().startsWith("You are a"));                       // 角色段
    assertTrue(messages.get(0).content().contains("workflow planner"));
    assertEquals("user", messages.get(1).role());
    String user = messages.get(1).content();
    assertTrue(user.indexOf("# User instruction") < user.indexOf("Summarize text"));
    assertTrue(user.trim().endsWith("Return the JSON plan now."));
    assertFalse(user.contains("# Ideal output"));                                          // 没给理想输出就不出这一段
    PlannerInput full = input("x", "理想的输出", "- p/t [provider_id=\"p\"; tool_name=\"t\"]", List.of(Map.of("kb_id", "k1", "name", "KB", "description", "d")));
    String u2 = PlannerStage.plannerMessages(full).get(1).content();
    assertTrue(u2.contains("# Ideal output") && u2.contains("理想的输出"));
    assertTrue(u2.contains("- p/t") && u2.contains("k1") && u2.contains("KB"));
    assertTrue(u2.indexOf("# User instruction") < u2.indexOf("# Ideal output"));
    assertTrue(u2.indexOf("# Ideal output") < u2.indexOf("- p/t"));
    assertTrue(u2.indexOf("- p/t") < u2.indexOf("k1"));
}
@Test void plannerSchemaIsTheDifyContract() {
    Map<String, Object> ok = Json.readMap("{\"nodes\":[{\"id\":\"node1\",\"node_type\":\"Start\"},{\"id\":\"node2\",\"node_type\":\"End\"}],\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"}]}");
    assertEquals(ok, PlannerStage.validatePlannerSchema(ok, admin));
    StageSchemaException e = assertThrows(StageSchemaException.class, () -> PlannerStage.validatePlannerSchema(Json.readMap("{\"nodes\":{}}"), admin));
    assertEquals("Planner schema invalid: missing 'nodes' array", e.getMessage());
    assertThrows(StageSchemaException.class, () -> PlannerStage.validatePlannerSchema(Json.readMap("{\"nodes\":[{\"node_type\":\"IteratorStart\",\"id\":\"n\"}],\"edges\":[]}"), admin));
    assertThrows(StageSchemaException.class, () -> PlannerStage.validatePlannerSchema(Json.readMap("{\"nodes\":[{\"node_type\":\"LLM\",\"id\":\"a\"},{\"node_type\":\"LLM\",\"id\":\"a\"}],\"edges\":[]}"), admin));
    assertThrows(StageSchemaException.class, () -> PlannerStage.validatePlannerSchema(Json.readMap("{\"nodes\":[{\"node_type\":\"LLM\",\"id\":\"a\"}],\"edges\":[{\"source\":\"a\",\"target\":\"zz\"}]}"), admin));
    assertThrows(StageSchemaException.class, () -> PlannerStage.validatePlannerSchema(Json.readMap("{\"nodes\":[{\"node_type\":\"LLM\",\"id\":\"a\"}],\"edges\":[]}"), admin));
    assertEquals(Json.readMap("{\"nodes\":[]}"), PlannerStage.validatePlannerSchema(Json.readMap("{\"nodes\":[]}"), admin));   // 空计划放行，上层报 EMPTY_PLAN
}
@Test void planEventCarriesThePlanWithoutLeakingIds() {
    Map<String,Object> plan = Json.readMap("{\"title\":\"T\",\"description\":\"D\",\"app_name\":\" N \",\"icon\":\"📍\",\"nodes\":[{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"Start\",\"purpose\":\"p\"}],\"start_inputs\":[{\"variable\":\"city\",\"label\":\"City\",\"type\":\"String\"},{\"variable\":\"  \"}]}");
    List<Map<String,Object>> nodes = PlanParsing.planNodes(plan);
    PlanEvent event = PlanParsing.buildPlanEvent(plan, nodes, PlanParsing.startInputs(plan));
    assertEquals("T", event.title()); assertEquals("D", event.description()); assertEquals("N", event.appName()); assertEquals("📍", event.icon());
    assertEquals(Json.read("[{\"label\":\"Start\",\"node_type\":\"Start\",\"purpose\":\"p\"}]"), Json.read(Json.write(event.nodes())));
    assertEquals(1, event.startInputs().size());
}
```
`PlanParsing` 另提供 `static List<Map<String,Object>> planNodes(Map<String,Object> plan)`（`nodes` 是列表则原样返回，否则空列表）。

**测试辅助 `AdminFixtures`**（本任务建立，`generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/AdminFixtures.java`，任务 5–7 复用）：
```java
public final class AdminFixtures {
    public static final ModelSelection GLM = new ModelSelection("9ec8c04a", "GLM-5.3-Flash", "chat");
    public static final String PLAN = "{"title":"City Guide","description":"Recommend attractions for a city.","app_name":"City Guide","icon":"📍","
            + ""start_inputs":[{"variable":"city","label":"City","type":"String"}],"
            + ""nodes":[{"id":"node1","label":"Start","node_type":"Start","purpose":"Collect the city."},"
            + "{"id":"node2","label":"Recommend","node_type":"LLM","purpose":"Recommend three attractions."},"
            + "{"id":"node3","label":"End","node_type":"End","purpose":"Return the recommendations."}],"
            + ""edges":[{"source":"node1","target":"node2"},{"source":"node2","target":"node3"}]}";
    public static final Map<String, String> CONFIGS = Map.of(
            "node1", "{\"input_params\":[],\"output_params\":[{\"key\":\"city\",\"type\":\"String\",\"desc\":\"City\"}],\"node_param\":{}}",
            "node2", "{\"input_params\":[],\"output_params\":[],\"node_param\":{\"sys_prompt_content\":\"You are a travel guide.\","
                    + "\"prompt_content\":\"推荐 ${node1.city} 的三个景点。\",\"model_config\":{\"model_id\":\"whatever\",\"provider\":\"x\",\"mode\":\"chat\"}}}",
            "node3", "{\"input_params\":[],\"output_params\":[],\"node_param\":{\"output_type\":\"text\",\"text_template\":\"${node2.output}\",\"json_params\":[]}}");
    public static final String TOOL_SECTION = "- p/t [provider_id=\"p\"; tool_name=\"t\"]";
    public static final List<Map<String, Object>> KNOWLEDGE_BASES = List.of(Map.of("kb_id", "k1", "name", "KB", "description", "d"));
    public static Map<String, Object> plan();
    public static List<Map<String, Object>> planNodes();
    public static List<Map<String, Object>> planEdges();
    public static Map<String, Map<String, Object>> configs();                       // CONFIGS 逐个解析
    public static PlannerInput input(String instruction, String idealOutput, String toolCatalogueText, List<Map<String, Object>> knowledgeBases);
    public static BuilderInput builderInput(Map<String, Object> plan, Map<String, Map<String, Object>> configs, Map<String, List<String>> nodeOutputs);
    public static GenerationRequest request(LlmClient model, List<ToolCatalogueEntry> tools, String instruction);
    public static GenerationRequest request(LlmClient model, List<ToolCatalogueEntry> tools) { return request(model, tools, "推荐一个城市的景点"); }
}
```
`input(...)` 用 `new AdminEngine()`、`new AdminPromptTemplates()`、`Sleeper.DEFAULT`、空参数、`modelMaxTokens = null`、`llm = null`（只拼提示词的用例不需要模型）；`request(...)` 用 `new AdminEngine(GLM)`、`Sleeper.DEFAULT`、`maxWorkers = 6`、`executor = null`、`replyLanguage = null`、`modelParameters = {}`、`selectedModel = GLM`、`idealOutput = ""`。

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='PlannerStageTest,PlanParsingTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

- `PlannerStage.runPlanner`：按 :1254-1315——`clamped = ParamClamp.clampForPlanner(modelParameters, modelMaxTokens)`；第一次 `LlmInvoker.invokeAndParseJson(llm, messages, clamped, "Planner", null, null, sleeper)` → `validatePlannerSchema`；抛 `StageSchemaException` 则在原消息后追加一条 user 消息（`SCHEMA_RETRY_HINT`）再来一次并再校验。
- `validatePlannerSchema`：Dify 原样，标记类型取 `engine.generatorOwnedMarkerTypes()`；文案逐字（`"missing 'nodes' array"`、`"malformed node entry: …"`、`"container start markers are owned by the generator"`、`"node missing non-empty id: …"`、`"duplicate node id: 'x'"`、`"missing non-empty 'edges' array"`、`"malformed edge entry: …"`、`"edge missing source or target: …"`、`"edge references unknown node: …"`）；`…` 处用紧凑 JSON。
- `PlanParsing`：逐函数移植（`_parse_node_outputs` 的声明类型集合取 `engine.declarableOutputNodeTypes()`；`_DECLARED_OUTPUT_NAME_RE = [a-zA-Z_][a-zA-Z0-9_]{0,29}` 对名字做 `fullmatch`；去重保序）。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add -A generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator
git commit -m "feat(admin): port the planner stage, its schema contract and plan parsing"
```

---

### Task 5: 并行 Builder 阶段与测试夹具

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/builder/NodeBuilderStage.java`
- Create (test): `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/{ScriptedModel,RoutingScriptedModel}.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/builder/NodeBuilderStageTest.java`（`@Nested`：`Upstream`、`Admin`）

**Interfaces:**
- Produces:
  - `public final class NodeBuilderStage`：
    - `record BuilderInput(LlmClient llm, Map<String,Object> modelParameters, String provider, String modelId, String mode, String instruction, String idealOutput, List<Map<String,Object>> planNodes, List<Map<String,Object>> planEdges, String toolCatalogueText, List<Map<String,Object>> knowledgeBases, List<Map<String,Object>> startInputs, Map<String,List<String>> nodeOutputs, Map<String,Map<String,Map<String,String>>> nodeOutputContracts, String replyLanguage, WorkflowEngine engine, PromptTemplates templates, Sleeper sleeper, Executor executor /* 可空 → 默认固定大小 min(6, n) 的线程池 */, int maxWorkers)`
    - `static List<LlmClient.Message> nodeBuilderMessages(BuilderInput input, Map<String,Object> targetNode)`（← `_run_node_builder` 的提示词装配 :1499-1567）
    - `static void validateConfig(Map<String,Object> parsed, String nodeType, WorkflowEngine engine)`（抛 `StageSchemaException`；← :1569-1596 的结构部分 + admin 的键检查）
    - `static Map<String,Object> runNodeBuilder(BuilderInput input, Map<String,Object> targetNode)`（← :1467-1610）
    - `static Map<String, Map<String,Object>> runParallelNodeBuilders(BuilderInput input)`（← :1357-1465：节点 id → config；`maxWorkers = min(maxWorkers, 节点数)`；任一失败取消排队任务并整体失败）
- Consumes: 任务 2–4；计划 4a。

- [ ] **Step 1: 写失败的测试**

`Upstream`（`DifyTestEngine` + `DifyPromptTemplates` + `ScriptedModel`）。下面这些上游测试是端到端的；本任务先把其中**只关于 Builder 阶段**的断言（调用次数、纠正消息、不泄漏响应原文、并发上限、fail-fast）写成直接调用 `NodeBuilderStage.runParallelNodeBuilders` 的用例（方法名加 `Direct` 后缀），任务 7 再整条移植：`TestBoundedFragmentRecovery` 的 5 条（988、1012、1034、1057、1100）中关于调用次数、纠正消息、不泄漏响应原文的断言；`TestReasoningEnvelopeParsing` 的 `test_unclosed_reasoning_envelope_does_not_extract_reasoning_json`（1253）与 `test_genuine_answer_array_keeps_two_attempt_correction_budget`（1274）中关于 Builder 阶段（`stage = "Builder end"`）的部分；`TestParallelNodeBuilder` 的 `test_builder_concurrency_caps_at_configured_workers`（533）、`test_higher_worker_config_runs_all_builders_in_one_wave`（589）、`test_failed_builder_cancels_queued_builders`（635）、`test_builder_response_without_config_object_fails_closed`（677）。它们在任务 7 再以端到端形式补全（任务 7 的清单里会重复出现这些名字）。

`Admin`：
```java
@Test void builderPromptIsScopedToTheTargetNode() {
    BuilderInput in = builderInput(plan(), null);
    List<LlmClient.Message> messages = NodeBuilderStage.nodeBuilderMessages(in, PlanParsing.planNodes(plan()).get(1));   // LLM
    assertEquals("system", messages.get(0).role());
    assertTrue(messages.get(0).content().contains("- LLM:")); assertFalse(messages.get(0).content().contains("- End:"));
    assertEquals("user", messages.get(1).role());
    String user = messages.get(1).content();
    assertTrue(user.contains("id=node2, type=LLM")); assertTrue(user.contains("# Selected model")); assertTrue(user.contains("GLM-5.3-Flash"));
    assertTrue(user.contains("# App mode") && user.contains("sys.query"));
    assertTrue(user.contains("\"start_inputs\":[{\"variable\":\"city\""));                // 来自计划 JSON
    assertTrue(user.trim().endsWith("Return {\"config\": {…}} for target node node2 now."));
    assertFalse(NodeBuilderStage.nodeBuilderMessages(in, PlanParsing.planNodes(plan()).get(2)).get(1).content().contains("# Selected model"));   // End 节点不带模型段
}
@Test void configContractRejectsWrappersAndUnknownKeys() {
    assertDoesNotThrow(() -> NodeBuilderStage.validateConfig(Json.readMap("{\"config\":{}}"), "LLM", admin));     // 结构合法；内容留给发布校验镜像
    assertThrows(StageSchemaException.class, () -> NodeBuilderStage.validateConfig(Json.readMap("{}"), "LLM", admin));
    assertThrows(StageSchemaException.class, () -> NodeBuilderStage.validateConfig(Json.readMap("{\"config\":[]}"), "LLM", admin));
    assertThrows(StageSchemaException.class, () -> NodeBuilderStage.validateConfig(Json.readMap("{\"config\":{\"config\":{}}}"), "LLM", admin));
    assertThrows(StageSchemaException.class, () -> NodeBuilderStage.validateConfig(Json.readMap("{\"config\":{\"node_param\":{\"prompt_template\":[]}}}"), "LLM", admin));   // 未知键
    assertThrows(StageSchemaException.class, () -> NodeBuilderStage.validateConfig(Json.readMap("{\"config\":{\"node_param\":{\"block\":{}}}}"), "Iterator", admin));        // 容器的 block 由运行器装配
    assertDoesNotThrow(() -> NodeBuilderStage.validateConfig(Json.readMap("{\"config\":{\"input_params\":[],\"output_params\":[],\"node_param\":{\"sys_prompt_content\":\"s\"}}}"), "LLM", admin));
}
```
- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='NodeBuilderStageTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

- `nodeBuilderMessages` ← :1499-1567：system = `templates.nodeBuilderSystemPrompt(type)` + `ReplyLanguage.instruction`；user = 各段依次为 `# Target node`（`id=…, type=…, label='…'`、`purpose=…`）、`# User instruction`、理想输出、`templates.modeSection()`、`modelSection`（仅 `engine.usesSelectedModel(type)` 为真的类型）、工具目录段（仅工具节点）、知识库段（admin 模板对 Retrieval 返回内容；由 `templates.knowledgeBasesSection` 非空决定）、`formatStartInputsSection`（仅 Start 类型——`engine.startNodeType().equals(type)`）、`formatNodeOutputsSection` + `formatOutputContractsSection`、`# Normalized plan and topology` + `formatParallelPlan`、结尾 `Return {"config": {…}} for target node <id> now.`。
- `validateConfig`：`config` 缺失 / 不是映射 / 嵌套了 `config` / `id` / `name` / `type` / `position` / `width` → `StageSchemaException(stage, …)`；`input_params` / `output_params` 若存在必须是列表；`node_param` 若存在必须是映射；admin：`AdminNodeChecks.unknownNodeParamKeys(type, node_param)` 非空 → 拒绝；容器类型出现 `node_param.block` → 拒绝。Dify 模式（`DifyTestEngine`）只做结构检查（Dify 的 Jinja 校验不移植，列入未移植清单）。
- `runNodeBuilder`、`runParallelNodeBuilders`：逐行移植（`plan_json` 只算一次；`stage = "Builder " + node_id`；线程池与 fail-fast）。
- `ScriptedModel` / `RoutingScriptedModel`：按本计划"测试辅助"一节。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add -A generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator
git commit -m "feat(admin): port the parallel node builder stage and add the scripted-model fixtures"
```

---

### Task 6: 图装配与工具水合

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/graph/{GraphAssembler,ToolHydrator}.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/graph/{GraphAssemblerTest,ToolHydratorTest}.java`（`@Nested`：`Upstream`、`Admin`）

**Interfaces:**
- Produces:
  - `public final class GraphAssembler { public static Map<String,Object> assemble(List<Map<String,Object>> planNodes, List<Map<String,Object>> planEdges, Map<String, Map<String,Object>> configsById, WorkflowEngine engine); }`（← `_assemble_parallel_graph` :1718-1859 的从零生成部分；返回 `{"nodes": […], "edges": […]}`）
  - `public final class ToolHydrator { public static void hydrate(Map<String,Object> graph, List<Map<String,Object>> planNodes, List<ToolCatalogueEntry> entries) }`（← `_hydrate_tool_nodes` :1612-1717 的 admin 适配）
- Consumes: 计划 4a；任务 1、4。

- [ ] **Step 1: 写失败的测试**

`Upstream`（`DifyTestEngine`；直接调用 `_assemble_parallel_graph`）：`TestAssembleParallelGraph` 的 `test_llm_reasoning_default_applies_only_to_new_nodes`（1961）、`test_loop_children_are_stamped_and_wired_to_loop_start`（1993）、`test_planned_edge_handles_are_copied_to_graph_edges`（2014）。依赖 refine 的三条（2031、2065、2092）列入未移植清单。

`Admin`（`GraphAssemblerTest.Admin`）：
```java
@Test void configsBecomeAdminNodes() {
    Map<String,Object> graph = GraphAssembler.assemble(PlanParsing.planNodes(plan()), PlanParsing.planEdges(plan()),
            Map.of("node1", Json.readMap("{\"input_params\":[],\"output_params\":[{\"key\":\"city\",\"type\":\"String\"}],\"node_param\":{}}"),
                  "node2", Json.readMap("{\"input_params\":[],\"output_params\":[],\"node_param\":{\"sys_prompt_content\":\"s\",\"prompt_content\":\"p\"},\"type\":\"LLM\",\"title\":\"x\"}"),
                  "node3", Json.readMap("{\"input_params\":[],\"output_params\":[],\"node_param\":{\"output_type\":\"text\",\"text_template\":\"t\"}}")), admin);
    List<Map<String,Object>> nodes = Graphs.nodes(graph);
    assertEquals(List.of("node1", "node2", "node3"), Graphs.ids(nodes));
    assertEquals("Start", Graphs.data(nodes.get(0)).get("type")); assertEquals("Start", Graphs.data(nodes.get(0)).get("title")); assertEquals("Collect the city.", Graphs.data(nodes.get(0)).get("desc"));
    assertEquals(Json.readMap("{\"type\":\"LLM\",\"title\":\"Recommend\",\"desc\":\"Recommend three attractions.\",\"selected\":false,\"input_params\":[],\"output_params\":[],"
            + "\"node_param\":{\"sys_prompt_content\":\"s\",\"prompt_content\":\"p\"}}"), Graphs.data(nodes.get(1)));   // config 里的 type/title 被丢弃，用计划的
    assertEquals("node1", nodes.get(0).get("id")); assertEquals("custom", nodes.get(0).get("type"));
    assertEquals(List.of("node1|null|node2", "node2|null|node3"), Graphs.endpoints(Graphs.edges(graph)));
}
@Test void containersGetStartAndEndMarkersAndTheirEdges() {
    Map<String, Object> plan = Json.readMap("{\"nodes\":[{\"id\":\"node1\",\"node_type\":\"Start\",\"label\":\"s\",\"purpose\":\"p\"},"
            + "{\"id\":\"node5\",\"node_type\":\"Iterator\",\"label\":\"loop\",\"purpose\":\"p\"},"
            + "{\"id\":\"node6\",\"node_type\":\"LLM\",\"label\":\"c\",\"purpose\":\"p\",\"parent\":\"loop\"},"
            + "{\"id\":\"node3\",\"node_type\":\"End\",\"label\":\"e\",\"purpose\":\"p\"}],"
            + "\"edges\":[{\"source\":\"node1\",\"target\":\"node5\"},{\"source\":\"node5\",\"target\":\"node3\"}]}");
    Map<String, Map<String, Object>> configs = Map.of("node1", Json.readMap("{}"), "node5", Json.readMap("{\"node_param\":{\"iterator_type\":\"byArray\"}}"),
            "node6", Json.readMap("{\"node_param\":{\"prompt_content\":\"x\"}}"), "node3", Json.readMap("{}"));
    Map<String, Object> graph = GraphAssembler.assemble(PlanParsing.planNodes(plan), PlanParsing.planEdges(plan), configs, admin);
    assertEquals(List.of("node1", "node5", "node5start", "node6", "node5end", "node3"), Graphs.ids(Graphs.nodes(graph)));
    assertEquals("node5", Graphs.nodes(graph).get(3).get("parentId"));
    assertEquals("IteratorStart", Graphs.data(Graphs.nodes(graph).get(2)).get("type"));
    assertEquals("IteratorEnd", Graphs.data(Graphs.nodes(graph).get(4)).get("type"));
    assertEquals(List.of("node1|null|node5", "node5start|null|node6", "node6|null|node5end", "node5|null|node3"), Graphs.endpoints(Graphs.edges(graph)));
}
```

`ToolHydratorTest.Admin`：
```java
@Test void mcpIdentityAndParametersComeFromTheCatalogue() {
    ToolCatalogueEntry entry = new ToolCatalogueEntry("2133383258358964226", "mcp", "bing_search", "Search", "web search",
            List.of(Map.of("key", "query", "type", "String", "required", true, "desc", "")), List.of(Map.of("key", "output", "type", "String")), Map.of("server_name", "Search"));
    Map<String,Object> planNode = Json.readMap("{\"id\":\"node4\",\"node_type\":\"MCP\",\"tool\":{\"provider_id\":\"2133383258358964226\",\"tool_name\":\"bing_search\"},\"purpose\":\"p\"}");
    Map<String,Object> graph = Graphs.graph(List.of(Graphs.node("MCP_a1b2", "MCP", "{\"input_params\":[{\"key\":\"query\",\"value_from\":\"refer\",\"value\":\"${sys.query}\",\"type\":\"String\"},"
            + "{\"key\":\"bogus\",\"value_from\":\"input\",\"value\":\"x\",\"type\":\"String\"}],\"node_param\":{\"server_code\":\"wrong\",\"tool_name\":\"wrong\"}}")), List.of());
    ToolHydrator.hydrate(graph, List.of(planNode), List.of(entry));
    Map<?, ?> data = Graphs.data(Graphs.nodes(graph).get(0));
    assertEquals(Json.readMap("{\"server_code\":\"2133383258358964226\",\"server_name\":\"Search\",\"tool_name\":\"bing_search\"}"), data.get("node_param"));
    assertEquals(Json.read("[{\"key\":\"query\",\"value_from\":\"refer\",\"value\":\"${sys.query}\",\"type\":\"String\"}]"), data.get("input_params"));
    assertEquals(Json.read("[{\"key\":\"output\",\"type\":\"String\"}]"), data.get("output_params"));
}
@Test void unknownParametersAreNotFiltered() {
    ToolCatalogueEntry entry = new ToolCatalogueEntry("2133380047921242114", "mcp", "risk_search", "", "", null, null, Map.of());
    Map<String,Object> graph = Graphs.graph(List.of(Graphs.node("MCP_a1b2", "MCP", "{\"input_params\":[{\"key\":\"anything\",\"value_from\":\"refer\",\"value\":\"${sys.query}\",\"type\":\"String\"}],\"node_param\":{}}")), List.of());
    ToolHydrator.hydrate(graph, List.of(Json.readMap("{\"id\":\"node4\",\"node_type\":\"MCP\",\"tool\":{\"provider_id\":\"2133380047921242114\",\"tool_name\":\"risk_search\"}}")), List.of(entry));
    assertEquals(1, ((List<?>) Graphs.data(Graphs.nodes(graph).get(0)).get("input_params")).size());        // 参数未知 → 不动
}
@Test void nonToolNodesAreUntouched() { /* 普通节点经 hydrate 后保持原样 */ }
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='GraphAssemblerTest,ToolHydratorTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

- `GraphAssembler.assemble` ← :1718-1859（refine 分支不移植）：
  - `labelToId`、`typeById`；对每个计划节点：`config` 去掉 `type` / `title` / `desc` / `selected` 四个键；`data = engine.nodeData(type, label 为空则取 id, purpose, config)`（任务 2 已加进接口）；节点 = `{id}` + `data`。
  - `parent`：按 label 或 id 解析成容器 id；是容器则 `engine.stampContainerChild(child, parentId, parentType, childIndex)` 并记入 `childrenByParent`。
  - 容器节点（`engine.containerTypes()`）：起止标记各一个（`engine.containerMarkerType`、`engine.newMarkerNode`、`engine.markerNodeId`，`parentId` = 容器 id；结束标记类型为 `null` 时不合成）；Dify 的 `start_node_id` / 宽高 / zIndex 与标记节点的 ReactFlow 包装字段由 `engine.newMarkerNode` 与 `engine.fillNodeDefaults` 负责。
  - 边：`source` / `target`，`source_handle` / `sourceHandle`、`target_handle` / `targetHandle` 照搬。
  - 每个容器合成入口边 `起始标记 → 第一个子节点`（计划里已有以起始标记为源的边则不合成）；admin 追加：容器内没有出边的每个真实子节点 → `结束标记`（仅当 `engine.containerMarkerType(type, false)` 非 `null`）。
- `ToolHydrator.hydrate` ← :1612-1717 的 admin 适配：先 `PlanParsing.plannedToolSelectorErrors`（有则抛 `StageSchemaException("Tool selection", 首条 detail)`）；目录为空直接返回；对每个计划里的工具节点在图中找到对应节点：`ToolCatalogue.resolveToolEntry(entries, planNode.tool, purpose)`，解析不到且计划里没有结构化选择器时用图里现有的身份字段做 `findToolEntry`；仍解析不到则跳过。命中后：MCP → `node_param.server_code = providerName`、`server_name = extra.server_name`（有则写）、`tool_name`；Plugin → `node_param.plugin_id = providerName`、`tool_id = extra.tool_id`（有则写）、`tool_name`、`plugin_name = toolLabel`。`parameters` 非 `null` → `input_params` 只保留键在目录参数名集合里的项，`output_params` = 目录的 `outputs`（非 `null` 时）；`parameters` 为 `null` → 入参与输出都不动。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add -A generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator
git commit -m "feat(admin): port graph assembly with container markers and tool hydration"
```

---

### Task 7: 主流程

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/{WorkflowGenerator,GenerationRequest,GenerationEvent,BoundaryGuard}.java`、`generator/catalog/CatalogueRouting.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/{WorkflowGeneratorTest,AdminEndToEndTest}.java`

**Interfaces:**
- Produces:
  - `public record GenerationRequest(String instruction, String idealOutput, LlmClient llm, Map<String,Object> modelParameters, Long modelMaxTokens, ModelSelection selectedModel, WorkflowEngine engine, PromptTemplates templates, List<Map<String,Object>> knowledgeBases /* 可空 */, List<ToolCatalogueEntry> toolCatalogueEntries /* null = 无目录：关闭工具与目录校验 */, String replyLanguage, int nodeBuilderMaxWorkers, Executor nodeBuilderExecutor /* 可空 */, Sleeper sleeper)`
  - `public sealed interface GenerationEvent permits GenerationEvent.Plan, GenerationEvent.Result { record Plan(PlanEvent event) implements GenerationEvent {} record Result(GenerateResult result) implements GenerationEvent {} }`
  - `public final class BoundaryGuard`：`static Optional<GenerateError> check(String instruction, String idealOutput)`（← `controllers/console/app/generator.py:558-583`；上限 `_MAX_INSTRUCTION_LENGTH = 10_000`）。
  - `public final class CatalogueRouting`：`static String resolvePromptToolCatalogue(GenerationRequest req)`（← runner.py:947-1040）与 `static ToolRouterResult runToolRouter(GenerationRequest req, String instruction, String idealOutput)`（← :1042-1101；`record ToolRouterResult(boolean needsTools, List<ToolCapabilityQuery> queries)`）。
  - `public final class WorkflowGenerator`：`public static Iterator<GenerationEvent> generate(GenerationRequest req)`（← `_iter_generation_events` :732-914）与 `public static GenerateResult generateResult(GenerationRequest req)`（← `generate_workflow_graph` :602-686：只取最后一个 `result`）。
- Consumes: 任务 1–6；计划 4a 全部；计划 2 的 `GenerateResult`。

- [ ] **Step 1: 写失败的测试**

`Upstream`（`DifyTestEngine` + `DifyPromptTemplates` + `ScriptedModel` / `RoutingScriptedModel`；端到端，断言照搬；`mode` 参数一律按 workflow 模式夹具理解）：
- `TestDynamicToolRouting`（155、172、249、267、295、313、331、357、387、409；216 依赖 refine——列入未移植清单）。
- `TestPlanDeclaredNodeOutputs`：1487、1509、1526。
- `TestParallelNodeBuilder`：533、589、635、677、871、904。
- `TestBoundedFragmentRecovery`：988、1012、1034、1057、1100。
- `TestReasoningEnvelopeParsing`：1230、1240、1253、1274。
- `TestWorkflowGeneratorWorkflowMode`：1625、1661。`TestWorkflowGeneratorFailurePaths`：2152、2171、2188、2219。`TestWorkflowGeneratorTransientRetry`：2292、2328、2356。
- `TestWorkflowGeneratorEdgeCases`：2435、2456、2524、2612、2635、2646、2710、2772。
- `TestSoleDeclaredVariable`：2116、2125、2134、2143。`TestWorkflowGeneratorContainerNodes`：2916、2941、2961。`TestWorkflowGeneratorAppMetadata`：3045、3065、3085。
- `TestWorkflowGeneratorVariableReferences`：3198、3270、3344、3695。
- `TestWorkflowGeneratorNodeIdHyphens`：3834、3857、3879、3896。`TestWorkflowGeneratorStructuredErrors`：3943、3983、4033、4084、4146、4205、4244、4313、4430、4492、4514。
- `TestWorkflowGeneratorDuplicateNodeIds`：5308。`TestWorkflowGeneratorStream`：5416、5446、5474、5498。
- `TestAutoModeResolution`、`TestWorkflowGeneratorAdvancedChatMode`、`TestWorkflowGeneratorRefine`、`TestWorkflowGeneratorFileVariables`、`TestPostprocessGraphNormalizers`、`TestValidateStructureBranchHandlesAndHttpBodies`、`TestNativeHttp*`、`TestKnownCodeToolOutputContract`、`TestNativeConstantAndMutableProducerMessages`、`TestNativeEndPublicOutputMessages` 等依赖未移植能力——整个列入 `WorkflowGeneratorTest` 的未移植清单。

`AdminEndToEndTest`（`AdminEngine` + `AdminPromptTemplates`；Planner 响应与各节点 config 如下）：
```java
private static final String PLAN = "{\"title\":\"City Guide\",\"description\":\"Recommend attractions for a city.\",\"app_name\":\"City Guide\",\"icon\":\"📍\","
        + "\"start_inputs\":[{\"variable\":\"city\",\"label\":\"City\",\"type\":\"String\"}],"
        + "\"nodes\":[{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"Start\",\"purpose\":\"Collect the city.\"},"
        + "{\"id\":\"node2\",\"label\":\"Recommend\",\"node_type\":\"LLM\",\"purpose\":\"Recommend three attractions.\"},"
        + "{\"id\":\"node3\",\"label\":\"End\",\"node_type\":\"End\",\"purpose\":\"Return the recommendations.\"}],"
        + "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"},{\"source\":\"node2\",\"target\":\"node3\"}]}";
private static final Map<String, String> CONFIGS = Map.of(
        "node1", "{\"input_params\":[],\"output_params\":[{\"key\":\"city\",\"type\":\"String\",\"desc\":\"City\"}],\"node_param\":{}}",
        "node2", "{\"input_params\":[],\"output_params\":[],\"node_param\":{\"sys_prompt_content\":\"You are a travel guide.\",\"prompt_content\":\"推荐 ${node1.city} 的三个景点。\","
                + "\"model_config\":{\"model_id\":\"whatever\",\"provider\":\"x\",\"mode\":\"chat\"}}}",
        "node3", "{\"input_params\":[],\"output_params\":[],\"node_param\":{\"output_type\":\"text\",\"text_template\":\"${node2.output}\",\"json_params\":[]}}");

@Test void happyPathProducesTheAdminConfig() {
    GenerateResult result = WorkflowGenerator.generateResult(request(new ScriptedModel(PLAN, CONFIGS), List.of()));
    assertEquals("", result.error()); assertTrue(result.errors().isEmpty());
    assertEquals("City Guide", result.appName()); assertEquals("📍", result.icon()); assertEquals("Recommend attractions for a city.", result.message());
    assertEquals(Json.readMap("{\"nodes\":["
            + "{\"id\":\"Start_115t\",\"name\":\"Start\",\"type\":\"Start\",\"desc\":\"Collect the city.\",\"config\":{\"input_params\":[],\"output_params\":[{\"key\":\"city\",\"type\":\"String\",\"desc\":\"City\"}],\"node_param\":{}},\"position\":{\"x\":12,\"y\":12},\"width\":320},"
            + "{\"id\":\"LLM_080o\",\"name\":\"Recommend\",\"type\":\"LLM\",\"desc\":\"Recommend three attractions.\",\"config\":{\"input_params\":[],\"output_params\":[],\"node_param\":{\"sys_prompt_content\":\"You are a travel guide.\","
            + "\"prompt_content\":\"推荐 ${Start_115t.city} 的三个景点。\",\"model_config\":{\"model_id\":\"GLM-5.3-Flash\",\"provider\":\"9ec8c04a\",\"mode\":\"chat\",\"params\":[],\"vision_config\":{\"enable\":false,\"params\":[]}}}}},\"position\":{\"x\":482,\"y\":12},\"width\":320},"
            + "{\"id\":\"End_0txk\",\"name\":\"End\",\"type\":\"End\",\"desc\":\"Return the recommendations.\",\"config\":{\"input_params\":[],\"output_params\":[],\"node_param\":{\"output_type\":\"text\",\"text_template\":\"${LLM_080o.output}\",\"json_params\":[]}}},\"position\":{\"x\":942,\"y\":12},\"width\":320}],"
            + "\"edges\":[{\"id\":\"Start_115t-Start_115t-LLM_080o-LLM_080o\",\"source\":\"Start_115t\",\"target\":\"LLM_080o\",\"source_handle\":\"Start_115t\",\"target_handle\":\"LLM_080o\"},"
            + "{\"id\":\"LLM_080o-LLM_080o-End_0txk-End_0txk\",\"source\":\"LLM_080o\",\"target\":\"End_0txk\",\"source_handle\":\"LLM_080o\",\"target_handle\":\"End_0txk\"}],"
            + "\"global_config\":{\"history_config\":{\"history_switch\":false,\"history_max_round\":5},\"variable_config\":{\"conversation_params\":[]}}}"), result.config());
}
@Test void eventsArePlanThenResult() {
    List<GenerationEvent> events = new ArrayList<>();
    WorkflowGenerator.generate(request(new ScriptedModel(PLAN, CONFIGS), List.of())).forEachRemaining(events::add);
    assertEquals(2, events.size());
    assertEquals("City Guide", ((GenerationEvent.Plan) events.get(0)).event().title());
    assertEquals("", ((GenerationEvent.Result) events.get(1)).result().error());
}
@Test void boundaryGuardRejectsBeforeAnyModelCall() {
    ScriptedModel model = new ScriptedModel(PLAN, CONFIGS);
    GenerateResult blank = WorkflowGenerator.generateResult(request(model, List.of(), "   "));
    assertEquals(List.of(ErrorCode.EMPTY_INSTRUCTION), codes(blank.errors()));
    assertEquals("Instruction is required", blank.error());
    assertEquals(GenerateResult.emptyConfig(), blank.config());
    GenerateResult tooLong = WorkflowGenerator.generateResult(request(model, List.of(), "x".repeat(10_001)));
    assertEquals(List.of(ErrorCode.INSTRUCTION_TOO_LONG), codes(tooLong.errors()));
    assertEquals(0, model.plannerCalls);
}
@Test void emptyPlanAndPlannerGarbageProduceTheDifyEnvelopes() {
    GenerateResult empty = WorkflowGenerator.generateResult(request(new ScriptedModel("{\"title\":\"t\",\"nodes\":[],\"edges\":[]}", Map.of()), List.of()));
    assertEquals(List.of(ErrorCode.EMPTY_PLAN), codes(empty.errors())); assertEquals("Planner returned no nodes", empty.errors().get(0).detail());
    assertEquals(GenerateResult.emptyConfig(), empty.config());
    ScriptedModel garbage = new ScriptedModel(PLAN, CONFIGS); garbage.plannerResponses = List.of("not json at all", "still not json");
    GenerateResult bad = WorkflowGenerator.generateResult(request(garbage, List.of()));
    assertEquals(List.of(ErrorCode.INVALID_JSON), codes(bad.errors())); assertEquals(2, garbage.plannerCalls); assertEquals(0, garbage.builderCalls);
}
@Test void knowledgeBasesAndModelReachThePrompts() {
    ScriptedModel model = new ScriptedModel(PLAN, CONFIGS);
    WorkflowGenerator.generateResult(request(model, List.of(Map.of("kb_id", "2133384050470051841", "name", "Regulations", "description", "公司规章制度"))));
    assertTrue(model.plannerMessages.get(1).content().contains("2133384050470051841"));
    assertTrue(model.messagesByNode.get("node2").get(0).get(1).content().contains("GLM-5.3-Flash"));
    assertEquals(4, model.calls);          // Planner + 3 个 Builder
}
```
- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='WorkflowGeneratorTest,AdminEndToEndTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

- `BoundaryGuard` ← `generator.py:558-583`：`instruction` 去空白后为空 → `EMPTY_INSTRUCTION` "Instruction is required"；`instruction` 或 `idealOutput` 长度 > 10000 → `INSTRUCTION_TOO_LONG` "Instruction and ideal output must each be at most 10000 characters"。
- `CatalogueRouting` ← runner.py:947-1040、:1042-1101：预格式化文本为空时——目录为空 → `""`；≤ 24 → `ToolCatalogue.formatToolCatalogue(entries, null)`；> 24 → Tool Router（消息 = `templates.toolRouterSystemPrompt()` + user 模板；参数 `ParamClamp.clampForToolRouter`；`LlmInvoker.invokeWithRetry`；解析；`needs_tools` 必须是布尔、`queries` 必须是数组，最多取 5 条、每条 ≤ 8 个非空关键词）→ `selectToolCandidates`；有未匹配查询或路由抛错 → `selectLegacyFallbackSelection`（**永不阻塞生成**，只记日志）。
- `WorkflowGenerator.generate` ← :732-914（`tool_catalogue_text = CatalogueRouting.resolvePromptToolCatalogue(req)`；Planner 阶段经 `_run_stage` → 失败发 `Result(empty + [err])`；空计划 → `EMPTY_PLAN`；`plannedToolSelectorErrors` → `Result`；`start_inputs` / `node_outputs` / `node_output_contracts`；发 `Plan`；Builder 阶段 → 失败发 `Result(empty + [err])`；`ToolHydrator`；`GraphPostprocessor`；`message = plan.description`、`app_name`、`icon` 去首尾空白；`StructureValidator.validate(graph, engine, ctx)`（`ctx` 由请求里的目录构造：目录为 `null` → `installedTools = null`）有错 → `Result(result.withErrors(...))`；否则 `Result(result)`）。
- `_run_stage`（:916-942）：`StageJsonException` → `INVALID_JSON`、`StageSchemaException` → `INVALID_SCHEMA`，其它异常 → `MODEL_ERROR`，detail = `"Failed to plan workflow: " + e` / `"Failed to build workflow graph: " + e`。
- `GenerateResult.config` = 后处理后的图（`{"nodes", "edges", "global_config"}`；`global_config` 缺失时用默认值）。

- [ ] **Step 4: 运行测试与全量回归确认通过**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test`
Expected: 全过。

- [ ] **Step 5: 提交**

```bash
git add -A generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator
git commit -m "feat(admin): port the generation pipeline (events, stages, routing, envelopes)"
```
