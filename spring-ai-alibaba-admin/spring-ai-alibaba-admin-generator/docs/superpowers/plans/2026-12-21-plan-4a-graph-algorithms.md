# 实施计划 4a：图算法与结构校验（Dify 通用算法移植 + admin 引擎适配）

> **形状关——已定（2026-12-23，用户在三个方案里选定"放进结构校验，集中一处"；来源是计划 3「已知边界与留给消费者的契约」第 12 条）。** 数组里的非对象元素（`input_params: ["abc"]`、`[null]`）与类型写错的容器（如 Judge 的 `branches: "x"`）在 admin 那边必败（字符串元素与类型写错的容器在 Jackson 反序列化时抛异常，`null` 元素能反序列化、随后空指针），而计划 3 的三个规则类（`AdminNodeChecks.asList`、`AdminBranchHandles`、`AdminOutputDeclarations`）会静默跳过。**决定：**
> - `WorkflowEngine` 多一个方法 `List<String> shapeProblems(Map<String, Object> node)`：返回逐条带路径的文案，空 = 没问题。`DifyTestEngine` 恒返回空（Dify 对应的是按 schema 检查模型输出，不在逐函数移植范围内）。
> - `StructureValidator.validate` 的**第 0 步**是形状关：对每个节点调 `engine.shapeProblems`，有则一条 `INVALID_SCHEMA`（带 `nodeId`，detail = 各行用 `"\n"` 连接）。**有形状问题的节点不再跑 admin 发布校验镜像**——先修形状，免得同一个节点报两套错。
> - `AdminEngine.shapeProblems` 委托 `AdminNodeShape`。形状表（哪些字段是对象、哪些是对象数组）**必须量自 admin 各处理器的 `NodeParam` 类**：写任务 7 的任务说明时逐类量出来写进去，不凭印象；标量类型写错（如 `type: 5`）不归形状关管（Jackson 会做标量强制，规则类已按"缺失"处理）。
> - 文案格式（可检索、不带取值）：数组元素不是对象 → `<路径>[<下标>] must be an object`；对象数组字段存在但不是数组 → `<路径> must be an array of objects`；对象字段存在但不是对象 → `<路径> must be an object`。路径从 `data` 之下写起（如 `input_params`、`node_param.branches`、`node_param.groups[0].variables`）。
> - 计划 3 的三个规则类**保持不动**：它们对畸形输入是空安全的，形状关在此之前已经拦下。

> **构建约定（2026-12-21 迁入 fork 后）**：本模块是 spring-ai-alibaba-admin 的子模块。文中所有 `mvn` 命令都在 fork 的 `spring-ai-alibaba-admin/` 目录下执行，并带 `-pl :spring-ai-alibaba-admin-generator-core`；源码路径 `generator-core/src/…` 相对该目录下的 `spring-ai-alibaba-admin-generator/`。本文件与设计稿位于 `spring-ai-alibaba-admin-generator/docs/superpowers/`。

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 把 Dify runner 里与引擎无关的图算法逐函数移植成 Java（节点 id 消毒、顶层分层布局、默认值、分支 handle 修复、两遍变量引用调和、fail-closed 结构校验、后处理编排），引擎专有的事实全部经 `WorkflowEngine` 接口注入；提供 admin 的实现，并用数据库里的真实样例做往返黄金测试。

**Architecture:** `generator.engine.WorkflowEngine` 是引擎事实的唯一入口；`generator.graph` 下的算法类只含 Dify 的通用控制流。admin 的事实由 `AdminEngine`（委托计划 3 的规则类）提供。正确性靠两层证据：①测试域里有一个"Dify 语义的测试引擎"`DifyTestEngine`，把上游 `test_runner.py` 中直接调用被测函数的测试原样移植过来，证明通用算法与 Dify 逐条一致；②`AdminEngine` 走 admin 形状的用例，并用 13 份完整的数据库样例做"后处理 + 校验 + 序列化"的往返黄金测试。

**Tech Stack:** Java 17、Jackson 2.17.3、JUnit 5.10.5（含 params）。

**Spec:** `docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md` §5、§7[7][8]、§9.2–§9.7。Dify 源码：`graph/dify/api/services/workflow_generation/runner.py`、`graph_normalizers.py`；上游测试：`graph/dify/api/tests/unit_tests/services/workflow_generation/test_runner.py`。

**前置:** 计划 1、2、3 已完成。

> **量事实的产物（2026-12-24；写任务说明前先看这里，不要凭记忆）**——三个只读助手把计划里的引用、上游测试与期望值逐条量过一遍，
> 事实表在 `/tmp/saagen-4a/`（临时目录，仓库外，重启可能丢；里面引用与期望值都以它们为准，有冲突时回源复核）：
> - `task1-facts.md`（56 KB，A–H 节）：plan 3 规则类的签名、`GenerateError`/`ErrorCode`/`PyRepr`、Dify `_label_from_variable` 实跑、`node1` 的 CRC 后缀、布局常数的出处、任务 1 每条期望值的核对。**任务 1 已按它的结论改进计划并交付（`855fc4bc8`）。**
> - `task23-analysis.md`（48 KB，0 与 D–I 节，精简版）与完整的 `task23-facts.md`（177 KB，另含 A–C 的逐函数引用与上游测试逐条定位）：任务 2、3 用。
> - `task456-essentials.md`（84 KB，头部 + 任务 4/5/6 三节 + 未验证与脚本清单）与完整的 `task456-facts.md`（258 KB，另含四个附录）：任务 4、5、6 用。任务 4–6 那一批里 **“任务 4–6 不存在的类”之类的头部结论已过时**（`WorkflowEngine`/`AdminEngine`/`Json`/`Graphs` 已随 `855fc4bc8` 落地），用之前先看它的 “Corrections” 一节。
> - 每个任务开工前：先读对应事实表，再逐条回源核对，然后才写任务说明。

## Global Constraints

- **图的内部形状**（全程不变）：`{"nodes": [...], "edges": [...], "global_config": {...}}`；节点 `{id, type, position, parentId?, width?, height?, data: {type, title, desc, selected, input_params, output_params, node_param}}`；边 `{id, source, sourceHandle, target, targetHandle}`。容器子节点平铺、带 `parentId`。
- `generator` 包里**不得出现** admin 的节点类型名、handle 格式、id 格式或 `${…}` 语法——这些只能经 `WorkflowEngine` 取。
- 逐函数移植的 Dify 源码范围（控制流、语句顺序、判定条件原样）：`_sanitize_node_ids` / `_rewrite_refs_in_data` / `_rewrite_var_ref`（runner.py:2751-2864）、`_layout_top_level_nodes`（:3044-3098）、`_reconcile_variable_references`（:2207-2323）、`_ordered_refs`（:2325-2343）、`_validate_structure`（:3275-3415）及其 `_collect_edge_cycle_errors`（:3417-3463）、`_collect_dangling_id_refs`（:3465-3500）、`_collect_container_errors`（:3502-3572）、`_collect_unresolved_refs`（:3612-3660）；边去重与边 id（:1937-1952）；`graph_normalizers.py` 的 `_canon`、`_canon_name`、`_match_handle`、`repair_branch_edge_handles`（:527-799）、`undeclared_branch_handles`（:802-828）。
- **明确不移植**（设计文档 §9.6 有记录）：`_insert_multi_retrieval_context_templates`、`_normalize_sys_query_reference*`、start 的 file/select 规范化、`derive_if_else_var_types`、http body 与原生 HTTP 条件检查、原生 API/Agent 输出契约、refine 逻辑。
- **上游测试移植规则**：每个任务列出要移植的上游测试（名字 + 行号）。每条移植成一个同名驼峰的 `@Test`，**断言逐条照搬**，方法 Javadoc 写 `@see test_runner.py:<行号> <python 测试名>`。若某条测试依赖上面"明确不移植"的逻辑或需要端到端的假模型，把它列进该测试类 Javadoc 的"未移植清单"并写明原因——不得悄悄跳过。
- 错误文案里的 Python `repr`：字符串用 `PyRepr.repr(String)`，列表用 `PyRepr.reprList(List)`。
- 排序一律显式：引用按 `(nodeId, variable)` 排序；同一张图的错误列表顺序稳定。
- 代码注释与 Javadoc 用中文；每个移植方法注明 Dify 来源（`@see runner.py:<行号> <函数名>`）。
- 不新增第三方依赖；Maven 一律离线：`mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='<类名>' -Dsurefire.failIfNoSpecifiedTests=false`。
- 提交信息用 conventional commits，作用域 `generator` 或 `admin`，结尾带 `Co-Authored-By: Claude Code <noreply@anthropic.com>`。
- **测试期望值**：上游测试的期望值照搬上游；admin 形状用例的期望值已按 Dify 算法逐条推演并写在本计划里。实现与期望不符时，先回到对应的源（Dify 或 admin）复核，在报告里给出证据，不得凭猜测改任何一方。

## Review Focus

1. 两个节点在 id 消毒后合并成一个（引用全指错节点）：钉在任务 3 的上游 `test_collision_between_stripped_and_existing_id_gets_a_suffix` 与 admin 用例 `takenIdIsNeverReused`。
2. 分支 handle 修复在歧义时"猜"了一个（把 IF/ELSE 对调比报错更糟）：钉在任务 5 的上游 `test_leaves_ambiguous_assignments_alone` 与 admin 用例 `ambiguousNamesAreLeftForTheValidator`。
3. 容器入参在循环体内被引用（`${Iterator_x.cities}`）被误判为未解析：钉在任务 8 黄金测试对样例 10021、10025 的零错误断言。
4. 数据库样例 10020 的 End 引用了不存在的 `Script_kAXJ`——校验器必须报且只报这一条：钉在任务 8 的 `llmSampleWithDanglingReferenceIsReportedExactly`。
5. 环检测在"数组乱序的无环图"上误报、或在"部分节点成环"时漏报：钉在任务 7 的上游 `test_two_node_cycle_is_flagged_once` 与 admin 用例 `cycleNamesEveryTrappedNode`。

## 测试辅助（任务 1 建立，全程复用；都在 `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/`）

- `Json`：`static Object read(String)`、`static Map<String,Object> readMap(String)`、`static List<Object> readList(String)`、`static String write(Object)`（紧凑）、`static <T> T copy(Object)`（经 Jackson 往返的深拷贝）。
- `Graphs`：
  - `static Map<String,Object> node(String id, String type, String dataJson)`：`LinkedHashMap{ id, type: "custom", position: {x: 0, y: 0}, data: { type, **dataJson } }`。
  - `static Map<String,Object> edge(String source, String target, String sourceHandle)`：`LinkedHashMap{ source, target }`，`sourceHandle` 非 `null` 才写入，`targetHandle = target`。
  - `static Map<String,Object> graph(List<Map<String,Object>> nodes, List<Map<String,Object>> edges)`。
  - `static Map<String,Object> data(Map<String,Object> node)`、`static String id(Map<String,Object> node)`、`static List<String> ids(List<Map<String,Object>> nodes)`。
  - `static String endpoint(Map<String,Object> edge)`：`source + "|" + sourceHandle + "|" + target`（`sourceHandle` 为 `null` 时写 `null`）；`static List<String> endpoints(List<Map<String,Object>> edges)`。
  - `static List<Map<String,Object>> nodes(Map<String,Object> graph)`、`static List<Map<String,Object>> edges(Map<String,Object> graph)`（可修改的列表引用）。

---

### Task 1: `WorkflowEngine` 接口与 `AdminEngine`

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/engine/WorkflowEngine.java`
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/graph/ValidationContext.java`
- Modify: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/graph/PyRepr.java`（**已由计划 2·任务 4-2 提前建立**，含 `repr(String)`、`reprList(List)`、`repr(Object)`；本任务只核对它满足下面的测试，缺什么补什么，不要重写）
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin/{AdminEngine,AdminNodeShape}.java`
- Create: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/{Json,Graphs}.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin/{AdminEngineTest,AdminNodeShapeTest}.java`（`PyReprTest` 已随计划 2·任务 4-2 建立，本任务按需追加用例）

**Interfaces:**
- Produces:
  - `public record ValidationContext(Set<String> installedTools, Set<String> knowledgeBaseIds, Set<String> modelKeys)`——三项都可为 `null`（`null` = 不做该项检查）。
  - `public interface WorkflowEngine`（除注明"原地修改"的方法外一律只读）：
    ```java
    record Ref(String nodeId, String variable) implements Comparable<Ref> {}   // compareTo：先 nodeId 再 variable（String.compareTo）
    // —— 词表
    Set<String> generatorOwnedMarkerTypes();          // Planner 不得产出、由生成器合成的标记类型
    Set<String> containerTypes();
    String containerMarkerType(String containerType, boolean start);          // 没有结束标记的引擎对 start=false 返回 null
    String containerKindPhrase();                    // 错误文案用
    String startNodeType();
    String workflowTerminalType();
    // —— id
    boolean isValidNodeId(Map<String, Object> node);
    String sanitizeNodeId(Map<String, Object> node, Set<String> used);        // 只对不合法的节点调用；结果必须不在 used 中
    String markerNodeId(String containerId, String markerType);
    List<String> dataIdFields();                     // data 里存"节点 id"的字段名
    // —— 引用
    void collectRefs(Object value, Set<Ref> out);
    Object rewriteVariable(Object value, String nodeId, String oldVariable, String newVariable);
    Object rewriteId(Object value, String oldId, String newId);
    boolean alwaysResolved(String nodeId);
    Optional<Boolean> namespaceStatus(Map<String, Object> graph, String nodeId, String variable);   // empty = 不是命名空间
    boolean declaresVariable(Map<String, Object> node, String variable);
    String aliasedOutput(Map<String, Object> node, String variable);
    String soleDeclaredVariable(Map<String, Object> node);
    void injectStartVariable(Map<String, Object> startNode, String variable);   // 原地修改
    String referenceDisplay(String nodeId, String variable);
    String unresolvedReferenceHint(Map<String, Object> nodeData);
    // —— 分支 handle（键空间）
    List<String> declaredBranchKeys(Map<String, Object> node);
    Map<String, String> nameAliases(Map<String, Object> node, List<String> declaredKeys);
    boolean isPlainFailBranch(Map<String, Object> node);
    Set<String> uncountedUnusedKeys();
    String edgeKey(String rawSourceHandle, String sourceId);     // null / "" / 默认 handle → "source"
    String qualifyHandle(String sourceId, String key);
    // —— 形状
    void fillNodeDefaults(Map<String, Object> node, List<Map<String, Object>> allNodes);   // 原地修改
    void fillEdgeDefaults(Map<String, Object> edge);                                           // 原地修改
    void decorateEdge(Map<String, Object> edge, Map<String, Object> sourceNode, Map<String, Object> targetNode);   // 原地修改
    Map<String, Object> newMarkerNode(String containerId, String markerType, int realChildCount);
    List<String> shapeProblems(Map<String, Object> node);   // 形状关（见文首）：数组里的非对象元素、类型写错的容器；任务 7 补全
    void stampContainerChild(Map<String, Object> child, String parentId, String parentType, int childIndex);   // 原地修改
    double layoutXOffset(); double layoutXStep(); double layoutYOffset(); double layoutYStep();
    // —— 修复与校验
    List<String> healNodes(List<Map<String, Object>> nodes);    // 原地修改；返回被改动的节点 id（去重、按首次出现顺序）
    List<String> toolIdentityProblems(Map<String, Object> node, Set<String> installedTools);   // 返回 detail 文案；非工具节点返回空
    List<GenerateError> extraStructuralChecks(Map<String, Object> graph, ValidationContext ctx);
    // —— 序列化
    Map<String, Object> serialize(Map<String, Object> graph);
    ```
  - `public final class PyRepr`：`static String repr(String s)`、`static String reprList(List<?> items)`。
  - `public final class AdminEngine implements WorkflowEngine`：构造器 `AdminEngine()` 与 `AdminEngine(ModelSelection selection)`（`selection` 为 `null` 时修复集不盖模型）。
- Consumes: 计划 3 的 `AdminNodeTypes`、`AdminIdScheme`、`AdminReferenceSyntax`、`AdminOutputDeclarations`、`AdminBranchHandles`、`AdminNormalizers`、`AdminNodeChecks`；计划 2 的 `GenerateError`、`ErrorCode`、`ModelSelection`。

- [ ] **Step 1: 写失败的测试**

`PyReprTest`（只追加下面这一个用例。原计划里 `stringsUsePythonReprRules` 的两条期望把引号写反了：CPython 的 `repr("it's")` 是 `"it's"`、`repr('say "hi"')` 是 `'say "hi"'`，`PyRepr` 与现有参数化用例 `PyReprTest.java:35-41` 本来就是对的，那六个输入已被覆盖，不再重复）：
```java
@Test void listsLookLikePythonLists() {
    assertEquals("['true', 'false']", PyRepr.reprList(List.of("true", "false")));
    assertEquals("[]", PyRepr.reprList(List.of()));
}
```
`AdminEngineTest`：
```java
class AdminEngineTest {
    private final AdminEngine engine = new AdminEngine();

    @Test void vocabularyComesFromTheAdminFacts() {
        assertEquals(Set.of("IteratorStart", "IteratorEnd", "ParallelStart", "ParallelEnd"), engine.generatorOwnedMarkerTypes());
        assertEquals(Set.of("Iterator", "Parallel"), engine.containerTypes());
        assertEquals("IteratorStart", engine.containerMarkerType("Iterator", true));
        assertEquals("IteratorEnd", engine.containerMarkerType("Iterator", false));
        assertEquals("ParallelStart", engine.containerMarkerType("Parallel", true));
        assertNull(engine.containerMarkerType("LLM", true));
        assertEquals("Start", engine.startNodeType());
        assertEquals("End", engine.workflowTerminalType());
        assertEquals(Set.of("fail"), engine.uncountedUnusedKeys());
        assertTrue(engine.dataIdFields().isEmpty());
    }
    @Test void idsFollowTheTypePrefixedScheme() {
        assertTrue(engine.isValidNodeId(Graphs.node("LLM_9V8G", "LLM", "{}")));
        assertFalse(engine.isValidNodeId(Graphs.node("node1", "LLM", "{}")));
        assertFalse(engine.isValidNodeId(Graphs.node("End_OJNP", "LLM", "{}")));            // 前缀必须是自己类型
        assertEquals("Start_115t", engine.sanitizeNodeId(Graphs.node("node1", "Start", "{}"), new HashSet<>()));
        assertEquals("IteratorStart_107n", engine.markerNodeId("Iterator_107n", "IteratorStart"));
        assertEquals("IteratorEnd_107n", engine.markerNodeId("Iterator_107n", "IteratorEnd"));
    }
    @Test void referencesAreDollarBraceExpressions() {
        Set<WorkflowEngine.Ref> refs = new LinkedHashSet<>();
        engine.collectRefs(Json.readMap("{\"prompt_content\":\"${Start_x.city} ${sys.query}\","
                + "\"node_param\":{\"value_from\":\"refer\",\"value\":\"Start_x.day\"}}"), refs);
        assertEquals(Set.of(new WorkflowEngine.Ref("Start_x", "city"), new WorkflowEngine.Ref("sys", "query"),
                new WorkflowEngine.Ref("Start_x", "day")), refs);
        assertEquals("${LLM_x.result}", engine.rewriteVariable("${LLM_x.text}", "LLM_x", "text", "result"));
        assertEquals("${LLM_080o.output}", engine.rewriteId("${node2.output}", "node2", "LLM_080o"));
        assertTrue(engine.alwaysResolved("sys"));
        assertFalse(engine.alwaysResolved("conversation"));
        assertEquals("${Start_x.city}", engine.referenceDisplay("Start_x", "city"));
        assertEquals("", engine.unresolvedReferenceHint(Json.readMap("{\"type\":\"LLM\"}")));
    }
    @Test void conversationNamespaceMustBeDeclared() {
        Map<String, Object> graph = Json.readMap("{\"nodes\":[],\"edges\":[],"
                + "\"global_config\":{\"variable_config\":{\"conversation_params\":[{\"key\":\"dest\"}]}}}");
        assertEquals(Optional.of(true), engine.namespaceStatus(graph, "conversation", "dest"));
        assertEquals(Optional.of(false), engine.namespaceStatus(graph, "conversation", "missing"));
        assertEquals(Optional.of(true), engine.namespaceStatus(graph, "sys", "query"));
        assertEquals(Optional.empty(), engine.namespaceStatus(graph, "Start_x", "city"));
    }
    @Test void handlesLiveInAKeySpaceAndAreQualifiedWithTheNodeId() {
        assertEquals("source", engine.edgeKey(null, "Judge_x"));
        assertEquals("source", engine.edgeKey("", "Judge_x"));
        assertEquals("source", engine.edgeKey("source", "Judge_x"));
        assertEquals("source", engine.edgeKey("Judge_x", "Judge_x"));
        assertEquals("true", engine.edgeKey("Judge_x_true", "Judge_x"));
        assertEquals("true", engine.edgeKey("true", "Judge_x"));
        assertEquals("Judge_x", engine.qualifyHandle("Judge_x", "source"));
        assertEquals("Judge_x_default", engine.qualifyHandle("Judge_x", "default"));
        assertEquals("Judge_x_true", engine.qualifyHandle("Judge_x", "true"));
        assertEquals("Script_x_fail", engine.qualifyHandle("Script_x", "fail"));
        Map<String, Object> judge = Graphs.node("Judge_x", "Judge", "{\"node_param\":{\"branches\":[{\"id\":\"default\"},{\"id\":\"true\"}]}}");
        assertEquals(List.of("true", "default"), engine.declaredBranchKeys(judge));
        assertEquals("default", engine.nameAliases(judge, List.of("true", "default")).get("else"));
        assertFalse(engine.isPlainFailBranch(judge));
    }
    @Test void failBranchIsOnlyDeclaredWhereTheRuntimeHonoursIt() {
        String fail = "{\"node_param\":{\"try_catch_config\":{\"strategy\":\"failBranch\"}}}";
        assertEquals(List.of("source", "fail"), engine.declaredBranchKeys(Graphs.node("Script_x1", "Script", fail)));   // 支持集里的普通节点
        assertEquals(List.of("source"), engine.declaredBranchKeys(Graphs.node("LLM_x1", "LLM", fail)));                 // 运行时不认，不声明 fail
        assertTrue(engine.isPlainFailBranch(Graphs.node("Script_x1", "Script", fail)));
        assertFalse(engine.isPlainFailBranch(Graphs.node("LLM_x1", "LLM", fail)));
        assertFalse(engine.nameAliases(Graphs.node("LLM_x1", "LLM", fail), List.of("source")).containsValue("fail"));
        assertEquals(List.of("true", "default"), engine.declaredBranchKeys(Graphs.node("Judge_x", "Judge",
                "{\"node_param\":{\"branches\":[{\"id\":\"default\"},{\"id\":\"true\"}],\"try_catch_config\":{\"strategy\":\"failBranch\"}}}")));
    }
    @Test void startVariablesAreInjectedAsDeclaredInputs() {
        Map<String, Object> start = Graphs.node("Start_x", "Start", "{\"output_params\":[]}");
        engine.injectStartVariable(start, "docs_url");
        engine.injectStartVariable(start, "docs_url");
        assertEquals(Json.read("[{\"key\":\"docs_url\",\"type\":\"String\",\"desc\":\"Docs Url\"}]"), Graphs.data(start).get("output_params"));
        assertTrue(engine.declaresVariable(start, "docs_url"));
        assertFalse(engine.declaresVariable(start, "docs_url.title"));        // 带点的引用不声明
    }
    @Test void toolIdentityUsesServerOrPluginPlusToolName() {
        Map<String, Object> mcp = Graphs.node("MCP_a1b2", "MCP",
                "{\"node_param\":{\"server_code\":\"2133383258358964226\",\"tool_name\":\"bing_search\"}}");
        assertTrue(engine.toolIdentityProblems(mcp, Set.of("mcp:2133383258358964226/bing_search")).isEmpty());
        assertEquals(List.of("Tool mcp:2133383258358964226/bing_search is not installed for this tenant"),
                engine.toolIdentityProblems(mcp, Set.of()));
        assertEquals(List.of("Tool node 'MCP_a1b2' missing provider / tool name"),
                engine.toolIdentityProblems(Graphs.node("MCP_a1b2", "MCP", "{\"node_param\":{}}"), Set.of()));
        assertTrue(engine.toolIdentityProblems(Graphs.node("LLM_a1b2", "LLM", "{}"), Set.of()).isEmpty());
    }
    @Test void scaffoldedHooksAreEmptyForNow() {
        Map<String, Object> graph = Graphs.graph(List.of(), List.of());
        assertTrue(engine.extraStructuralChecks(graph, null).isEmpty());        // 任务 7 补全
        assertTrue(engine.shapeProblems(Json.readMap("{\"id\":\"LLM_x\",\"data\":{\"type\":\"LLM\",\"input_params\":[\"abc\"]}}")).isEmpty());   // 任务 7 补全：形状关
        assertEquals(graph, engine.serialize(graph));                            // 任务 8 补全
    }
}
```
`AdminNodeShapeTest`：
```java
class AdminNodeShapeTest {
    private final AdminEngine engine = new AdminEngine();

    @Test void layoutConstantsMatchTheDesign() {
        assertEquals(12.0, engine.layoutXOffset());
        assertEquals(470.0, engine.layoutXStep());
        assertEquals(12.0, engine.layoutYOffset());
        assertEquals(340.0, engine.layoutYStep());
    }
    @Test void markerNodesHaveTheAdminShape() {
        Map<String, Object> start = engine.newMarkerNode("Iterator_107n", "IteratorStart", 2);
        Map<String, Object> end = engine.newMarkerNode("Iterator_107n", "IteratorEnd", 2);
        assertEquals(Json.readMap("{\"type\":\"custom\",\"parentId\":\"Iterator_107n\",\"position\":{\"x\":50,\"y\":152},\"width\":200,"
                + "\"data\":{\"type\":\"IteratorStart\",\"title\":\"\",\"desc\":\"\",\"selected\":false,"
                + "\"input_params\":[],\"output_params\":[],\"node_param\":{}}}"), start);
        assertEquals("IteratorEnd", Graphs.data(end).get("type"));
        assertEquals(Json.read("{\"x\":1235,\"y\":152}"), end.get("position"));
    }
    @Test void containerChildrenGetRelativeSlots() {
        Map<String, Object> child = Graphs.node("LLM_ab12", "LLM", "{}");
        engine.stampContainerChild(child, "Iterator_107n", "Iterator", 1);
        assertEquals("Iterator_107n", child.get("parentId"));
        assertEquals(Json.read("{\"x\":805,\"y\":152}"), child.get("position"));
    }
    @Test void nodeDefaultsFillTheAdminEnvelope() {
        List<Map<String, Object>> nodes = new ArrayList<>(List.of(
                Graphs.node("LLM_9V8G", "LLM", "{\"node_param\":{\"prompt_content\":\"x\"}}"), Graphs.node("End_OJNP", "End", "{}")));
        nodes.get(0).remove("type");
        nodes.get(0).remove("position");
        ((Map<String, Object>) nodes.get(0).get("data")).remove("title");
        nodes.forEach(n -> engine.fillNodeDefaults(n, nodes));
        Map<String, Object> llm = nodes.get(0);
        assertEquals("custom", llm.get("type"));
        assertEquals(Json.read("{\"x\":0,\"y\":0}"), llm.get("position"));
        assertEquals(320, llm.get("width"));
        assertEquals(Json.readMap("{\"type\":\"LLM\",\"title\":\"LLM_9V8G\",\"desc\":\"\",\"selected\":false,"
                + "\"input_params\":[],\"output_params\":[],\"node_param\":{\"prompt_content\":\"x\"}}"), Graphs.data(llm));
        assertEquals(320, nodes.get(1).get("width"));
        assertEquals("End_OJNP", Graphs.data(nodes.get(1)).get("title"));
    }
    @Test void containersAreSizedByTheirRealChildren() {
        List<Map<String, Object>> nodes = new ArrayList<>(List.of(
                Graphs.node("Iterator_107n", "Iterator", "{}"), engine.newMarkerNode("Iterator_107n", "IteratorStart", 2),
                Graphs.node("LLM_aaaa", "LLM", "{}"), Graphs.node("Script_bbbb", "Script", "{}"),
                engine.newMarkerNode("Iterator_107n", "IteratorEnd", 2)));
        nodes.get(2).put("parentId", "Iterator_107n");
        nodes.get(3).put("parentId", "Iterator_107n");
        nodes.forEach(n -> engine.fillNodeDefaults(n, nodes));
        assertEquals(1495, nodes.get(0).get("width"));        // 375 + 430 × 2 + 260
        assertEquals(400, nodes.get(0).get("height"));
        assertEquals(320, nodes.get(2).get("width"));
        assertEquals(200, nodes.get(1).get("width"));
    }
    @Test void edgeDefaultsUseTheEndpointsAsHandles() {
        Map<String, Object> edge = Graphs.edge("LLM_9V8G", "End_OJNP", null);
        edge.remove("targetHandle");
        engine.fillEdgeDefaults(edge);
        assertEquals("LLM_9V8G", edge.get("sourceHandle"));
        assertEquals("End_OJNP", edge.get("targetHandle"));
        edge = Graphs.edge("Judge_x", "LLM_9V8G", "true");
        engine.fillEdgeDefaults(edge);
        assertEquals("true", edge.get("sourceHandle"));        // 已有的 handle 不动
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='PyReprTest,AdminEngineTest,AdminNodeShapeTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败（类不存在）。

- [ ] **Step 3: 实现**

- `WorkflowEngine`：按 Interfaces 原样声明；Javadoc 逐方法注明它承载的 Dify 事实在 runner.py 的位置。
- `PyRepr`：对应 Python `repr()` 对 `str` 与 `list` 的输出（含反斜杠、换行等转义）。
- `AdminEngine`（保存 `ModelSelection selection`，可为 `null`）：
  - 词表、`containerMarkerType`、`containerKindPhrase = "an Iterator or Parallel"`：来自 `AdminNodeTypes`。
  - id：`isValidNodeId` = `AdminIdScheme.isValid(node.id, data.type)`；`sanitizeNodeId` = `AdminIdScheme.sanitize(node.id, data.type, used)`；`markerNodeId` = `markerType + "_" + 后缀`，后缀取 `containerId` 最后一个 `_` 之后的部分（没有 `_` 就取整个 id）；容器 id 对它的类型不合法时结果也不合法，由调用方（任务 3）退回 `sanitizeNodeId`；`dataIdFields` = 空。
  - 引用：收割与改写委托 `AdminReferenceSyntax`（它的 `Ref` 多一个 `projected`，适配时丢弃）；声明、别名、唯一输出委托 `AdminOutputDeclarations`；`alwaysResolved("sys")` 为真；`namespaceStatus`：`sys` → `Optional.of(true)`，`conversation` → 看 `global_config.variable_config.conversation_params[].key`，其余 `Optional.empty()`；`injectStartVariable`：向 `data.output_params` 追加 `{key, type: "String", desc}`（`desc` 用 Dify `_label_from_variable` 的规则（runner.py:3709-3714）：驼峰处与下划线拆词、每词首字母大写、空格连接；已有同 `key` 则不动）；`referenceDisplay` = `"${" + nodeId + "." + variable + "}"`；`unresolvedReferenceHint` = `""`。
  - handle：`declaredBranchKeys`、`nameAliases`、`isPlainFailBranch` 委托 `AdminBranchHandles`；**但 `declaredBranchKeys`、`nameAliases`、`isPlainFailBranch` 必须先用 `AdminNodeTypes.supportsTryCatch()` 过滤**——admin 运行时只对 `{Script, API, Plugin, MCP}` 生效 failBranch （`CommonConfig.java:101-102`、`AbstractExecuteProcessor.handleTryCatch` 对其余类型直接 return），而 `AdminBranchHandles` 与 Dify 一样只看策略、不看类型；LLM 这类非支持类型配了 `failBranch` 时**不得**声明 `fail` 键（见计划 3 的"已知边界与留给消费者的契约"第 1 条）；`declaredBranchKeys` 只去掉 `fail`、其余键照留（带 `failBranch` 的 LLM 得到 `["source"]`，这样它的普通出边仍算已声明、`fail` 出边会被校验器报出来）；`nameAliases` 不保留值为 `fail` 的项；`isPlainFailBranch` 在非支持类型上恒为 `false`（设计稿 §9.4：fail 分支只对 Script / API / Plugin / MCP 有效）；`uncountedUnusedKeys` = `{"fail"}`；`edgeKey(raw, sourceId)`：`null` / `""` / `"source"` / 等于 `sourceId` → `"source"`，以 `sourceId + "_"` 开头 → 去掉前缀，否则原样；`qualifyHandle` 委托 `AdminBranchHandles.qualify`。
  - `healNodes` 委托 `AdminNormalizers.healNodesForPreflight(nodes, selection)`。
  - `toolIdentityProblems`：非 MCP / Plugin 节点返回空；MCP 的身份 = `"mcp:" + node_param.server_code + "/" + node_param.tool_name`，Plugin 的身份 = `"plugin:" + node_param.plugin_id + "/" + node_param.tool_name`；任一部分为空 → `"Tool node '" + node.id + "' missing provider / tool name"`；不在 `installedTools` → `"Tool " + 身份 + " is not installed for this tenant"`。
  - `extraStructuralChecks` 本任务返回空列表（任务 7 补全）；`shapeProblems` 本任务返回空列表（任务 7 补全，委托 `AdminNodeShape`）；`serialize` 本任务返回入参的深拷贝（任务 8 补全）。
- `AdminNodeShape`（包内可见的静态方法；`AdminEngine` 的形状方法全部委托它）：
  - `newMarkerNode`：`{type: "custom", parentId: 容器 id, position: 起始 {50, 152} / 结束 {375 + 430 × n, 152}, width: 200, data: {type: 标记类型, title: "", desc: "", selected: false, input_params: [], output_params: [], node_param: {}}}`（`id` 由调用方经 `markerNodeId` 设置）。
  - `stampContainerChild`：**写入（覆盖）** `parentId` 与 `position = {375 + 430 × childIndex, 152}`——子节点的位置由生成器决定（设计稿 §9.5「第 i 个子节点」的槽位），不是补缺；存 `Integer`。
  - `fillNodeDefaults(node, allNodes)`（Dify `_fill_node_defaults` :3247-3262 给出前五项 `type` / `data` / `title` / `desc` / `selected`；其余是 admin 的形状，来自设计稿 §9.5 与前端 `spark-flow`，**不是 Dify 的**——Dify 的包装默认值是 `width` 244、`height` 100、浮点的 `position`，另有 `positionAbsolute`、`sourcePosition`、`targetPosition` 与子节点的 `zIndex`、`extent`，admin 的内部形状一概不要）：`type` 缺失补 `"custom"`；`data` 缺失补空映射；`data.title` 缺失补节点 id（id 缺失或为空串补 `"Node"`——Dify 只在键缺失时补，空串按缺失处理是 admin 侧的措辞决定）、`desc` 补 `""`、`selected` 补 `false`、`input_params` / `output_params` 补 `[]`、`node_param` 补 `{}`；`position` 缺失补 `{x: 0, y: 0}`（**存 `Integer`**：Jackson 把小整数读成 `Integer`，存成 `Double`/`Long` 会让按值比较的断言失败；`position`、`width`、`height` 同理）；`width` 缺失时：标记节点 200、容器 `375 + 430 × n + 260`（n = `parentId` 指向该容器且类型不是标记的节点数）、其它 320；容器 `height` 缺失补 400。已有的值一律不动。
  - `fillEdgeDefaults`：`sourceHandle` 缺失补 `source`，`targetHandle` 缺失补 `target`。
  - `decorateEdge`：空操作。
  - 布局常量 12 / 470 / 12 / 340。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin
git commit -m "feat(admin): add the WorkflowEngine seam with the admin implementation"
```

---

### Task 2: Dify 语义的测试引擎

**Files:**
- Create: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/engine/DifyTestEngine.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/engine/DifyEngineTest.java`（`@Nested`：`Declarations`、`AliasesAndSoleOutputs`、`Walker`）

**Interfaces:**
- Produces（仅测试域）：`final class DifyTestEngine implements WorkflowEngine`，把 Dify runner 硬编码的引擎事实按原样搬过来，供任务 3–8 移植上游测试时使用。
  - 合法 id：`^[a-zA-Z0-9_]+$`；消毒 = 去掉非法字符，冲突加 `_2`、`_3`…，全非法则 `node_N`（runner.py:2775-2798）。
  - 引用：占位符 `{{#id.var#}}`（严格正则见 runner.py:2156-2158，宽松正则 :2165 仅用于改写）、二元选择器、llm 的三段 `structured_output` 选择器、`_NON_SELECTOR_LIST_KEYS`（:2141-2205）；收割 `_collect_refs_in_data`（:2420-2474），改写 `_rewrite_variable_reference_in_data`（:2345-2418）。
  - 声明：`_declares_variable`（:2503-2634）及其纯函数依赖 `_llm_schema_properties`、`_llm_is_schema_less`、`_is_builtin_simple_code`（:2476-2501、:2658-2675）与 `declares_http_output`、`aliased_http_output`、`is_native_api_tool`、`declares_native_api_output`（`services/dify_builder/native_http_output_contract.py`、`native_api_output_contract.py`，都是纯函数）。`declares_native_agent_output`（依赖 pydantic 模型）不移植：agent 节点一律判为未声明。
  - 别名与唯一输出：`_OUTPUT_ALIASES`、`_aliased_output`、`_sole_declared_variable`（:2636-2749）。
  - `_inject_start_variable`（:3100-3116：`paragraph`、`required: true`、`max_length: 4096`、`options: []`、`label` 来自 `_label_from_variable` :3709-3714）。
  - handle：`declared_branch_handles`、`_name_aliases`（别名集合逐字）、`_is_plain_fail_branch`（graph_normalizers.py:456-658）；`uncountedUnusedKeys = {"__timeout", "fail-branch"}`；`edgeKey(raw, sourceId)` = `raw ?? "source"`；`qualifyHandle` = 原样返回 `key`。
  - 形状：`_fill_node_defaults`、`_fill_edge_defaults`（:3247-3268：`type: custom`、`sourceHandle: source`、`targetHandle: target`）与包装默认值（:1900-1914：`position {0,0}`、`positionAbsolute`、`width` 244、`height` 100、`sourcePosition: right`、`targetPosition: left`；容器子节点 `zIndex` 1002、`extent: parent`）；容器起始标记 `<id>start`（:1803-1828：`custom-iteration-start` / `custom-loop-start`，位置 `{60, 78}`，`parentId`、`extent`、`draggable`、`selectable`、`zIndex` 1002、`data` 含 `isInIteration` / `isInLoop`）；`containerMarkerType`：iteration → `iteration-start` / null，loop → `loop-start` / null；布局常量 80 / 320 / 280 / 160；`dataIdFields = [start_node_id, iteration_id, loop_id, parentId]`；`containerKindPhrase = "an iteration or loop"`；`decorateEdge` = Dify :1957-1978（`data.sourceType` / `targetType` / `isInIteration` / `isInLoop` / `iteration_id` / `loop_id` / `zIndex`）。
  - `alwaysResolved("sys")` 为真（按 advanced-chat 语义）；`namespaceStatus("sys")` = 已声明；`referenceDisplay` = `"{{#" + id + "." + var + "#}}"`；`unresolvedReferenceHint` = 空串。
  - 工具身份（:3574-3610）：`provider = (data.provider_id or data.provider_name).strip()`、`tool = data.tool_name.strip()`；缺失 → `"Tool node {id!r} missing provider / tool name"`；未安装 → `"Tool {provider}/{tool} is not installed for this tenant"`。
  - `healNodes`、`extraStructuralChecks` 返回空。
- Consumes: 任务 1 的 `WorkflowEngine`、`PyRepr`。

- [ ] **Step 1: 写失败的测试（移植上游测试，断言照搬）**

- `Declarations`：`test_declares_variable`（5532）、`test_list_operator_declares_its_fixed_outputs`（2138）、`test_structured_output_is_declared_only_when_really_enabled_with_a_schema`（6032）、`test_a_schema_property_is_not_a_flat_output`（6054）、`test_a_file_list_start_variables_attributes_do_not_resolve`（6470）、`test_a_scalar_start_variable_has_nothing_to_address`（6503）、`test_tool_node_declares_its_fixed_envelope`（5692）、`test_tool_node_declares_its_output_schema_properties`（5701）、`test_tool_node_rejects_an_undeclared_output_when_a_schema_is_present`（5708）、`test_tool_node_fails_open_without_an_output_schema`（5716）。
- `AliasesAndSoleOutputs`：`test_tool_result_is_aliased_to_text`（5724）、`test_invented_structured_output_name_aliases_to_text_when_never_planned`（5986）、`test_invented_structured_output_name_aliases_to_text_when_flag_off_despite_a_leftover_schema`（5996）、`test_invented_structured_output_name_is_not_aliased_when_really_enabled`（6009）、`test_single_human_input_output_is_inferred`（2116）、`test_multiple_human_input_outputs_are_ambiguous`（2125）、`test_single_parameter_extractor_output_is_inferred`（2134）。
- `Walker`：`test_walker_matches_double_brace_placeholders_only`（3724）、`test_walker_does_not_match_hyphenated_placeholders`（3916）、`test_a_three_element_list_that_is_not_structured_output_is_not_a_reference`（6143）、`test_a_genuine_selector_in_the_same_node_is_still_harvested`（7063）。

上游的 `_declares_variable` / `_aliased_output` / `_sole_declared_variable` / `_collect_refs_in_data` / `_inject_start_variable` 分别对应 `declaresVariable` / `aliasedOutput` / `soleDeclaredVariable` / `collectRefs` / `injectStartVariable`。

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='DifyEngineTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败（`DifyTestEngine` 不存在）。

- [ ] **Step 3: 实现 `DifyTestEngine`**

按 Interfaces 逐项照搬 Dify 源码。类 Javadoc 写明"仅用于验证通用算法的移植，不是产品代码"，并列出未移植项（agent 输出契约）。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。Expected: 移植的上游测试全部通过。某条不过，说明 `DifyTestEngine` 与 Dify 源码有出入——回到源码核对后修测试引擎，不改断言。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/engine
git commit -m "test(admin): add the Dify-semantics test engine validated against upstream tests"
```

---

### Task 3: 节点 id 消毒

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/graph/NodeIdSanitizer.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/graph/NodeIdSanitizerTest.java`（`@Nested`：`Upstream`、`Admin`）

**Interfaces:**
- Produces: `public final class NodeIdSanitizer { public static Map<String, String> sanitize(List<Map<String, Object>> nodes, List<Map<String, Object>> edges, WorkflowEngine engine); }`——原地修改 `nodes` / `edges`，返回 `旧 id → 新 id`（无改动时为空映射）。
- Consumes: 任务 1、2。

- [ ] **Step 1: 写失败的测试**

`Upstream`（`DifyTestEngine`，断言照搬）：`test_collision_between_stripped_and_existing_id_gets_a_suffix`（4941）、`test_sanitizes_dots_and_spaces`（4968）、`test_id_with_no_valid_characters_gets_a_fallback`（4984）、`test_postprocess_graph_edges`（5649）。

`Admin`：
```java
class Admin {
    private final AdminEngine engine = new AdminEngine();

    @Test void plannerIdsBecomeTypePrefixedAndEverythingFollows() {
        List<Map<String, Object>> nodes = new ArrayList<>(List.of(
                Graphs.node("node1", "Start", "{\"output_params\":[{\"key\":\"city\",\"type\":\"String\"}]}"),
                Graphs.node("node2", "LLM", "{\"node_param\":{\"prompt_content\":\"我想去 ${node1.city}\"}}"),
                Graphs.node("node3", "End", "{\"node_param\":{\"output_type\":\"text\",\"text_template\":\"${node2.output}\",\"json_params\":[]}}")));
        List<Map<String, Object>> edges = new ArrayList<>(List.of(Graphs.edge("node1", "node2", null), Graphs.edge("node2", "node3", null)));
        Map<String, String> idMap = NodeIdSanitizer.sanitize(nodes, edges, engine);
        assertEquals(Map.of("node1", "Start_115t", "node2", "LLM_080o", "node3", "End_0txk"), idMap);
        assertEquals(List.of("Start_115t", "LLM_080o", "End_0txk"), Graphs.ids(nodes));
        assertEquals(List.of("Start_115t|null|LLM_080o", "LLM_080o|null|End_0txk"), Graphs.endpoints(edges));
        assertEquals("我想去 ${Start_115t.city}", ((Map<?, ?>) Graphs.data(nodes.get(1)).get("node_param")).get("prompt_content"));
        assertEquals("${LLM_080o.output}", ((Map<?, ?>) Graphs.data(nodes.get(2)).get("node_param")).get("text_template"));
    }
    @Test void takenIdIsNeverReused() {
        List<Map<String, Object>> nodes = new ArrayList<>(List.of(Graphs.node("LLM_080o", "LLM", "{}"), Graphs.node("node2", "Script", "{}")));
        assertEquals(Map.of("node2", "Script_06jl"), NodeIdSanitizer.sanitize(nodes, new ArrayList<>(), engine));   // node2 的后缀 080o 已被合法 id 占用 → 重哈希
    }
    @Test void containerMarkersFollowTheirContainersSuffix() {
        List<Map<String, Object>> nodes = new ArrayList<>(List.of(
                Graphs.node("node5", "Iterator", "{\"input_params\":[{\"key\":\"cities\",\"value_from\":\"refer\",\"value\":\"${Start_x.cities}\"}],"
                        + "\"node_param\":{\"iterator_type\":\"byArray\"}}"),
                Graphs.node("node5start", "IteratorStart", "{}"),
                Graphs.node("node6", "VariableHandle", "{\"node_param\":{\"type\":\"template\",\"template_content\":\"${node5.cities} #${node5.index}\"}}"),
                Graphs.node("node5end", "IteratorEnd", "{}")));
        for (int i : new int[]{1, 2, 3}) nodes.get(i).put("parentId", "node5");
        List<Map<String, Object>> edges = new ArrayList<>(List.of(Graphs.edge("node5start", "node6", null), Graphs.edge("node6", "node5end", null)));
        NodeIdSanitizer.sanitize(nodes, edges, engine);
        assertEquals(List.of("Iterator_107n", "IteratorStart_107n", "VariableHandle_07n5", "IteratorEnd_107n"), Graphs.ids(nodes));
        assertEquals("Iterator_107n", nodes.get(2).get("parentId"));
        assertEquals("${Iterator_107n.cities} #${Iterator_107n.index}", ((Map<?, ?>) Graphs.data(nodes.get(2)).get("node_param")).get("template_content"));
        assertEquals(List.of("IteratorStart_107n|null|VariableHandle_07n5", "VariableHandle_07n5|null|IteratorEnd_107n"), Graphs.endpoints(edges));
    }
    @Test void handlePrefixedWithTheOldIdIsRewritten() {
        List<Map<String, Object>> nodes = new ArrayList<>(List.of(
                Graphs.node("node4", "Judge", "{\"node_param\":{\"branches\":[{\"id\":\"default\"},{\"id\":\"true\"}]}}"), Graphs.node("node7", "LLM", "{}")));
        List<Map<String, Object>> edges = new ArrayList<>(List.of(Graphs.edge("node4", "node7", "node4_true")));
        NodeIdSanitizer.sanitize(nodes, edges, engine);
        assertEquals(List.of("Judge_1w4g|Judge_1w4g_true|LLM_0u49"), Graphs.endpoints(edges));
    }
    @Test void validIdsAreLeftAlone() {
        List<Map<String, Object>> nodes = new ArrayList<>(List.of(Graphs.node("Start_Rzdf", "Start", "{}"),
                Graphs.node("LLM_9V8G", "LLM", "{\"node_param\":{\"prompt_content\":\"${Start_Rzdf.city}\"}}")));
        List<Map<String, Object>> edges = new ArrayList<>(List.of(Graphs.edge("Start_Rzdf", "LLM_9V8G", null)));
        assertTrue(NodeIdSanitizer.sanitize(nodes, edges, engine).isEmpty());
        assertEquals(List.of("Start_Rzdf", "LLM_9V8G"), Graphs.ids(nodes));
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='NodeIdSanitizerTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

`sanitize` ← runner.py:2751-2864，引擎事实经接口：
1. `used` = 所有 id 合法的节点的 id（合法的一律不动，先占位）。
2. 按声明顺序遍历节点，id 合法则跳过。不合法时：若节点类型属于 `generatorOwnedMarkerTypes()`，新 id = `engine.markerNodeId(父容器的新 id, 标记类型)`（父容器未改名则用原 id；算出的新 id 不合法或已在 `used` → 退回 `engine.sanitizeNodeId(node, used)`）；否则新 id = `engine.sanitizeNodeId(node, used)`。加入 `used`，记入映射，改写 `node.id`。
3. 映射为空则返回。否则：改写边的 `source` / `target`；边 `id` 按"旧 id 从长到短"做字符串替换；边的 `sourceHandle` 若以"旧 source id + `_`"开头，把前缀换成新 source id。
4. 每个节点：包装层 `parentId` 在映射里则改写；`data` 是映射时，对每个（旧, 新）调 `engine.rewriteId(data, 旧, 新)`；对 `engine.dataIdFields()` 里的每个字段，值为字符串时按"旧 id 从长到短"做子串替换（:2837-2844）。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/graph generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/graph
git commit -m "feat(admin): port node id sanitization with cross-reference rewriting"
```

---

### Task 4: 顶层分层布局与默认值

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/graph/{TopLevelLayout,GraphDefaults}.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/graph/{TopLevelLayoutTest,GraphDefaultsTest}.java`

**Interfaces:**
- Produces:
  - `public final class TopLevelLayout { public static void layout(List<Map<String, Object>> nodes, List<Map<String, Object>> edges, WorkflowEngine engine); }`（原地修改顶层节点的 `position`）。
  - `public final class GraphDefaults { public static void fillNodes(List<Map<String, Object>> nodes, WorkflowEngine engine); public static void fillEdge(Map<String, Object> edge, WorkflowEngine engine); public static void decorateEdge(Map<String, Object> edge, Map<String, Object> sourceNode, Map<String, Object> targetNode, WorkflowEngine engine); }`
- Consumes: 任务 1、2。

- [ ] **Step 1: 写失败的测试**

`TopLevelLayoutTest.Upstream`（`DifyTestEngine`，断言照搬；位置常量 80 / 320 / 280 / 160）：`test_diamond_branches_share_a_column_in_separate_lanes`（5010）、`test_out_of_order_node_array_still_flows_left_to_right`（5034）、`test_join_lands_right_of_its_deepest_branch`（5051）、`test_container_children_are_not_repositioned`（5072）、`test_cycle_members_are_parked_instead_of_hanging`（5095）。上游 `test_postprocess_lays_out_nodes_left_to_right_regardless_of_input`（2710）需要端到端的假模型，列入未移植清单（其布局部分已由前五条覆盖）。

`TopLevelLayoutTest.Admin`：
```java
@Test void diamondBranchesShareAColumnInSeparateLanes() {
    List<Map<String, Object>> nodes = new ArrayList<>(List.of(Graphs.node("Start_a1b2", "Start", "{}"), Graphs.node("LLM_c3d4", "LLM", "{}"),
            Graphs.node("Script_e5f6", "Script", "{}"), Graphs.node("End_g7h8", "End", "{}")));
    List<Map<String, Object>> edges = List.of(Graphs.edge("Start_a1b2", "LLM_c3d4", null), Graphs.edge("Start_a1b2", "Script_e5f6", null),
            Graphs.edge("LLM_c3d4", "End_g7h8", null), Graphs.edge("Script_e5f6", "End_g7h8", null));
    TopLevelLayout.layout(nodes, edges, engine);
    assertEquals(List.of(Json.read("{\"x\":12,\"y\":12}"), Json.read("{\"x\":482,\"y\":12}"), Json.read("{\"x\":482,\"y\":352}"), Json.read("{\"x\":942,\"y\":12}")),
            nodes.stream().map(n -> n.get("position")).toList());
}
@Test void containerChildrenKeepTheirOwnPositions() {
    List<Map<String, Object>> nodes = new ArrayList<>(List.of(Graphs.node("Iterator_107n", "Iterator", "{}"), Graphs.node("LLM_9V8G", "LLM", "{}")));
    nodes.get(0).put("position", Json.read("{\"x\":300,\"y\":200}"));
    nodes.get(1).put("parentId", "Iterator_107n");
    nodes.get(1).put("position", Json.read("{\"x\":805,\"y\":152}"));
    TopLevelLayout.layout(nodes, List.of(), engine);
    assertEquals(Json.read("{\"x\":12,\"y\":12}"), nodes.get(0).get("position"));
    assertEquals(Json.read("{\"x\":805,\"y\":152}"), nodes.get(1).get("position"));
}
```
`GraphDefaultsTest`：
```java
@Test void difyDefaultsAreUnchanged() {                        // @see runner.py:3247-3268、1898-1914
    List<Map<String, Object>> nodes = new ArrayList<>(List.of(Graphs.node("n1", "start", "{}"), Graphs.node("n2start", "iteration-start", "{}")));
    nodes.get(1).put("parentId", "n1");
    GraphDefaults.fillNodes(nodes, dify);
    Map<String, Object> n1 = nodes.get(0), marker = nodes.get(1);
    assertEquals("custom", n1.get("type")); assertEquals("n1", Graphs.data(n1).get("title")); assertEquals("", Graphs.data(n1).get("desc"));
    assertEquals(false, Graphs.data(n1).get("selected")); assertEquals(244, n1.get("width")); assertEquals(100, n1.get("height"));
    assertEquals("right", n1.get("sourcePosition")); assertEquals("left", n1.get("targetPosition")); assertEquals(Json.read("{\"x\":0,\"y\":0}"), n1.get("positionAbsolute"));
    assertEquals("custom-iteration-start", marker.get("type")); assertEquals(1002, marker.get("zIndex")); assertEquals("parent", marker.get("extent"));
    Map<String, Object> edge = Json.readMap("{\"source\":\"n1\",\"target\":\"n2\"}");
    GraphDefaults.fillEdge(edge, dify);
    assertEquals("custom", edge.get("type")); assertEquals("source", edge.get("sourceHandle")); assertEquals("target", edge.get("targetHandle"));
}
@Test void adminEdgesGetEndpointHandles() {
    Map<String, Object> edge = Graphs.edge("Start_a1b2", "End_g7h8", null);
    edge.remove("targetHandle");
    GraphDefaults.fillEdge(edge, admin);
    assertEquals("Start_a1b2", edge.get("sourceHandle"));
    assertEquals("End_g7h8", edge.get("targetHandle"));
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='TopLevelLayoutTest,GraphDefaultsTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

- `TopLevelLayout.layout` ← runner.py:3044-3098：顶层节点 = 没有 `parentId` 且 id 为非空字符串的节点；只统计顶层节点之间的边（自环与重复对忽略）；Kahn 求最长路径深度；环上节点停在 `max(depth) + 1`（没有任何深度时为 0）；同层按声明顺序分 lane；`x = xOffset + xStep × 深度`、`y = yOffset + yStep × lane`，常量取自引擎。
- `GraphDefaults`：`fillNodes` = 对每个节点调 `engine.fillNodeDefaults(node, nodes)`；`fillEdge` / `decorateEdge` 委托引擎。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/graph generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/graph
git commit -m "feat(admin): port the layered top-level layout and canvas defaults"
```

---

### Task 5: 分支 handle 修复

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/graph/BranchHandleRepair.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/graph/BranchHandleRepairTest.java`（`@Nested`：`Upstream`、`Admin`）

**Interfaces:**
- Produces: `public final class BranchHandleRepair`
  - 包内可见：`static String canon(String handle)`、`static String canonName(String text)`、`static String matchHandle(String handle, List<String> handles, Map<String, String> names)`。
  - `public static List<Map<String, Object>> repair(List<Map<String, Object>> nodes, List<Map<String, Object>> edges, WorkflowEngine engine)`——在键空间里修复：把能确定的边 `sourceHandle` 改成声明键，返回修不了的门目 `{node_id, target, handle, declared}`（键序即此顺序；对应 Dify 的 `unresolved`）。
  - `public static void qualify(List<Map<String, Object>> edges, WorkflowEngine engine)`——对每条边：`sourceHandle = engine.qualifyHandle(source, engine.edgeKey(sourceHandle, source))`。
  - `public static List<Map<String, Object>> undeclared(List<Map<String, Object>> nodes, List<Map<String, Object>> edges, WorkflowEngine engine)`——对应 `undeclared_branch_handles`，`handle` 报键空间里的值。
- Consumes: 任务 1、2。

- [ ] **Step 1: 写失败的测试**

`Upstream`（`DifyTestEngine`，断言照搬；`repair` 对应上游 `_repair_branch_edge_handles`，之后 `qualify` 在 Dify 语义下只把 `null` 变成 `"source"`）：`test_assigns_true_then_false_to_default_handle_edges`（5133）、`test_respects_an_already_correct_handle`（5145）、`test_leaves_ambiguous_assignments_alone`（5157）、`test_question_classifier_uses_class_ids`（5171）、`test_non_branch_nodes_are_untouched`（5191）、`test_repair_branch_edge_handles`（5661）。

`Admin`：
```java
/** 分支：default + qZWF（声明键依次是 qZWF、default）。 */
private static Map<String, Object> judge() {
    return Graphs.node("Judge_1w4g", "Judge", "{\"node_param\":{\"branches\":[{\"id\":\"default\",\"label\":\"Default Condition\"},"
            + "{\"id\":\"qZWF\",\"conditions\":[{\"operator\":\"isNotNull\",\"left\":{\"value_from\":\"refer\",\"type\":\"String\",\"value\":\"${Start_a1b2.city}\"}}]}]}}");
}
private static List<String> repaired(List<Map<String, Object>> nodes, List<Map<String, Object>> edges) {
    BranchHandleRepair.repair(nodes, edges, admin);
    BranchHandleRepair.qualify(edges, admin);
    return Graphs.endpoints(edges);
}

@Test void defaultHandleEdgesTakeTheDeclaredKeysInOrder() {
    List<Map<String, Object>> edges = new ArrayList<>(List.of(Graphs.edge("Judge_1w4g", "LLM_c3d4", null), Graphs.edge("Judge_1w4g", "Script_e5f6", "source")));
    assertTrue(BranchHandleRepair.repair(List.of(judge()), edges, admin).isEmpty());
    BranchHandleRepair.qualify(edges, admin);
    assertEquals(List.of("Judge_1w4g|Judge_1w4g_qZWF|LLM_c3d4", "Judge_1w4g|Judge_1w4g_default|Script_e5f6"), Graphs.endpoints(edges));
}
@Test void aliasesResolveOntoDeclaredKeys() {
    assertEquals(List.of("Judge_1w4g|Judge_1w4g_default|LLM_c3d4", "Judge_1w4g|Judge_1w4g_qZWF|Script_e5f6"),
            repaired(List.of(judge()), new ArrayList<>(List.of(Graphs.edge("Judge_1w4g", "LLM_c3d4", "else"), Graphs.edge("Judge_1w4g", "Script_e5f6", "if")))));
}
@Test void qualifiedAndPrefixedKeysAreRecognised() {
    Map<String, Object> node = Graphs.node("Judge_1w4g", "Judge", "{\"node_param\":{\"branches\":[{\"id\":\"default\"},{\"id\":\"true\"}]}}");
    assertEquals(List.of("Judge_1w4g|Judge_1w4g_true|LLM_c3d4", "Judge_1w4g|Judge_1w4g_default|Script_e5f6"),
            repaired(List.of(node), new ArrayList<>(List.of(Graphs.edge("Judge_1w4g", "LLM_c3d4", "true"), Graphs.edge("Judge_1w4g", "Script_e5f6", "Judge_1w4g_default")))));
}
@Test void ambiguousNamesAreLeftForTheValidator() {
    List<Map<String, Object>> edges = new ArrayList<>(List.of(Graphs.edge("Judge_1w4g", "LLM_c3d4", "maybe"), Graphs.edge("Judge_1w4g", "Script_e5f6", "perhaps")));
    assertEquals(2, BranchHandleRepair.repair(List.of(judge()), edges, admin).size());
    assertEquals(List.of("Judge_1w4g|maybe|LLM_c3d4", "Judge_1w4g|perhaps|Script_e5f6"), Graphs.endpoints(edges));
    BranchHandleRepair.qualify(edges, admin);
    List<Map<String, Object>> bad = BranchHandleRepair.undeclared(List.of(judge()), edges, admin);
    assertEquals(List.of("maybe", "perhaps"), bad.stream().map(b -> b.get("handle")).toList());
    assertEquals(List.of("qZWF", "default"), bad.get(0).get("declared"));
    assertEquals("LLM_c3d4", bad.get(0).get("target"));
}
@Test void classifierMatchesBySubjectName() {
    Map<String, Object> classifier = Graphs.node("Classifier_zMrH", "Classifier",
            "{\"node_param\":{\"conditions\":[{\"id\":\"default\",\"subject\":\"\"},{\"id\":\"HDEY\",\"subject\":\"售前服务\"}]}}");
    assertEquals(List.of("Classifier_zMrH|Classifier_zMrH_HDEY|LLM_c3d4", "Classifier_zMrH|Classifier_zMrH_default|Script_e5f6"),
            repaired(List.of(classifier), new ArrayList<>(List.of(Graphs.edge("Classifier_zMrH", "LLM_c3d4", "售前服务"), Graphs.edge("Classifier_zMrH", "Script_e5f6", null)))));
}
@Test void plainNodesGetTheSuccessHandleAndFailBranchesTheirArm() {
    Map<String, Object> script = Graphs.node("Script_e5f6", "Script", "{\"node_param\":{\"script_type\":\"python\",\"script_content\":\"def main():\\n    return {'output': 'x'}\","
            + "\"try_catch_config\":{\"strategy\":\"failBranch\"}}}");
    assertEquals(List.of("Script_e5f6|Script_e5f6|LLM_c3d4", "Script_e5f6|Script_e5f6_fail|End_g7h8", "LLM_c3d4|LLM_c3d4|End_g7h8"),
            repaired(List.of(script), new ArrayList<>(List.of(Graphs.edge("Script_e5f6", "LLM_c3d4", null), Graphs.edge("Script_e5f6", "End_g7h8", "error"),
                    Graphs.edge("LLM_c3d4", "End_g7h8", null)))));
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='BranchHandleRepairTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

- `repair` ← graph_normalizers.py:690-799（`_match_handle` :661-687，`_canon` / `_canon_name` :527-542；`_effective_handle` 的角色由 `engine.edgeKey` 承担）。对每个 `declaredBranchKeys` 非空的节点，取其出边：`effective = engine.edgeKey(edge.sourceHandle, nodeId)`；在声明键里 → 原值非 `null` 时把它写成该键，跳过；`effective` 是默认 handle（`""` / `"source"`）→ 记为"默认 handle 的未知边"；否则 `matchHandle(effective, 声明键, engine.nameAliases(node, 声明键))`，命中则改写，否则记为"具名未知边"。随后是 Dify 的三遍规则：已完成的匹配不再动；具名未知边共用同一个名字、恰好剩一个未用键、且既不是普通 fail-branch 节点、`fail` 臂也不是尚未接线 → 归到该键；默认 handle 的未知边，未用键够分 → 按声明顺序分配。"未用"不含 `engine.uncountedUnusedKeys()`。其余原样保留并作为门目返回。
- `qualify`、`undeclared` 如 Interfaces。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/graph generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/graph
git commit -m "feat(admin): port the three-pass branch handle repair"
```

---

### Task 6: 变量引用调和（两遍）

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/graph/VariableReconciler.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/graph/VariableReconcilerTest.java`（`@Nested`：`Upstream`、`Admin`）

**Interfaces:**
- Produces: `public final class VariableReconciler`
  - `public static List<WorkflowEngine.Ref> orderedRefs(List<Map<String, Object>> nodes, WorkflowEngine engine)`（← `_ordered_refs`）
  - `public static void reconcile(List<Map<String, Object>> nodes, WorkflowEngine engine)`（← `_reconcile_variable_references`，原地修改）
- Consumes: 任务 1、2。

- [ ] **Step 1: 写失败的测试**

`Upstream`（`DifyTestEngine`，断言照搬；上游都直接调用 `_reconcile_variable_references` / `_ordered_refs` / `_collect_unresolved_refs`）：
- `TestWorkflowGeneratorStructuredErrors`：`test_rejects_undeclared_code_reference_even_with_one_output`（4244）、`test_keeps_unresolved_reference_when_source_outputs_are_ambiguous`（4313）、`test_repairs_http_request_response_reference_to_body`（4345）、`test_repairs_invented_structured_output_reference_to_text_on_a_schemaless_llm`（4370）、`test_keeps_structured_output_reference_unresolved_on_a_real_structured_output_llm`（4401）。
- `TestLlmNodeDeclaresTheEngineOutputs`：`test_an_invented_name_on_a_drifted_node_is_repaired_end_to_end`（6062）、`test_a_structured_output_shaped_tag_on_a_code_node_is_not_rewritten`（6124）、`test_a_structured_output_selector_on_a_drifted_llm_is_repaired_like_the_placeholder`（6164）、`test_a_dotted_reference_to_the_start_node_is_never_injected_as_an_input`（6180）、`test_the_placeholder_form_of_that_start_reference_is_reported_too`（6209）。
- `TestAnIterationPublishesItemAndIndex`：`test_a_real_iteration_output_survives_the_repair_path_untouched`（6300）、`test_an_invented_name_on_an_iteration_is_reported_not_guessed`（6308）、`test_a_real_loop_output_survives_the_repair_path_untouched`（6348）、`test_a_non_container_node_still_has_its_invented_name_repaired`（6358）。
- `TestReferenceRepairDoesNotDependOnWalkOrder`：`test_every_walk_order_produces_the_same_repair`（6413）、`test_the_reported_errors_come_out_in_a_stable_order`（6425）。
- `TestDottedReferencesResolveByTheirRoot`：`test_a_file_list_start_variables_attributes_do_not_resolve`（6470）、`test_a_file_list_attribute_reference_is_repaired_to_its_root`（6483）、`test_a_scalar_start_variable_has_nothing_to_address`（6503）、`test_a_file_attribute_reference_survives_reconciliation_untouched`（6512 同名类内的下一条，行号以其 `def` 为准）、`test_a_dotted_reference_to_a_scalar_start_variable_is_repaired_to_its_root`（6532）、`test_a_json_object_attribute_reference_survives_reconciliation_untouched`（6547）、`test_a_dotted_root_that_names_nothing_is_still_reported`（6565）、`test_no_dotted_start_reference_ever_injects_a_form_input`（6594）、`test_an_object_output_named_structured_output_is_addressed_not_repaired`（6611）、`test_a_padded_three_element_structured_selector_is_repaired`（6636）。
- `TestNativeHttpResponseReferences`：`test_declared_http_output_survives_reconciliation`（6853）、`test_unknown_or_nested_http_alias_remains_unresolved`（6864）。

`Admin`：
```java
private static Map<String, Object> start() {
    return Graphs.node("Start_a1b2", "Start", "{\"output_params\":[{\"key\":\"city\",\"type\":\"String\",\"desc\":\"City\"}]}");
}
private static Object param(List<Map<String, Object>> nodes, int i, String field) {
    return ((Map<?, ?>) Graphs.data(nodes.get(i)).get("node_param")).get(field);
}

@Test void missingStartInputsAreInjectedOnceAsDeclaredInputs() {
    String prompt = "${Start_a1b2.city} ${Start_a1b2.town} ${Start_a1b2.town}";
    List<Map<String, Object>> nodes = new ArrayList<>(List.of(start(), Graphs.node("LLM_c3d4", "LLM", "{\"node_param\":{\"prompt_content\":\"" + prompt + "\"}}")));
    VariableReconciler.reconcile(nodes, admin);
    assertEquals(Json.read("[{\"key\":\"city\",\"type\":\"String\",\"desc\":\"City\"},{\"key\":\"town\",\"type\":\"String\",\"desc\":\"Town\"}]"),
            Graphs.data(nodes.get(0)).get("output_params"));
    assertEquals(prompt, param(nodes, 1, "prompt_content"));            // 提示词原样不动
}
@Test void aliasesAndSoleOutputsRepairInventedNames() {
    List<Map<String, Object>> nodes = new ArrayList<>(List.of(start(), Graphs.node("LLM_c3d4", "LLM", "{}"), Graphs.node("Retrieval_e5f6", "Retrieval", "{}"),
            Graphs.node("End_g7h8", "End", "{\"node_param\":{\"output_type\":\"text\",\"text_template\":\"${LLM_c3d4.text} | ${Retrieval_e5f6.result}\",\"json_params\":[]}}")));
    VariableReconciler.reconcile(nodes, admin);
    assertEquals("${LLM_c3d4.output} | ${Retrieval_e5f6.chunk_list}", param(nodes, 3, "text_template"));
}
@Test void declaredOutputsAreNeverGuessedForScript() {
    List<Map<String, Object>> nodes = new ArrayList<>(List.of(Graphs.node("Script_e5f6", "Script", "{\"output_params\":[{\"key\":\"output\",\"type\":\"String\"}]}"),
            Graphs.node("End_g7h8", "End", "{\"node_param\":{\"output_type\":\"text\",\"text_template\":\"${Script_e5f6.summary}\",\"json_params\":[]}}")));
    VariableReconciler.reconcile(nodes, admin);
    assertEquals("${Script_e5f6.summary}", param(nodes, 1, "text_template"));    // 留给校验器
}
@Test void sysIsAlwaysResolvedAndConversationIsNeverInjected() {
    String prompt = "${sys.query} ${conversation.dest}";
    List<Map<String, Object>> nodes = new ArrayList<>(List.of(start(), Graphs.node("LLM_c3d4", "LLM", "{\"node_param\":{\"prompt_content\":\"" + prompt + "\"}}")));
    VariableReconciler.reconcile(nodes, admin);
    assertEquals(1, ((List<?>) Graphs.data(nodes.get(0)).get("output_params")).size());
    assertEquals(prompt, param(nodes, 1, "prompt_content"));
}
@Test void refsAreOrderedAndUnique() {
    List<Map<String, Object>> nodes = List.of(start(), Graphs.node("LLM_c3d4", "LLM", "{\"node_param\":{\"prompt_content\":\"${Start_a1b2.town} ${Start_a1b2.city} ${sys.query}\"}}"));
    assertEquals(List.of(new WorkflowEngine.Ref("Start_a1b2", "city"), new WorkflowEngine.Ref("Start_a1b2", "town"), new WorkflowEngine.Ref("sys", "query")),
            VariableReconciler.orderedRefs(nodes, admin));
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='VariableReconcilerTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

- `orderedRefs` ← runner.py:2325-2343：收割每个节点 `data` 里的引用，去重，按 `(nodeId, variable)` 排序。
- `reconcile` ← runner.py:2207-2323：
  - 找 start 节点（`data.type == engine.startNodeType()`）；`byId`；`orderedRefs`。
  - **PASS 1**：对每个引用，`engine.alwaysResolved(nodeId)` 的跳过；目标不是 start、或变量带点、或 start 已声明 → 跳过；否则 `engine.injectStartVariable(start, var)`。
  - **PASS 2**：`alwaysResolved` 跳过；目标不存在 → 跳过（留给校验器）；已声明 → 跳过；目标是 start：变量无点 → 跳过，根未声明 → 跳过，否则替换成根；其它节点：`replacement = engine.aliasedOutput(target, var)`，为 `null` 再取 `engine.soleDeclaredVariable(target)`，仍为 `null` → 跳过；有替换值 → 对每个节点的 `data` 调 `engine.rewriteVariable(data, nodeId, var, replacement)`。
  - 上游的 `http_producer_ids`（HTTP 生产者是否唯一）属于 Dify 的 HTTP 别名逻辑，由 `DifyTestEngine.aliasedOutput` 内部处理（上游测试夹具里 HTTP 生产者都是唯一的）。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/graph generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/graph
git commit -m "feat(admin): port the two-pass variable reference reconciliation"
```

---

### Task 7: 结构校验

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/graph/StructureValidator.java`
- Modify: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin/AdminEngine.java`（补全 `extraStructuralChecks`）
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/graph/StructureValidatorTest.java`（`@Nested`：`Upstream`、`Admin`）

**Interfaces:**
- Produces: `public final class StructureValidator { public static List<GenerateError> validate(Map<String, Object> graph, WorkflowEngine engine, ValidationContext ctx); }`（`ctx` 为 `null` = 不做目录类检查）。
- Consumes: 任务 1、2；`VariableReconciler.orderedRefs`；`BranchHandleRepair.undeclared`；计划 3 的 `AdminNodeChecks`。
- **形状关（已定，见文首）**：`StructureValidator.validate` 的第 0 步，经 `engine.shapeProblems`；`AdminEngine.shapeProblems` 委托 `AdminNodeShape`，形状表量自 admin 各处理器的 `NodeParam` 类。对应用例见下方 `Admin` 一节的「形状关」部分。

- [ ] **Step 1: 写失败的测试**

`Upstream`（`DifyTestEngine`，断言照搬）：`test_self_loop_is_flagged_with_the_node_id`（5203）、`test_two_node_cycle_is_flagged_once`（5214）、`test_acyclic_graph_produces_no_errors`（5232）、`test_collect_edge_cycle_errors`（5616）、`test_collect_container_errors`（5584）、`test_collect_container_errors_empty_container`（5628）、`test_collect_container_errors_cycle`（5638）、`test_collect_unknown_tools`（5597）、`test_collect_unresolved_refs`（5609）、`test_workflow_without_end_reports_missing_terminal`（5675）、`test_validate_structure_accepts_a_structured_output_reference`（6229）、`test_validate_structure_rejects_a_flat_schema_property_reference`（6234）、`test_a_json_schema_array_is_not_a_value_selector`（7052、7063 两条）、`test_the_reported_errors_come_out_in_a_stable_order`（6425）。

`Admin`：
```java
private static final String MINIMAL = "{\"nodes\":["
        + "{\"id\":\"Start_a1b2\",\"type\":\"custom\",\"position\":{\"x\":0,\"y\":0},\"data\":{\"type\":\"Start\",\"title\":\"Start\",\"desc\":\"\",\"selected\":false,"
        + "\"input_params\":[],\"output_params\":[{\"key\":\"city\",\"type\":\"String\",\"desc\":\"City\"}],\"node_param\":{}}},"
        + "{\"id\":\"LLM_c3d4\",\"type\":\"custom\",\"position\":{\"x\":0,\"y\":0},\"data\":{\"type\":\"LLM\",\"title\":\"LLM\",\"desc\":\"\",\"selected\":false,"
        + "\"input_params\":[],\"output_params\":[],\"node_param\":{\"sys_prompt_content\":\"You help.\",\"prompt_content\":\"${Start_a1b2.city}\","
        + "\"model_config\":{\"model_id\":\"m\",\"provider\":\"p\",\"mode\":\"chat\",\"params\":[],\"vision_config\":{\"enable\":false,\"params\":[]}}}}},"
        + "{\"id\":\"End_g7h8\",\"type\":\"custom\",\"position\":{\"x\":0,\"y\":0},\"data\":{\"type\":\"End\",\"title\":\"End\",\"desc\":\"\",\"selected\":false,"
        + "\"input_params\":[],\"output_params\":[],\"node_param\":{\"output_type\":\"text\",\"text_template\":\"${LLM_c3d4.output}\",\"json_params\":[]}}}],"
        + "\"edges\":[{\"source\":\"Start_a1b2\",\"sourceHandle\":\"Start_a1b2\",\"target\":\"LLM_c3d4\",\"targetHandle\":\"LLM_c3d4\"},"
        + "{\"source\":\"LLM_c3d4\",\"sourceHandle\":\"LLM_c3d4\",\"target\":\"End_g7h8\",\"targetHandle\":\"End_g7h8\"}],"
        + "\"global_config\":{\"history_config\":{\"history_switch\":false,\"history_max_round\":5},\"variable_config\":{\"conversation_params\":[]}}}";

private static List<ErrorCode> validate(Map<String, Object> graph) { return codes(StructureValidator.validate(graph, new AdminEngine(), null)); }
private static List<ErrorCode> codes(List<GenerateError> errors) { return errors.stream().map(GenerateError::code).toList(); }
private static Map<String, Object> changed(Consumer<Map<String, Object>> mutation) { Map<String, Object> g = Json.readMap(MINIMAL); mutation.accept(g); return g; }
private static Map<String, Object> node(Map<String, Object> graph, int i) { return Graphs.nodes(graph).get(i); }

@Test void theMinimalGraphPasses() { assertEquals(List.of(), validate(Json.readMap(MINIMAL))); }
@Test void missingStartIsReportedFirstThenItsConsequences() {
    assertEquals(List.of(ErrorCode.MISSING_START, ErrorCode.DANGLING_EDGE, ErrorCode.UNKNOWN_NODE_REFERENCE),
            validate(changed(g -> Graphs.nodes(g).remove(0))));
}
@Test void nodesWithoutSuccessorsAreRejected() {
    assertEquals(List.of(ErrorCode.MISSING_SUCCESSOR), validate(changed(g -> Graphs.edges(g).remove(0))));
    assertEquals(List.of(ErrorCode.MISSING_SUCCESSOR), validate(changed(g -> Graphs.edges(g).remove(1))));
}
@Test void exactlyOneTopLevelEndIsRequired() {
    assertEquals(List.of(ErrorCode.MULTIPLE_TERMINAL), validate(changed(g -> Graphs.nodes(g).add(Graphs.node("End_h8j9", "End",
            "{\"node_param\":{\"output_type\":\"text\",\"text_template\":\"done\",\"json_params\":[]}}")))));
}
@Test void publishChecksAreMirroredAsInvalidSchema() {
    List<GenerateError> errors = StructureValidator.validate(changed(g -> ((Map<String, Object>) Graphs.data(node(g, 2)).get("node_param")).put("text_template", "")), new AdminEngine(), null);
    assertEquals(List.of(ErrorCode.INVALID_SCHEMA), codes(errors));
    assertEquals("End_g7h8", errors.get(0).nodeId());
    assertEquals("[output] is empty", errors.get(0).detail());
}
@Test void referencesMustBeDeclared() {
    assertEquals(List.of(ErrorCode.UNRESOLVED_REFERENCE), validate(changed(g -> ((Map<String, Object>) Graphs.data(node(g, 2)).get("node_param")).put("text_template", "${LLM_c3d4.nope}"))));
    assertEquals(List.of(ErrorCode.UNRESOLVED_REFERENCE), validate(changed(g -> ((Map<String, Object>) Graphs.data(node(g, 2)).get("node_param")).put("text_template", "${conversation.dest}"))));
}
@Test void duplicateAndMalformedIdsAreRejected() {
    List<GenerateError> dup = StructureValidator.validate(changed(g -> Graphs.nodes(g).add(Json.copy(node(g, 1)))), new AdminEngine(), null);
    assertEquals(List.of(ErrorCode.DUPLICATE_NODE_ID), codes(dup));
    assertEquals("Duplicate node id 'LLM_c3d4' (2 nodes share it)", dup.get(0).detail());
    assertEquals(List.of(ErrorCode.INVALID_NODE_ID), validate(changed(g -> {
        node(g, 0).put("id", "node1");
        Graphs.edges(g).get(0).put("source", "node1"); Graphs.edges(g).get(0).put("sourceHandle", "node1");
        ((Map<String, Object>) Graphs.data(node(g, 1)).get("node_param")).put("prompt_content", "${node1.city}");
    })));
}
@Test void cycleNamesEveryTrappedNode() {
    List<GenerateError> errors = StructureValidator.validate(changed(g -> Graphs.edges(g).add(Graphs.edge("LLM_c3d4", "Start_a1b2", "LLM_c3d4"))), new AdminEngine(), null);
    assertEquals(List.of(ErrorCode.GRAPH_CYCLE), codes(errors));
    assertEquals("Workflow graph contains a cycle; affected nodes: End_g7h8, LLM_c3d4, Start_a1b2", errors.get(0).detail());
}
@Test void branchesNeedADefaultAndAnEdgeEach() {
    String judgeWithDefault = "{\"node_param\":{\"branches\":[{\"id\":\"default\",\"label\":\"Default Condition\"},{\"id\":\"true\",\"conditions\":[{\"operator\":\"isNotNull\","
            + "\"left\":{\"value_from\":\"refer\",\"type\":\"String\",\"value\":\"${Start_a1b2.city}\"}}]}]}}";
    Map<String, Object> noDefault = changed(g -> {
        Graphs.nodes(g).set(1, Graphs.node("Judge_1w4g", "Judge", "{\"node_param\":{\"branches\":[{\"id\":\"true\",\"conditions\":[{\"operator\":\"isNotNull\","
                + "\"left\":{\"value_from\":\"refer\",\"type\":\"String\",\"value\":\"${Start_a1b2.city}\"}}]}]}}"));
        Graphs.edges(g).get(0).put("target", "Judge_1w4g"); Graphs.edges(g).get(0).put("targetHandle", "Judge_1w4g");
        Graphs.edges(g).get(1).put("source", "Judge_1w4g"); Graphs.edges(g).get(1).put("sourceHandle", "Judge_1w4g_true");
    });
    assertEquals(List.of(ErrorCode.MISSING_DEFAULT_BRANCH), validate(noDefault));
    Map<String, Object> defaultUnwired = changed(g -> {
        Graphs.nodes(g).set(1, Graphs.node("Judge_1w4g", "Judge", judgeWithDefault));
        Graphs.edges(g).get(0).put("target", "Judge_1w4g"); Graphs.edges(g).get(0).put("targetHandle", "Judge_1w4g");
        Graphs.edges(g).get(1).put("source", "Judge_1w4g"); Graphs.edges(g).get(1).put("sourceHandle", "Judge_1w4g_true");
    });
    assertEquals(List.of(ErrorCode.UNWIRED_BRANCH, ErrorCode.INVALID_SCHEMA), validate(defaultUnwired));
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='StructureValidatorTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

`validate` ← runner.py:3275-3415，按 Dify 的顺序：
1. 无节点 → `INVALID_SCHEMA` "Generated graph has no nodes"。
2. 重复 id → `DUPLICATE_NODE_ID` "Duplicate node id {id!r} ({n} nodes share it)"（带 `nodeId`）。
3. start ≠ 1 → `MISSING_START` "Workflow must have exactly one '{start}' node (found {n})"。
4. 终止节点 < 1 → `MISSING_TERMINAL` "Workflow must end with at least one '{terminal}' node"。
5. 边端点不存在 → `DANGLING_EDGE` "Edge source node not found: {src!r}" / "Edge target node not found: {tgt!r}"。
6. 环（`_collect_edge_cycle_errors`）→ `GRAPH_CYCLE`：自环 "Node {id!r} has an edge pointing at itself"（带 `nodeId`）；成环 "Workflow graph contains a cycle; affected nodes: {受困节点按字典序用逗号连接}"。
7. `parentId` 与 `dataIdFields` 悬空（`_collect_dangling_id_refs`）→ `UNKNOWN_NODE_REFERENCE`："Node {id!r} field {f!r} references unknown node: {ref!r}"、"Node {id!r} parentId references unknown node: {ref!r}"。
8. 容器拓扑（`_collect_container_errors`，子节点计数不含标记类型）→ `INVALID_CONTAINER`："Node {id!r} parentId {p!r} is not {containerKindPhrase} node"、"Container node {cid!r} has no child nodes"、"Cycle detected in parentId chain at node {id!r}"。
9. 工具身份：`ctx` 非 `null` 且 `installedTools` 非 `null` 时，对每个节点调 `engine.toolIdentityProblems(node, installedTools)` → `UNKNOWN_TOOL`（带 `nodeId`）。
10. 分支 handle：`BranchHandleRepair.undeclared` → `INVALID_BRANCH_HANDLE` "Edge {node} -> {target} uses handle {handle!r}, which the branch node does not declare; it declares {declared 的 reprList}"（带 `nodeId`）。
11. 未解析引用（`_collect_unresolved_refs`）：对 `VariableReconciler.orderedRefs` 里每个（已排序的）引用：`engine.alwaysResolved(nodeId)` → 跳过；`engine.namespaceStatus(graph, nodeId, variable)` 非 `empty` → 已声明跳过，未声明 → `UNRESOLVED_REFERENCE` "Conversation variable '{variable}' is not declared in global_config.variable_config.conversation_params"；目标节点不存在 → `UNKNOWN_NODE_REFERENCE` "Reference {display} points at unknown node {id!r}"（带 `nodeId`）；`engine.declaresVariable(target, variable)` 为假 → `UNRESOLVED_REFERENCE` "Reference {display} not declared on node {id!r}" + `engine.unresolvedReferenceHint(target.data)`（带 `nodeId`）。
12. `engine.extraStructuralChecks(graph, ctx)`。
0. **形状关（先于以上 12 项）**：对每个节点调 `engine.shapeProblems(node)`，非空则一条 `INVALID_SCHEMA`（带 `nodeId`，detail = 各行用 `"\n"` 连接），并记下该节点；第 12 步里的 admin 发布校验镜像**跳过**这些节点。

`AdminEngine.extraStructuralChecks`（接在 Dify 的 12 项之后，按此顺序）：
- 每个非终止类型（End / IteratorEnd / ParallelEnd）的节点至少一条出边，否则 `MISSING_SUCCESSOR` "Node '{id}' has no successor node"。
- 顶层 `End` 多于一个 → `MULTIPLE_TERMINAL` "Workflow must have exactly one top-level 'End' node (found {n})"。
- 节点 id 不合规 → `INVALID_NODE_ID` "Node id '{id}' of type {type} does not match '{Type}_[A-Za-z0-9]{4}'"。
- Judge / Classifier 没有 `id == "default"` 的分支 → `MISSING_DEFAULT_BRANCH` "Node '{id}' has no default branch; add a branch with id \"default\""。
- 每个已声明的分支键（不含 `fail`）至少一条出边，否则 `UNWIRED_BRANCH` "Branch '{key}' of node '{id}' has no outgoing edge"。
- 容器边界：一条边的两端 `parentId` 必须相同，否则 `INVALID_CONTAINER` "Edge {source} -> {target} crosses the boundary of container '{parentId}'"。
- `ctx` 非 `null` 时：`knowledgeBaseIds` 非 `null` → Retrieval 的 `knowledge_base_ids` 都要在集合里；`modelKeys` 非 `null` → 模型节点的 `model_config.provider + "/" + model_config.model_id` 要在集合里；否则 `UNKNOWN_RESOURCE` "{id} is not in the resource catalogue"。
- 发布校验镜像：每个节点 `AdminNodeChecks.check(node, edges)` 的文案与 `AdminNodeChecks.unknownNodeParamKeys(type, node_param)`（文案 "unknown node_param key(s): [k1, k2]"），有则一条 `INVALID_SCHEMA`（detail = 各文案用 `"\n"` 连接，带 `nodeId`）。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/graph generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/graph
git commit -m "feat(admin): port the fail-closed structure validation with the admin additions"
```

---

### Task 8: 后处理编排、admin 序列化与样例黄金测试

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/graph/GraphPostprocessor.java`
- Modify: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin/{AdminEngine,AdminNodeShape}.java`（补全 `serialize`）
- Modify: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin/AdminSnapshots.java`（新增 `loadGraph`、`raw`）
- Modify: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin/AdminEngineTest.java`（删掉 `scaffoldedHooksAreEmptyForNow` 里对 `serialize` 的断言）
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/graph/GraphPostprocessorTest.java`、`generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin/{AdminSerializeTest,AdminGoldenTest}.java`

**Interfaces:**
- Produces:
  - `public final class GraphPostprocessor { public static Map<String, Object> postprocess(Map<String, Object> graph, WorkflowEngine engine); }`——原地修改并返回同一个 `graph`。
  - `WorkflowEngine.serialize`（admin 版）：内部形状 → admin 最终形状（见 Step 3）。
  - 测试辅助 `AdminSnapshots.loadGraph(long versionId)` → `{"nodes", "edges", "global_config"}`（内部形状）；`AdminSnapshots.raw(long versionId)` → 样例文件原样。
- Consumes: 任务 1–7。

- [ ] **Step 1: 写失败的测试**

`GraphPostprocessorTest.Upstream`（`DifyTestEngine`）：`test_postprocess_dedupes_repeated_edges`（2772）与 `test_an_unrepairable_branch_handle_is_an_invalid_branch_handle_error_naming_the_node`（6751）需要端到端的假模型——把其中关于**去重**与"校验器报 `INVALID_BRANCH_HANDLE`"的断言抽出来，分别写成 `repeatedEdgesAreDedupedAndIdsFollowTheHandles` 与 `undeclaredHandleSurvivesPostprocessAndIsReported`，输入照上游夹具里的图（`@see` 写上游行号）。

`GraphPostprocessorTest.Admin`：
```java
@Test void orderIsSanitizeLayoutDefaultsHandlesDedupeReconcileHeal() {
    // node1(Start) → node2(LLM, 引用 ${node1.town}) → node3(End)；重复边；handle 未限定
    Map<String, Object> graph = Json.readMap("{\"nodes\":["
            + "{\"id\":\"node1\",\"data\":{\"type\":\"Start\",\"output_params\":[]}},"
            + "{\"id\":\"node2\",\"data\":{\"type\":\"LLM\",\"node_param\":{\"sys_prompt_content\":\"s\",\"prompt_content\":\"${node1.town}\","
            + "\"model_config\":{\"model_id\":\"old\",\"provider\":\"x\",\"mode\":\"chat\"}}}},"
            + "{\"id\":\"node3\",\"data\":{\"type\":\"End\",\"node_param\":{\"output_type\":\"text\",\"text_template\":\"${node2.output}\",\"json_params\":[]}}}],"
            + "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"},{\"source\":\"node1\",\"target\":\"node2\"},{\"source\":\"node2\",\"target\":\"node3\"}],\"global_config\":{}}");
    GraphPostprocessor.postprocess(graph, new AdminEngine(new ModelSelection("9ec8c04a", "GLM-5.3-Flash", "chat")));
    List<Map<String, Object>> nodes = Graphs.nodes(graph), edges = Graphs.edges(graph);
    assertEquals(List.of("Start_115t", "LLM_080o", "End_0txk"), Graphs.ids(nodes));
    assertEquals("custom", nodes.get(0).get("type")); assertEquals(320, nodes.get(0).get("width")); assertEquals("Start_115t", Graphs.data(nodes.get(0)).get("title"));
    assertEquals(Json.read("{\"x\":12,\"y\":12}"), nodes.get(0).get("position")); assertEquals(Json.read("{\"x\":482,\"y\":12}"), nodes.get(1).get("position"));
    assertEquals("[{\"key\":\"town\",\"type\":\"String\",\"desc\":\"Town\"}]", Json.write(Graphs.data(nodes.get(0)).get("output_params")));   // 引用调和注入了 start 变量
    assertEquals("${Start_115t.town}", ((Map<?, ?>) Graphs.data(nodes.get(1)).get("node_param")).get("prompt_content"));
    assertEquals("GLM-5.3-Flash", ((Map<?, ?>) ((Map<?, ?>) Graphs.data(nodes.get(1)).get("node_param")).get("model_config")).get("model_id"));     // 修复集盖了模型
    assertEquals(List.of("Start_115t-Start_115t-LLM_080o-LLM_080o", "LLM_080o-LLM_080o-End_0txk-End_0txk"), edges.stream().map(e -> e.get("id")).toList());
    assertTrue(StructureValidator.validate(graph, new AdminEngine(), null).isEmpty());
}
```

`AdminSerializeTest`：
```java
@Test void flatGraphBecomesTheAdminEnvelope() {
    Map<String, Object> graph = Json.readMap("{\"nodes\":[{\"id\":\"Start_a1b2\",\"type\":\"custom\",\"position\":{\"x\":12,\"y\":12},\"width\":320,"
            + "\"data\":{\"type\":\"Start\",\"title\":\"开始\",\"desc\":\"d\",\"selected\":false,\"input_params\":[],\"output_params\":[{\"key\":\"city\",\"type\":\"String\"}],\"node_param\":{}}}],"
            + "\"edges\":[{\"id\":\"Start_a1b2-Start_a1b2-End_g7h8-End_g7h8\",\"source\":\"Start_a1b2\",\"sourceHandle\":\"Start_a1b2\",\"target\":\"End_g7h8\",\"targetHandle\":\"End_g7h8\"}],"
            + "\"global_config\":{\"history_config\":{\"history_switch\":false,\"history_max_round\":5},\"variable_config\":{\"conversation_params\":[]}}}");
    Map<String, Object> out = new AdminEngine().serialize(graph);
    assertEquals(Json.readMap("{\"nodes\":[{\"id\":\"Start_a1b2\",\"name\":\"开始\",\"type\":\"Start\",\"desc\":\"d\",\"config\":{\"input_params\":[],"
            + "\"output_params\":[{\"key\":\"city\",\"type\":\"String\"}],\"node_param\":{}},\"position\":{\"x\":12,\"y\":12},\"width\":320}],"
            + "\"edges\":[{\"id\":\"Start_a1b2-Start_a1b2-End_g7h8-End_g7h8\",\"source\":\"Start_a1b2\",\"target\":\"End_g7h8\",\"source_handle\":\"Start_a1b2\",\"target_handle\":\"End_g7h8\"}],"
            + "\"global_config\":{\"history_config\":{\"history_switch\":false,\"history_max_round\":5},\"variable_config\":{\"conversation_params\":[]}}}"), out);
}
@Test void containerChildrenAreNestedIntoTheBlock() {
    Map<String, Object> graph = Json.readMap("{\"nodes\":[{\"id\":\"Iterator_107n\",\"type\":\"custom\",\"position\":{\"x\":12,\"y\":12},\"width\":1495,\"height\":400,"
            + "\"data\":{\"type\":\"Iterator\",\"title\":\"Loop\",\"desc\":\"\",\"selected\":false,\"input_params\":[],\"output_params\":[],\"node_param\":{\"iterator_type\":\"byArray\"}}},"
            + "{\"id\":\"IteratorStart_107n\",\"type\":\"custom\",\"parentId\":\"Iterator_107n\",\"position\":{\"x\":50,\"y\":152},\"width\":200,"
            + "\"data\":{\"type\":\"IteratorStart\",\"title\":\"\",\"desc\":\"\",\"selected\":false,\"input_params\":[],\"output_params\":[],\"node_param\":{}}},"
            + "{\"id\":\"LLM_9V8G\",\"type\":\"custom\",\"parentId\":\"Iterator_107n\",\"position\":{\"x\":805,\"y\":152},\"width\":320,"
            + "\"data\":{\"type\":\"LLM\",\"title\":\"LLM\",\"desc\":\"\",\"selected\":false,\"input_params\":[],\"output_params\":[],\"node_param\":{}}}],"
            + "\"edges\":[{\"id\":\"a\",\"source\":\"IteratorStart_107n\",\"sourceHandle\":\"IteratorStart_107n\",\"target\":\"LLM_9V8G\",\"targetHandle\":\"LLM_9V8G\"}],\"global_config\":{}}");
    Map<String, Object> out = new AdminEngine().serialize(graph);
    assertEquals(1, Graphs.nodes(out).size());
    Map<String, Object> iterator = Graphs.nodes(out).get(0);
    assertEquals(Json.read("[\"id\",\"name\",\"type\",\"desc\",\"config\",\"position\",\"width\",\"height\"]"), new ArrayList<>(iterator.keySet()));
    Map<String, Object> block = (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) iterator.get("config")).get("node_param")).get("block"));
    assertEquals(List.of("IteratorStart_107n", "LLM_9V8G"), Graphs.ids(Graphs.nodes(block)));
    assertEquals("Iterator_107n", Graphs.nodes(block).get(1).get("parent_id"));
    assertEquals(List.of("id", "name", "type", "desc", "config", "position", "width", "parent_id"), new ArrayList<>(Graphs.nodes(block).get(1).keySet()));
    assertEquals(1, Graphs.edges(block).size());
    assertTrue(Graphs.edges(out).isEmpty());
}
```

`AdminGoldenTest`（黄金测试，用例号即样例文件的 version id）：
```java
static Stream<Long> completeSamples() { return AdminSnapshots.COMPLETE.stream().filter(id -> id != 10020L); }

@ParameterizedTest @MethodSource("completeSamples")
void realSamplesSurvivePostprocessValidationAndRoundTrip(long versionId) {
    Map<String, Object> graph = AdminSnapshots.loadGraph(versionId);
    GraphPostprocessor.postprocess(graph, new AdminEngine());
    List<GenerateError> errors = StructureValidator.validate(graph, new AdminEngine(), null);
    assertTrue(errors.isEmpty(), () -> "sample " + versionId + ": " + errors);
    assertSameWorkflow(AdminSnapshots.raw(versionId), new AdminEngine().serialize(graph), versionId);
}
@Test void llmSampleWithDanglingReferenceIsReportedExactly() {
    Map<String, Object> graph = AdminSnapshots.loadGraph(10020L);
    GraphPostprocessor.postprocess(graph, new AdminEngine());
    List<GenerateError> errors = StructureValidator.validate(graph, new AdminEngine(), null);
    assertEquals(1, errors.size());
    assertEquals(ErrorCode.UNKNOWN_NODE_REFERENCE, errors.get(0).code());
    assertEquals("Script_kAXJ", errors.get(0).nodeId());
    assertEquals("Reference ${Script_kAXJ.output} points at unknown node 'Script_kAXJ'", errors.get(0).detail());
    assertSameWorkflow(AdminSnapshots.raw(10020L), new AdminEngine().serialize(graph), 10020L);
}
```
`assertSameWorkflow(raw, serialized, versionId)`：递归比较（容器进入 `node_param.block`）——两边的**节点集合**（按 `id`）相同，每个节点的 `type`、`name`、`config` 深相等；**边集合**（按 `id`）相同，每条边的 `source` / `source_handle` / `target` / `target_handle` 相等；`global_config` 深相等。位置与宽高不比较。

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='GraphPostprocessorTest,AdminSerializeTest,AdminGoldenTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败 / 断言失败（`serialize` 仍是深拷贝、没有 `GraphPostprocessor`）。

- [ ] **Step 3: 实现**

- `GraphPostprocessor.postprocess` ← runner.py:1864-2031 的步骤顺序，admin 适配见设计文档 §7[7]：
  1. `NodeIdSanitizer.sanitize(nodes, edges, engine)`；
  2. `TopLevelLayout.layout(nodes, edges, engine)`；
  3. `GraphDefaults.fillNodes(nodes, engine)`；
  4. `BranchHandleRepair.repair(nodes, edges, engine)`（返回的未解决门目只记日志——`java.util.logging`，INFO，文案 "cannot re-home edge {source} -> {target} (handle {handle}; node declares {declared})"）；
  5. 对每条边：`GraphDefaults.fillEdgeDefaults(edge, engine)`，然后 `edge.sourceHandle = engine.qualifyHandle(source, engine.edgeKey(sourceHandle, source))`；
  6. 边去重与边 id（:1937-1952）：键 `(source, sourceHandle, target, targetHandle)`，重复的丢弃，`id = source + "-" + sourceHandle + "-" + target + "-" + targetHandle`；随后对每条保留下来的边 `GraphDefaults.decorateEdge(edge, sourceNode, targetNode, engine)`；
  7. `VariableReconciler.reconcile(nodes, engine)`；
  8. `engine.healNodes(nodes)`。
- `AdminEngine.serialize`（`AdminNodeShape.serialize`）：
  - 顶层节点 = 没有 `parentId` 的节点；按出现顺序输出；admin 节点的键序：`id, name, type, desc（仅非空时）, config, position, width（有则写）, height（有则写）`；`config = {input_params, output_params, node_param}`（三者都来自 `data`）。
  - 容器（类型属于 `containerTypes()`）：`parentId` 指向它的节点放进 `node_param.block.nodes`（每个子节点多一个末尾键 `parent_id`），两端 `parentId` 都是该容器的边放进 `node_param.block.edges`。
  - admin 边的键序：`id, source, target, source_handle, target_handle`。顶层边 = 两端都不是容器子节点的边。
  - `global_config` 原样输出（缺失时输出 `GenerateResult.defaultGlobalConfig()`）。

- [ ] **Step 4: 运行测试与全量回归确认通过**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test`
Expected: 全过。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator
git commit -m "feat(admin): port the postprocess orchestration, admin serialization and sample golden tests"
```
