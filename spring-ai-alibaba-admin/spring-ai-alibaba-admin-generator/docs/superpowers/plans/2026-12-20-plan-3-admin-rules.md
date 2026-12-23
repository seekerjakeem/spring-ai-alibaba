# 实施计划 3：admin 引擎规则

> **构建约定（2026-12-21 迁入 fork 后）**：本模块是 spring-ai-alibaba-admin 的子模块。文中所有 `mvn` 命令都在 fork 的 `spring-ai-alibaba-admin/` 目录下执行，并带 `-pl :spring-ai-alibaba-admin-generator-core`；源码路径 `generator-core/src/…` 相对该目录下的 `spring-ai-alibaba-admin-generator/`。本文件与设计稿位于 `spring-ai-alibaba-admin-generator/docs/superpowers/`。

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 把 spring-ai-alibaba-admin 运行时里与"生成工作流 JSON"有关的事实，写成一组无状态、可单测的 Java 规则类：节点词表与角色、节点 id 方案、`${…}` 引用语法、输出声明表、分支 handle、发布校验镜像、共享修复集、节点速查片段。

**Architecture:** 全部放在 `com.alibaba.cloud.ai.studio.generator.admin` 包，都是静态工具类，输入输出都是 JSON 树（`Map` / `List` / 标量），节点采用流水线内部的形状（见下）。它们只陈述 admin 的事实，不含任何流程控制；计划 4 的 `WorkflowEngine` 适配器把这些类接到 Dify 的通用算法上。正确性靠两类测试保证：规则的正反用例，以及**用数据库里的真实样例做黄金测试**（完整的样例必须全部通过发布校验镜像、修复集对它们必须是空操作）。

**Tech Stack:** Java 17、Jackson 2.17.3、JUnit 5.10.5（含 params）。

**Spec:** `docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md` §9.1–§9.8。事实依据：`docs/admin-workflow-json-源码与数据核对.md`；admin 源码 `graph/spring-ai-alibaba/spring-ai-alibaba-admin/spring-ai-alibaba-admin-server-core/src/main/java/com/alibaba/cloud/ai/studio/core/workflow/processor/`；数据库样例 `docs/admin-db-snapshot/application_version/<id>.json`。

**前置:** 计划 1、计划 2 已完成。

## Global Constraints

- **流水线内部的节点形状**（与 Dify 的线格式一致，见设计文档 §5.2），本计划的所有规则类都按它读写：
  ```
  节点  { "id", "type": "custom", "position", "parentId"?, "width"?, "height"?,
          "data": { "type", "title", "desc", "selected", "input_params"?, "output_params"?, "node_param"? } }
  边    { "id", "source", "sourceHandle", "target", "targetHandle" }
  ```
  容器子节点是平铺的（带 `parentId`），`node_param` 里**没有** `block`。
- 数据库样例是 admin 的最终形状（`config.input_params` / `config.output_params` / `config.node_param`，容器子节点在 `node_param.block` 里）。测试统一通过测试辅助类 `AdminSnapshots` 转成内部形状，不要在各测试里各写一套转换。
- admin 的发布校验文案**逐字照抄**源码（英文，含全角冒号等标点），便于用户在 admin 里看到同一句话。源码里的空指针隐患（如 `left == null` 时仍调用 `left.getValue()`）在镜像里做空值保护，并在 Javadoc 里注明。
- 代码注释与 Javadoc 用中文；每个镜像自 admin 的方法 Javadoc 注明来源（`@see admin <类名>#<方法名>` 与行号）。
- 不新增第三方依赖；Maven 一律离线：`mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='<类名>' -Dsurefire.failIfNoSpecifiedTests=false`。
- 提交信息用 conventional commits，作用域 `admin`，结尾带 `Co-Authored-By: Claude Code <noreply@anthropic.com>`。
- 规则类不打印日志、不访问网络或数据库。
- **实现与测试期望不符时以 admin 源码与数据库样例为准**；发现设计文档（§9）与源码冲突时，在报告里明确指出，不要自行改规则。

## Review Focus

1. 把数据库里**手工绘制且能运行**的完整样例判为不合法（校验镜像过严或写错）：钉在每个规则类对 `AdminSnapshots.COMPLETE` 的全量断言上（任务 6、任务 7）。
2. `${…}` 收割时的误判：`${}`、只有根没有键的 `${node}`、JSON 字符串里恰好含 `${` 的普通文本：钉在任务 3 的 `collect` 用例。
3. id 消毒的碰撞处理写错会让两个节点合并成一个：钉在任务 2 的 `collisionIsResolvedByRehashing`（用真实碰撞对 `node2` / `node17`）。
4. 速查片段里出现 admin 不认识的 `node_param` 字段名（运行时被静默忽略，等于丢了配置）：钉在任务 8–10 每个片段自检的 `unknownNodeParamKeys` 断言。
5. `value_from` 补默认值时把字面量误判成引用：钉在任务 7 的 `valueFromFollowsTheShapeOfTheValue`。

## 已知边界与留给消费者的契约（2026-12-23，来自各任务的独立审查）

> 这一节记录**审查确认过、但决定不在本计划里改**的边界。它们不是缺陷，但**下游消费者（计划 4a 的 `AdminEngine`、计划 4b 的 Builder）必须知道**，否则会把"能过校验"误当成"运行时会生效"。

1. **失败臂只在 admin 支持的类型上生效——消费者必须 gate**。`AdminBranchHandles.declaredKeys` 与 `isPlainFailBranch` **只按 `try_catch_config.strategy == "failBranch"` 判定**，不看类型（Dify 同样与类型无关）。但 admin 运行时只对 `{Script, API, Plugin, MCP}` 生效（`CommonConfig.tryCatchSupportNodeTypeSet`，`CommonConfig.java:101-102`；`AbstractExecuteProcessor.handleTryCatch` 对其余类型直接 `return`）。**因此：**
   - 生成器在**非支持类型**（如 `LLM`，真实样例里就有 LLM 带 `try_catch_config`）上看到 `failBranch` 时，不得据此认为存在一条可走的 `fail` 出边；
   - 计划 4a 的 `AdminEngine` 实现 `declaredBranchKeys` 时，应当把 `AdminNodeTypes.supportsTryCatch()` 作为判据之一（即：非支持类型上不声明 `fail` 键），**并在那里写明这一取舍**——本计划的 `AdminBranchHandles` 保持与 Dify 一致、不改。
   - 生成器侧同理：向模型描述 fail 分支时，只对支持集内的类型说明。
2. **`AdminOutputDeclarations` 有两处是"静态表近似动态运行时"**，审查确认是设计 §9.3 的原样照搬，**不要"顺手修正"**：
   - `Plugin`：运行时输出是工具返回的**原始字符串**（`PluginExecuteProcessor` 用 `result.getOutput()`），不是按 `output_params` 逐键构造；表里取 `output_params[].key` 是对"解析后的工具响应"的近似。
   - `AppComponent`（json 模式）与 `API`（primitive 模式）：运行时可能产出比 `output_params` **更多**的键（AppComponent 还会给 `outputStream` 与任意结果键；API 只在 UI 默认参数下才是固定 `output`）。引用校验按表走，宁可宽松也不要漏报。
3. **`AdminReferenceSyntax` 的两条判定是"贴着 admin、不贴 Dify"的**：`parse` **不裁剪空白**（admin 按原样查表达式，带空格的引用本来就解析不了，应当报出来而不是被悄悄修好）；**未闭合的方括号整段留在变量里**，交给校验器报。审查确认这是有意的"响亮失败"，不要改成静默修复。
4. **`AdminNormalizers` 是原地修改**（与 `AdminReferenceSyntax` 返回新树相反）。调用方**不能把用 `Map.of` / `List.of` 造出来的不可变集合传进来**（会抛 `UnsupportedOperationException`）。计划 4a 的 `AdminEngine` 调它之前必须保证节点来自 Jackson 解析（可变）。
5. **`AdminNormalizers` 返回的被改动 id 列表按"节点在入参列表里的顺序、去重"**，与 Dify 的"按修复器顺序"不同（计划的约定如此）。下游若依赖这个顺序（例如日志或错误列表），按图顺序理解。
6. **`AdminReferenceSyntax.orderedRefs` 用三键排序**（`nodeId`、`variable`、`projected`），所以 `${n.x}` 与 `${n.[x]}` 是**两条**引用（运行时前者是属性读取、后者是 OGNL 投影，确实不同）。下游若假设"(节点,变量) 唯一"，会拿到两条。
7. **`AdminNodeChecks` 的两处判定是"保留源码判定实质 + 补空值保护"**：Judge 的 `right == null || left.getValue() == null`（源码自身的疏忽，镜像判的仍是 `left` 的值但补了 `left == null` 保护），以及拼装文本里的重复子前缀（`insert(0, ...)` 的真实行为）。**逐字对齐是为了让用户在 admin 里看到同一句话**，不是 bug。
8. **`NODE_PARAM_KEYS` 是"处理器 `@JsonProperty` ∪ 样例实际出现"**：其中 `Parallel.error_strategy`、`Plugin.plugin_name`、`Script.retry_config`/`try_catch_config` 只有前端/样例佐证、不在那几类的 `NodeParam` 类里。**新增字段时必须同时更新这张表**，否则生成器产出的配置会被运行时静默忽略（任务 8–10 的片段自检断言正是为此）。
9. **`AdminNodeChecks` 在三处"admin 空指针、没有任何文案"的地方报的是镜像自拟的文案**（2026-12-23 收尾时定；任务 10 的审查发现一处，顺着 `paramOf` 的承诺把十类处理器逐个读完又扫出两处）：VariableHandle 缺 `type` → `[type] is missing`（admin 在 `VariableHandleExecuteProcessor:250` 空指针）；Judge 缺 `branches` → `[branches] is missing`（`:628-629`；**空数组仍放行**，admin 也不拦）；Iterator 整个 `node_param` 缺失、且按现有规则一条都没报时 → `[nodeParam] is null`（`:1126`；这句是复用 admin 在 Output / End 上的原句，已报出别的错误时不叠加）。admin 在这三处的真实表现是发布校验直接抛异常、发布失败，**所以消费者不要拿这三句去 admin 源码里对账**。`paramOf` 的承诺（十类无条件解引用 `NodeParam` 的类型，缺 `node_param` 都会报出错误）至此对十类全部成立；三处的"不崩边界"各有一条测试钉着（`type: ""`、`branches: []`、`iterator_type: null`），防止以后补过了头、变得比 admin 更严。
10. **运行时从"原始 `node_param` Map"读的键只有三个**（2026-12-23 逐个读过 `getNodeParam()` 的全部消费者）：`retry_config`（`AbstractExecuteProcessor:246`）与 `try_catch_config`（`:311`），只受 `retrySupportNodeTypeSet` / `tryCatchSupportNodeTypeSet` = {Script, API, Plugin, MCP} 约束；`short_memory`（`:404-418`），只对覆写了 `handleCurrentRound4SelfShortTermMemory` 的四类生效（AppComponent、Classifier、LLM、ParameterExtractor——这四类的 `NodeParam` 本来就声明了它）。所以其余九类节点上写 `short_memory` 是无效配置，允许键表把它报为未知键是**对的**（收尾复审实测：Script / API / Plugin / MCP / Iterator / Parallel / Judge / VariableHandle / VariableAssign 九类都如此）。两点结论：
    - **MCP 的 `NodeParam` 只声明三个身份字段，但 `retry_config` / `try_catch_config` 在 MCP 上真实生效**，已补进 `NODE_PARAM_KEYS`；
    - 反过来，`LLM` 的 `NodeParam` 声明了这两个键，但 LLM 不在两个支持集里，**运行时会忽略它们**。镜像按声明放行（admin 的发布校验也不拦），所以"能过校验"不等于"重试会生效"。提醒模型重试或失败分支时，判据是 `AdminNodeTypes.supportsTryCatch()`——两个支持集的成员相同，它同时也是"是否支持重试"的判据。
11. **镜像与 admin 的几处已知差异，都不改**：(a) 非字符串标量一律按"缺失"处理，而 Jackson 会做标量强制（实测 `iterator_type: 5` → `"5"`，admin 的检查不报错）——方向是更严，只影响无意义的取值；(b) VariableHandle 的 `type` 是三个合法值之外的字符串（含空串）时，admin 的发布校验不拦、运行时也不产出任何输出，镜像同样放行（保留源码判定）；要拦这种取值由消费者自己做；(c) `iterator_type` 显式为 `null` 时 Jackson 仍保留字段默认值 `byArray`（用 admin 自己的 `JsonUtils` 实测），admin 不崩，镜像也按 `byArray` 处理。
12. **留给计划 4a 决定的开放项——数组里的非对象元素与类型写错的容器**（用户 2026-12-23 确认：不在本计划改，**但 4a 开工必须先处理**）。`AdminNodeChecks.asList`、`AdminBranchHandles:350-353`、`AdminOutputDeclarations:237-240` 都是**静默跳过**非对象元素，而 admin 那边必败——用 admin 自己的 `JsonUtils` 实测：字符串元素在反序列化时抛 `IllegalArgumentException`，`null` 元素能反序列化、随后在 `checkInputParams` 之类的地方空指针。也就是说 `{"input_params": ["abc"]}` 或 `{"branches": [null]}` 能过镜像、过不了 admin。**容器本身类型写错的属于同一类**（收尾复审实测：Judge 的 `branches: "x"` 在 admin 那边抛 `MismatchedInputException`，镜像放行；其余类型靠各自的必填规则仍会拒绝）。这涉及校验器的契约（报一条错误、像 `AdminReferenceSyntax` 那样响亮失败、还是放进结构预检），而且三个规则类行为一致、应当在一处统一设计，所以不在镜像里零敲碎打。目前只有真实引擎那一层兜得住（`EngineValidator`：解析失败报"配置无法解析成 admin 的工作流配置"，空指针记为 `engineCrashed`）。已写进计划 4a 文档的开头和任务 7。**已定（2026-12-23，用户在三个方案里选定）：放进计划 4a 的结构校验、集中一处**——`WorkflowEngine.shapeProblems`，`StructureValidator.validate` 的第 0 步；三个规则类保持不动。设计与文案格式见计划 4a 文首。
13. **本计划 Javadoc 里的 admin 行号对的是用户当前的工作区，不是某个提交。** 用户在 `ClassifierExecuteProcessor.java` 里还有未提交的改动（多出 9 行，都在执行路径上，不碰 `checkNodeParam`），所以镜像写的 `:538-575` 在工作区里是对的，在 `HEAD` 上那一段是 `:529-566`。其余被引用的处理器文件没有未提交改动。用户提交或撤销那处改动后，这条行号需要跟着核对。

## 测试辅助：`AdminSnapshots`（任务 1 建立，全程复用）

`generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin/AdminSnapshots.java`：
- `static final List<Long> COMPLETE = List.of(10020L, 10005L, 10026L, 10018L, 10024L, 10021L, 10025L, 10014L, 10016L, 10027L, 10007L, 10015L, 10011L)`——13 份完整、可运行的样例（LLM、Script、Retrieval、Judge、Classifier、Iterator、Parallel、VariableHandle、VariableAssign、ParameterExtractor、MCP、API、Plugin 各一）。
- `static Map<String, Object> load(long versionId)`：读 `docs/admin-db-snapshot/application_version/<id>.json`，返回 `{"nodes": [...], "edges": [...]}`（内部形状）。转换规则：`config.input_params` / `config.output_params` / `config.node_param` 原样进 `data`；`name` → `data.title`；`desc` = `""`、`selected` = `false`；`parent_id` → `parentId`；容器的 `node_param.block.nodes` 平铺进 `nodes`（`parentId` = 容器 id）、`block.edges` 平铺进 `edges`，并从容器 `node_param` 里去掉 `block`。
- `static List<Map<String, Object>> nodes(Map<String, Object> graph)`、`static List<Map<String, Object>> edges(Map<String, Object> graph)`、`static Map<String, Object> node(Map<String, Object> graph, String nodeId)`、`static Map<String, Object> node(long versionId, String nodeId)`：取节点/边的辅助方法（找不到节点抛 `IllegalArgumentException`）。
- `static <T> T deepCopy(Object value)`：经 Jackson 往返的深拷贝。

---

### Task 1: 词表、模型选择与样例辅助

- **计划内部矛盾（2026-12-23 实测）**：9 条角色断言里 `toolNode` 要求 `MCP` 在 `Plugin` 之前，而 `supportsTryCatch` 要求 `Plugin` 在 `MCP` 之前 —— 同一枚举的声明顺序无法同时满足（已用偏序图找到环 `Plugin < MCP < Plugin`）。本任务以设计文档 §9.1「工具节点 = MCP、Plugin」的角色成员为准，`toolNode` 的**投影次序**取 `[Plugin, MCP]`；另一处保持设计文档 §9.4 的 `[Script, API, Plugin, MCP]`。`toolNode()` 的**成员判定**仍是 `{MCP, Plugin}`，只有顺序敏感的投影不同。另外计划那段 Interfaces 的常量顺序本身也满足不了它自己的 3 条断言（`declaresOwnOutputs`、`toolNode`、`producesNoOutputs`），实现时按断言反推的分组顺序排列。
**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin/AdminNodeTypes.java`
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/ModelSelection.java`
- Create: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin/AdminSnapshots.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin/AdminNodeTypesTest.java`、`AdminSnapshotsTest.java`

**Interfaces:**
- Produces:
  - `public enum AdminNodeTypes`，常量顺序与 admin `NodeTypeEnum` 一致：`START("Start"), INPUT("Input"), OUTPUT("Output"), END("End"), LLM("LLM"), RETRIEVAL("Retrieval"), SCRIPT("Script"), JUDGE("Judge"), CLASSIFIER("Classifier"), ITERATOR("Iterator"), ITERATOR_START("IteratorStart"), ITERATOR_END("IteratorEnd"), PARALLEL("Parallel"), PARALLEL_START("ParallelStart"), PARALLEL_END("ParallelEnd"), VARIABLE_ASSIGN("VariableAssign"), VARIABLE_HANDLE("VariableHandle"), API("API"), PLUGIN("Plugin"), MCP("MCP"), PARAMETER_EXTRACTOR("ParameterExtractor"), APP_COMPONENT("AppComponent")`。
  - 方法：`String code()`；`static Optional<AdminNodeTypes> fromCode(String code)`；`boolean plannerSelectable()`；`boolean generatorOwnedMarker()`；`boolean container()`；`String startMarker()` / `String endMarker()`（容器的起始/结束标记类型码，非容器抛 `IllegalStateException`）；`boolean terminal()`；`boolean usesSelectedModel()`；`boolean declaresOwnOutputs()`；`boolean toolNode()`；`boolean branchNode()`；`boolean supportsTryCatch()`；`boolean producesNoOutputs()`；`static List<String> plannerVocabulary()`（18 个可选类型码，按枚举顺序）。
  - `public record ModelSelection(String provider, String modelId, String mode)`。
- Consumes: 无。

- [ ] **Step 1: 写失败的测试**

```java
class AdminNodeTypesTest {
    @Test void rolesMatchTheDesignSheet() {
        assertEquals(List.of("Start", "Input", "Output", "End", "LLM", "Retrieval", "Script", "Judge", "Classifier", "Iterator", "Parallel",
                "VariableAssign", "VariableHandle", "API", "Plugin", "MCP", "ParameterExtractor", "AppComponent"), AdminNodeTypes.plannerVocabulary());
        assertEquals(List.of("IteratorStart", "IteratorEnd", "ParallelStart", "ParallelEnd"), codes(AdminNodeTypes::generatorOwnedMarker));
        assertEquals(List.of("Iterator", "Parallel"), codes(AdminNodeTypes::container));
        assertEquals(List.of("End", "IteratorEnd", "ParallelEnd"), codes(AdminNodeTypes::terminal));
        assertEquals(List.of("LLM", "Classifier", "ParameterExtractor"), codes(AdminNodeTypes::usesSelectedModel));
        assertEquals(List.of("Script", "ParameterExtractor", "VariableHandle"), codes(AdminNodeTypes::declaresOwnOutputs));
        // 实测：这条与下面的 supportsTryCatch 断言在同一声明顺序下不可兼得（MCP 与 Plugin 的相对次序要求相反），
        // 见类 Javadoc 的说明；这里以设计文档 §9.1「工具节点 = MCP、Plugin」的角色为准，次序交给枚举顺序决定。
        assertEquals(List.of("Plugin", "MCP"), codes(AdminNodeTypes::toolNode));
        assertEquals(List.of("Judge", "Classifier"), codes(AdminNodeTypes::branchNode));
        assertEquals(List.of("Script", "API", "Plugin", "MCP"), codes(AdminNodeTypes::supportsTryCatch));
        assertEquals(List.of("Judge", "VariableAssign", "Output", "End", "IteratorStart", "IteratorEnd", "ParallelStart", "ParallelEnd"),
                codes(AdminNodeTypes::producesNoOutputs));
    }
    @Test void containersKnowTheirMarkers() {
        assertEquals("IteratorStart", AdminNodeTypes.ITERATOR.startMarker()); assertEquals("IteratorEnd", AdminNodeTypes.ITERATOR.endMarker());
        assertEquals("ParallelStart", AdminNodeTypes.PARALLEL.startMarker()); assertEquals("ParallelEnd", AdminNodeTypes.PARALLEL.endMarker());
        assertThrows(IllegalStateException.class, () -> AdminNodeTypes.LLM.startMarker());
    }
    @Test void codesRoundTrip() {
        for (AdminNodeTypes t : AdminNodeTypes.values()) assertEquals(t, AdminNodeTypes.fromCode(t.code()).orElseThrow());
        assertTrue(AdminNodeTypes.fromCode("AppCustom").isEmpty()); assertTrue(AdminNodeTypes.fromCode("llm").isEmpty());   // 大小写敏感；无处理器的不收
    }
    private static List<String> codes(Predicate<AdminNodeTypes> p) { return Arrays.stream(AdminNodeTypes.values()).filter(p).map(AdminNodeTypes::code).toList(); }
}
```
```java
class AdminSnapshotsTest {
    @Test void completeSnapshotsLoadIntoThePipelineShape() {
        for (long id : AdminSnapshots.COMPLETE) {
            Map<String, Object> g = AdminSnapshots.load(id);
            List<Map<String, Object>> nodes = AdminSnapshots.nodes(g);
            assertFalse(nodes.isEmpty(), "snapshot " + id);
            for (Map<String, Object> n : nodes) {
                assertNotNull(n.get("id"), "snapshot " + id); assertEquals("custom", n.get("type"));
                assertNotNull(n.get("position"), "snapshot " + id);
                @SuppressWarnings("unchecked") Map<String, Object> data = (Map<String, Object>) n.get("data");
                assertTrue(AdminNodeTypes.fromCode((String) data.get("type")).isPresent(), "snapshot " + id + " node " + n.get("id"));
                assertTrue(data.containsKey("input_params") && data.containsKey("output_params") && data.containsKey("node_param"), "snapshot " + id);
                assertFalse(((Map<?, ?>) data.get("node_param")).containsKey("block"), "snapshot " + id + " node " + n.get("id"));
            }
        }
    }
    @Test void containerChildrenAreFlattenedWithParentId() {
        Map<String, Object> g = AdminSnapshots.load(10021L);
        Map<String, Object> iterator = AdminSnapshots.node(g, "Iterator_NTHb"), child = AdminSnapshots.node(g, "VariableHandle_crKi");
        assertEquals("Iterator_NTHb", child.get("parentId")); assertNull(iterator.get("parentId"));
        assertEquals(5, AdminSnapshots.nodes(g).size());                                     // Start、Iterator、IteratorStart、IteratorEnd、VariableHandle
        assertEquals(4, AdminSnapshots.edges(g).size());                                     // 顶层 2 条 + 容器内 2 条
    }
    @Test void edgesKeepAdminHandles() {
        Map<String, Object> g = AdminSnapshots.load(10018L);
        assertEquals(List.of("Start_Nt8l|Start_Nt8l|Judge_zMrH", "Judge_zMrH|Judge_zMrH_default|VariableAssign_9JK8",
                "Judge_zMrH|Judge_zMrH_qZWF|VariableAssign_jpmH", "VariableAssign_jpmH|VariableAssign_jpmH|End_OF58",
                "VariableAssign_9JK8|VariableAssign_9JK8|End_OF58"),
                AdminSnapshots.edges(g).stream().map(e -> e.get("source") + "|" + e.get("sourceHandle") + "|" + e.get("target")).toList());
    }
}
```
- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='AdminNodeTypesTest,AdminSnapshotsTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败（类不存在）。

- [ ] **Step 3: 实现**

按 Interfaces 实现；角色判定来自设计文档 §9.1。`AdminSnapshots.load` 用 Jackson 把样例读成 `Map`，逐节点转换；容器的 `block` 展开后从 `node_param` 中移除。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。Expected: 全过。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/ModelSelection.java generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin
git commit -m "feat(admin): add node-type vocabulary, model selection and snapshot test helper"
```

---

### Task 2: 节点 id 方案

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin/AdminIdScheme.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin/AdminIdSchemeTest.java`

**Interfaces:**
- Produces: `public final class AdminIdScheme`
  - `static boolean isValid(String id, String nodeType)`：`nodeType + "_" + 4 位字母数字`。
  - `static String suffixFor(String oldId)`：`CRC32(oldId 的 UTF-8 字节)` 视为无符号 32 位整数，转 36 进制（`0-9a-z`），左补零到 7 位，取前 4 位。
  - `static String sanitize(String oldId, String nodeType, Set<String> used)`：已合法且不在 `used` 里则原样保留；否则 `nodeType + "_" + 后缀`，后缀与 `used` 冲突时依次对 `oldId + "#" + n`（n = 1, 2, …）重算；结果加入 `used` 并返回。
- Consumes: 无。

- [ ] **Step 1: 写失败的测试**

```java
class AdminIdSchemeTest {
    @Test void plannerIdsBecomeTypePrefixedLowercaseIds() {
        assertEquals("Start_115t", AdminIdScheme.sanitize("node1", "Start", new HashSet<>()));
        assertEquals("LLM_080o", AdminIdScheme.sanitize("node2", "LLM", new HashSet<>()));
        assertEquals("Retrieval_0txk", AdminIdScheme.sanitize("node3", "Retrieval", new HashSet<>()));
        assertEquals("Judge_1w4g", AdminIdScheme.sanitize("node4", "Judge", new HashSet<>()));
        assertEquals("Iterator_107n", AdminIdScheme.sanitize("node5", "Iterator", new HashSet<>()));
        assertEquals("End_07n5", AdminIdScheme.sanitize("node6", "End", new HashSet<>()));
        assertEquals("Script_1kvj", AdminIdScheme.sanitize("n-1", "Script", new HashSet<>()));
        assertEquals("MCP_1qa3", AdminIdScheme.sanitize("节点", "MCP", new HashSet<>()));
    }
    @Test void alreadyValidIdsAreKept() {
        assertEquals("LLM_9V8G", AdminIdScheme.sanitize("LLM_9V8G", "LLM", new HashSet<>()));
        assertEquals("Start_Rzdf", AdminIdScheme.sanitize("Start_Rzdf", "Start", new HashSet<>()));
    }
    @Test void idMustMatchItsOwnTypePrefix() {
        assertTrue(AdminIdScheme.isValid("End_OJNP", "End")); assertFalse(AdminIdScheme.isValid("End_OJNP", "LLM"));
        assertFalse(AdminIdScheme.isValid("LLM_9V8", "LLM")); assertFalse(AdminIdScheme.isValid("LLM_9V8GG", "LLM"));
        assertFalse(AdminIdScheme.isValid("LLM_9V8_", "LLM")); assertFalse(AdminIdScheme.isValid("node1", "LLM")); assertFalse(AdminIdScheme.isValid("", "LLM"));
    }
    @Test void wrongTypePrefixIsRenamed() {
        assertEquals("Judge_0o9x", AdminIdScheme.sanitize("LLM_ab12", "Judge", new HashSet<>()));        // = "Judge_" + suffixFor("LLM_ab12")
    }
    @Test void collisionIsResolvedByRehashing() {
        Set<String> used = new HashSet<>();
        String a = AdminIdScheme.sanitize("node2", "LLM", used), b = AdminIdScheme.sanitize("node17", "LLM", used);
        assertEquals("LLM_080o", a); assertEquals("LLM_16oc", b); assertEquals(Set.of("LLM_080o", "LLM_16oc"), used);
    }
    @Test void takenValidIdIsNeverReused() {
        Set<String> used = new HashSet<>(Set.of("LLM_080o"));
        assertEquals("LLM_06jl", AdminIdScheme.sanitize("node2", "LLM", used));                        // node2#1 重哈希
    }
}
```
- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='AdminIdSchemeTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

`CRC32` 用 `java.util.zip.CRC32`。`isValid`：`id` 等于 `nodeType + "_" + 恰好 4 个 `[A-Za-z0-9]`（大小写都接受，手工绘制的样例是大小写混合的）。`sanitize` 先 `Objects.requireNonNull(oldId)`（Planner 契约已保证 id 非空）；`used` 里已有相同的合法结果时也要重哈希，保证绝不复用一个已占用的 id。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin
git commit -m "feat(admin): add the type-prefixed node id scheme"
```

---

### Task 3: 变量引用语法

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin/AdminReferenceSyntax.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin/AdminReferenceSyntaxTest.java`

**Interfaces:**
- Produces: `public final class AdminReferenceSyntax`
  - `record Ref(String nodeId, String variable, boolean projected)`（`projected` = 变量以 `[…]` 投影形式出现，如 `${Child.[output]}`；`variable` 存去掉方括号后的名字）。
  - `static final Pattern EXPRESSION = Pattern.compile("\\$\\{([^}]*)\\}")`（admin `VAR_EXPR_PATTERN`）。
  - `static Optional<Ref> parse(String expression)`：根 = 到第一个 `.` 或 `[` 之前；`variable` = 根之后的整段（去掉紧随根的 `[…]` 的方括号并置 `projected = true`）；无键（`${node}`）、变量为空、根为空 → `empty`。
  - `static void collect(Object value, Set<Ref> out)`：递归；字符串里每个 `${…}` 都收割；`value_from == "refer"` 且 `value` 是不含 `${` 的非空字符串时，把 `value` 整体当表达式收割。
  - `static List<Ref> orderedRefs(List<Map<String, Object>> nodes)`：收割各节点 `data` 里的引用，去重后按 `nodeId`、`variable` 排序（对应 Dify `_ordered_refs`）。
  - `static Object rewriteVariable(Object value, String nodeId, String oldVariable, String newVariable)`：根与变量都**完全相等**时改写（投影形式保留方括号）；不改带更深路径的引用（`a.b.c` 与 `oldVariable = "a"` 不匹配），与 Dify 一致。
  - `static Object rewriteId(Object value, String oldId, String newId)`：只换根。
  - `static boolean alwaysResolved(String nodeId)`：`"sys"`。
- Consumes: 无。

- [ ] **Step 1: 写失败的测试**

```java
class AdminReferenceSyntaxTest {
    private static Set<AdminReferenceSyntax.Ref> refs(Object value) { Set<AdminReferenceSyntax.Ref> out = new LinkedHashSet<>(); AdminReferenceSyntax.collect(value, out); return out; }
    private static AdminReferenceSyntax.Ref ref(String n, String v) { return new AdminReferenceSyntax.Ref(n, v, false); }

    @Test void parsesRootVariableAndProjection() {
        assertEquals(Optional.of(ref("Start_Rzdf", "city")), AdminReferenceSyntax.parse("Start_Rzdf.city"));
        assertEquals(Optional.of(new AdminReferenceSyntax.Ref("LLM_9V8G", "output", true)), AdminReferenceSyntax.parse("LLM_9V8G.[output]"));
        assertEquals(Optional.of(new AdminReferenceSyntax.Ref("API_DQrL", "content.title", false)), AdminReferenceSyntax.parse("API_DQrL.content.title"));  // 变量 = 根之后的整段
        assertEquals(Optional.empty(), AdminReferenceSyntax.parse("node")); assertEquals(Optional.empty(), AdminReferenceSyntax.parse(""));
        assertEquals(Optional.empty(), AdminReferenceSyntax.parse(".x")); assertEquals(Optional.empty(), AdminReferenceSyntax.parse("a."));
    }
    @Test void collectsPlaceholdersFromEveryString() {
        Map<String, Object> data = Map.of("prompt_content", "我想去 ${Start_x.city} 出玩，${sys.query}", "node_param", List.of(Map.of("value", "${conversation.destination}")));
        assertEquals(Set.of(ref("Start_x", "city"), ref("sys", "query"), ref("conversation", "destination")), refs(data));
    }
    @Test void collectsBareReferValuesOnly() {
        assertEquals(Set.of(ref("Start_x", "param1")), refs(Map.of("value_from", "refer", "value", "Start_x.param1")));
        assertTrue(refs(Map.of("value_from", "input", "value", "Start_x.param1")).isEmpty());       // 字面量不是引用
        assertEquals(Set.of(ref("Start_x", "param1")), refs(Map.of("value_from", "input", "value", "${Start_x.param1}")));  // 但字符串里的 ${} 一律收割
    }
    @Test void ignoresMalformedExpressions() {
        assertTrue(refs("${}").isEmpty()); assertTrue(refs("${node}").isEmpty()); assertTrue(refs("价格是 $100 {x}").isEmpty());
        assertEquals(Set.of(ref("a", "b")), refs("}${a.b}"));                                        // 部分匹配照样收
    }
    @Test void rewritesOnlyExactMatches() {
        assertEquals("${LLM_x.result}", AdminReferenceSyntax.rewriteVariable("${LLM_x.output}", "LLM_x", "output", "result"));
        assertEquals("${LLM_x.[result]}", AdminReferenceSyntax.rewriteVariable("${LLM_x.[output]}", "LLM_x", "output", "result"));
        assertEquals("${LLM_x.output.title}", AdminReferenceSyntax.rewriteVariable("${LLM_x.output.title}", "LLM_x", "output", "result"));
        assertEquals("Start_x.city", AdminReferenceSyntax.rewriteVariable(Map.of("value_from", "refer", "value", "Start_x.output"), "Start_x", "output", "city").get("value"));
        assertEquals("${LLM_y.output}", AdminReferenceSyntax.rewriteVariable("${LLM_y.output}", "LLM_x", "output", "result"));
    }
    @Test void rewritesTheRootEverywhere() {
        Object out = AdminReferenceSyntax.rewriteId(Map.of("prompt_content", "${node2.output} / ${node2.[output]} / ${node3.text}",
                "node_param", Map.of("value_from", "refer", "value", "node2.output")), "node2", "LLM_080o");
        assertEquals("${LLM_080o.output} / ${LLM_080o.[output]} / ${node3.text}", ((Map<?, ?>) out).get("prompt_content"));
        assertEquals("LLM_080o.output", ((Map<?, ?>) ((Map<?, ?>) out).get("node_param")).get("value"));
    }
    @Test void orderedRefsAreSortedAndUnique() {
        List<Map<String, Object>> nodes = List.of(
                node("n2", "text ${n1.b} ${n1.a}"), node("n1", "${n2.z} ${n1.a} ${sys.query}"));
        assertEquals(List.of(ref("n1", "a"), ref("n1", "b"), ref("n2", "z"), ref("sys", "query")), AdminReferenceSyntax.orderedRefs(nodes));
    }
    @Test void sysIsAlwaysResolved() { assertTrue(AdminReferenceSyntax.alwaysResolved("sys")); assertFalse(AdminReferenceSyntax.alwaysResolved("conversation")); }
    private static Map<String, Object> node(String id, String text) { return Map.of("id", id, "data", Map.of("type", "LLM", "prompt_content", text)); }
}
```
说明：`parse` 的 `variable` 取根之后的**整段**（`API_DQrL.content.title` → `content.title`；与 Dify 把点号后的整段交给 `_declares_variable` 判断根一致）；根后紧跟 `[…]` 时 `projected = true`、`variable` 为方括号里的内容（`LLM_9V8G.[output]` → `output`）。`rewritesTheRootEverywhere` 里根为 `node2` 的引用都要换，`node3` 不动。

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='AdminReferenceSyntaxTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

按 Interfaces。改写方法返回新的 JSON 树（不修改入参；列表与映射都复制）。收割与改写都走同一个表达式解析，避免两处正则不一致。`orderedRefs` 的排序：先 `nodeId`（`String.compareTo`），再 `variable`。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin
git commit -m "feat(admin): add the ${...} reference syntax (collect, rewrite, ordering)"
```

---

### Task 4: 输出声明表

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin/AdminOutputDeclarations.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin/AdminOutputDeclarationsTest.java`

**Interfaces:**
- Produces: `public final class AdminOutputDeclarations`
  - `static boolean declares(Map<String, Object> node, String variable)`（节点为内部形状；`variable` 可带点，只看第一个 `.` 之前的根）
  - `static String aliasedOutput(Map<String, Object> node, String variable)`（LLM 的 `text` / `result` / `output_text` → `output`；其余 `null`）
  - `static String soleDeclaredVariable(Map<String, Object> node)`（LLM → `output`；Retrieval → `chunk_list`；MCP → `output`；VariableHandle 且 `type == "template"` → `output`；其余 `null`）
- Consumes: 无。

- [ ] **Step 1: 写失败的测试**

```java
class AdminOutputDeclarationsTest {
    @Test void databaseSamplesDeclareWhatDownstreamActuallyReads() {
        assertTrue(d(node(10020L, "LLM_9V8G"), "output")); assertTrue(d(node(10020L, "LLM_9V8G"), "reasoning_content")); assertFalse(d(node(10020L, "LLM_9V8G"), "text"));
        assertTrue(d(node(10026L, "Retrieval_sjVQ"), "chunk_list")); assertTrue(d(node(10026L, "Retrieval_sjVQ"), "chunk_list.title")); assertFalse(d(node(10026L, "Retrieval_sjVQ"), "result"));
        assertTrue(d(node(10005L, "Script_Ylz6"), "output")); assertFalse(d(node(10005L, "Script_Ylz6"), "result"));
        assertTrue(d(node(10024L, "Classifier_wDI3"), "subject")); assertTrue(d(node(10024L, "Classifier_wDI3"), "thought")); assertFalse(d(node(10024L, "Classifier_wDI3"), "class_name"));
        assertTrue(d(node(10027L, "ParameterExtractor_PDbI"), "amount")); assertTrue(d(node(10027L, "ParameterExtractor_PDbI"), "_is_completed")); assertFalse(d(node(10027L, "ParameterExtractor_PDbI"), "nope"));
        assertTrue(d(node(10014L, "VariableHandle_SIIq"), "output")); assertTrue(d(node(10007L, "MCP_TnJt"), "output")); assertTrue(d(node(10015L, "API_DQrL"), "content"));
        assertTrue(d(node(10021L, "Iterator_NTHb"), "out")); assertTrue(d(node(10025L, "Parallel_VypS"), "out1"));
        assertTrue(d(node(10021L, "Iterator_NTHb"), "cities"));                                    // 容器入参：循环体内可见
        assertTrue(d(node(10021L, "Iterator_NTHb"), "index")); assertFalse(d(node(10021L, "Iterator_NTHb"), "item"));
        assertTrue(d(node(10025L, "Parallel_VypS"), "city")); assertTrue(d(node(10025L, "Parallel_VypS"), "index"));
        assertTrue(d(node(10020L, "Start_Rzdf"), "city")); assertFalse(d(node(10020L, "Start_Rzdf"), "town")); assertFalse(d(node(10020L, "Start_Rzdf"), "city.name"));
    }
    @Test void nodesWithoutUsableOutputsDeclareNothing() {
        for (String id : List.of("Judge_zMrH", "VariableAssign_9JK8")) assertFalse(d(node(10018L, id), "output"), id);
        assertFalse(d(node(10020L, "End_OJNP"), "result"));
    }
    @Test void variableHandleDependsOnItsMode() {
        assertTrue(d(variableHandle("json", "{\"json_params\":[{\"key\":\"summary\",\"value_from\":\"refer\"}]}"), "summary"));
        assertTrue(d(variableHandle("group", "{\"groups\":[{\"group_name\":\"merged\",\"variables\":[]}]}"), "merged"));
        assertFalse(d(variableHandle("group", "{\"groups\":[{\"group_name\":\"merged\",\"variables\":[]}]}"), "output"));
    }
    @Test void apiDependsOnItsOutputType() {
        assertTrue(d(api("primitive"), "output")); assertFalse(d(api("json"), "output"));
    }
    @Test void aliasesAndSoleOutputs() {
        Map<String, Object> llm = node(10020L, "LLM_9V8G");
        assertEquals("output", AdminOutputDeclarations.aliasedOutput(llm, "text")); assertEquals("output", AdminOutputDeclarations.aliasedOutput(llm, "result")); assertEquals("output", AdminOutputDeclarations.aliasedOutput(llm, "output_text"));
        assertNull(AdminOutputDeclarations.aliasedOutput(llm, "nope")); assertEquals("output", AdminOutputDeclarations.soleDeclaredVariable(llm));
        assertEquals("chunk_list", AdminOutputDeclarations.soleDeclaredVariable(node(10026L, "Retrieval_sjVQ")));
        assertEquals("output", AdminOutputDeclarations.soleDeclaredVariable(node(10007L, "MCP_TnJt")));
        assertEquals("output", AdminOutputDeclarations.soleDeclaredVariable(node(10014L, "VariableHandle_SIIq")));          // template 模式
        assertNull(AdminOutputDeclarations.soleDeclaredVariable(node(10005L, "Script_Ylz6")));                                   // 输出名承载自身契约，不猜
        assertNull(AdminOutputDeclarations.soleDeclaredVariable(node(10027L, "ParameterExtractor_PDbI")));
        assertNull(AdminOutputDeclarations.soleDeclaredVariable(node(10018L, "Judge_zMrH")));
        assertNull(AdminOutputDeclarations.aliasedOutput(node(10005L, "Script_Ylz6"), "text"));
    }
    // 辅助：node(versionId, nodeId) 从 AdminSnapshots 取节点；variableHandle / api 用 Jackson 解析 node_param 文本后包成内部形状节点
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='AdminOutputDeclarationsTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

逐条对应设计文档 §9.3 的表（来源：各处理器的输出构造，见核对文档 §5）：
- Start、Input：`output_params[].key`；带点的变量（`city.name`）判为未声明。
- LLM：`output`、`reasoning_content` 精确匹配；Classifier：`subject`、`thought`；Retrieval：根为 `chunk_list`；MCP：`output`。
- Script、Plugin、AppComponent：`output_params[].key`。
- Iterator、Parallel：`output_params[].key` ∪ `input_params[].key` ∪ `{index}` ∪（Iterator 的）`node_param.variable_parameters[].key`（容器入参与轮次在循环体内可见；引用收割不带"引用者是谁"，所以全部接受，与 Dify 对 iteration 的处理一致）。
- ParameterExtractor：`node_param.extract_params[].key` ∪ `{_is_completed, _reason}`。
- VariableHandle：`node_param.type` 为 `template` → 根为 `output`；`json` → `json_params[].key`；`group` → `groups[].group_name`。
- API：`node_param.output_type == "primitive"` → `output`；否则 `output_params[].key`。
- 其余类型一律 `false`。
- 别名表与唯一输出表严格按 Interfaces；别名的目标必须自身可声明（`declares(node, "output")`）才返回。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin
git commit -m "feat(admin): add the output declaration, alias and sole-output tables"
```

---

### Task 5: 分支 handle

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin/AdminBranchHandles.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin/AdminBranchHandlesTest.java`

**Interfaces:**
- Produces: `public final class AdminBranchHandles`
  - `static final String DEFAULT_KEY = "source"`；`static final String FAIL_KEY = "fail"`；`static final Set<String> DEFAULT_KEYS = Set.of("", "source")`。
  - `static List<String> declaredKeys(Map<String, Object> node)`：分支键空间里的声明键，普通节点返回空列表（对应 Dify `declared_branch_handles`）。Judge：非 default 分支的 `id` + （存在 `id == "default"` 的分支时）`"default"`；Classifier 同理按 `conditions`。设了 `try_catch_config.strategy == "failBranch"` 的节点再追加：分支类型节点追加 `"fail"`；普通节点为 `["source", "fail"]`。
  - `static Map<String, String> nameAliases(Map<String, Object> node, List<String> declaredKeys)`：规范化名称 → 声明键；一个名称对应多个键时丢弃（对应 Dify `_name_aliases`，别名集合逐字取自 `graph_normalizers.py:456-510`：ELSE 别名 → `default`；只有一个非 default 分支时 IF 别名 → 该分支；Classifier 的 `subject` → 分类 id；failBranch 的成功别名 → `source`、失败别名 → `fail`）。
  - `static boolean isPlainFailBranch(Map<String, Object> node)`（非分支类型且策略为 `failBranch`）。
  - `static String qualify(String sourceId, String key)`：`key ∈ DEFAULT_KEYS` → `sourceId`；否则 `sourceId + "_" + key`。
  - `static String normalizePlannerKey(String key, String sourceId)`：`key` 以 `sourceId + "_"` 开头时去掉该前缀，否则原样。
- Consumes: 无。

- [ ] **Step 1: 写失败的测试**

```java
class AdminBranchHandlesTest {
    @Test void judgeAndClassifierDeclareTheirBranchesPlusDefault() {
        assertEquals(List.of("qZWF", "default"), AdminBranchHandles.declaredKeys(node(10018L, "Judge_zMrH")));
        assertEquals(List.of("HDEY", "IYQ3", "default"), AdminBranchHandles.declaredKeys(node(10024L, "Classifier_wDI3")));
        assertTrue(AdminBranchHandles.declaredKeys(node(10020L, "LLM_9V8G")).isEmpty());
    }
    @Test void aliasesFollowTheUpstreamSets() {
        Map<String, String> judge = AdminBranchHandles.nameAliases(node(10018L, "Judge_zMrH"), List.of("qZWF", "default"));
        assertEquals("default", judge.get("else")); assertEquals("default", judge.get("otherwise")); assertEquals("qZWF", judge.get("if")); assertEquals("qZWF", judge.get("then"));
        assertEquals("HDEY", AdminBranchHandles.nameAliases(node(10024L, "Classifier_wDI3"), List.of("HDEY", "IYQ3", "default")).get("售前服务"));
    }
    @Test void failBranchAddsItsArm() {
        Map<String, Object> script = node(10005L, "Script_Ylz6");
        assertTrue(AdminBranchHandles.declaredKeys(script).isEmpty());
        data(script).put("node_param", Map.of("try_catch_config", Map.of("strategy", "failBranch")));
        assertEquals(List.of("source", "fail"), AdminBranchHandles.declaredKeys(script)); assertTrue(AdminBranchHandles.isPlainFailBranch(script));
        Map<String, String> aliases = AdminBranchHandles.nameAliases(script, List.of("source", "fail"));
        assertEquals("source", aliases.get("success")); assertEquals("fail", aliases.get("error"));
        assertEquals("fail", aliases.get("onerror"));    // 键是**规范化之后**的名字：Dify 的 _canon_name 去掉下划线，`on_error` -> `onerror`
        assertNull(aliases.get("timeout"));              // 不在上游的失败分支别名集里（那是 human-input 的 __timeout 别名）
        Map<String, Object> judge = node(10018L, "Judge_zMrH");
        data(judge).put("node_param", Map.of("branches", ((Map<String, Object>) data(judge).get("node_param")).get("branches"),
                "try_catch_config", Map.of("strategy", "failBranch")));
        assertEquals(List.of("qZWF", "default", "fail"), AdminBranchHandles.declaredKeys(judge)); assertFalse(AdminBranchHandles.isPlainFailBranch(judge));
    }
    @Test void qualifyingBuildsAdminHandles() {
        assertEquals("LLM_9V8G", AdminBranchHandles.qualify("LLM_9V8G", "source")); assertEquals("LLM_9V8G", AdminBranchHandles.qualify("LLM_9V8G", ""));
        assertEquals("Judge_zMrH_default", AdminBranchHandles.qualify("Judge_zMrH", "default")); assertEquals("Judge_zMrH_qZWF", AdminBranchHandles.qualify("Judge_zMrH", "qZWF"));
        assertEquals("Script_Ylz6_fail", AdminBranchHandles.qualify("Script_Ylz6", "fail"));
    }
    @Test void plannerKeysMayCarryTheNodeIdPrefix() {
        assertEquals("true", AdminBranchHandles.normalizePlannerKey("node4_true", "node4")); assertEquals("true", AdminBranchHandles.normalizePlannerKey("true", "node4"));
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='AdminBranchHandlesTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

按 Interfaces；别名集合逐字取自 Dify `graph_normalizers.py`（`_ELSE_ALIASES`、`_IF_ALIASES`、`_FAIL_BRANCH_SUCCESS_ALIASES`、`_FAIL_BRANCH_FAILURE_ALIASES`），名称规范化规则也照搬那里的 `_canon_name`（转小写、只保留字母数字）。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin
git commit -m "feat(admin): add branch handle keys, aliases and qualification"
```

---

### Task 6: 发布校验镜像

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin/AdminNodeChecks.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin/AdminNodeChecksTest.java`

**Interfaces:**
- Produces: `public final class AdminNodeChecks`
  - `static final Map<String, Set<String>> NODE_PARAM_KEYS`：每类节点 `node_param` 允许的顶层键（见下表）。
  - `static List<String> check(Map<String, Object> node, List<Map<String, Object>> edges)`：镜像 admin 各处理器 `checkNodeParam`；返回错误文案列表，空表示通过。
  - `static List<String> unknownNodeParamKeys(String nodeType, Map<String, Object> nodeParam)`：`nodeParam` 里不在允许集合内的顶层键（admin 运行时静默忽略未知键，生成器必须自己拦）。
- Consumes: `AdminNodeTypes`。
- `NODE_PARAM_KEYS`（来源：各处理器 `NodeParam` 类的 `@JsonProperty` 与数据库样例）：
  ```
  Start, Input: ∅
  LLM: model_config, prompt_content, retry_config, short_memory, sys_prompt_content, try_catch_config
  Retrieval: knowledge_base_ids, prompt_strategy, short_memory, similarity_threshold, top_k
  Script: retry_config, script_content, script_params, script_type, try_catch_config, type
  Judge: branches
  Classifier: conditions, instruction, mode_switch, model_config, short_memory
  Iterator: block, count_limit, iterator_type, terminations, variable_parameters
  Parallel: batch_size, block, concurrent_size, error_strategy
  VariableAssign: inputs
  VariableHandle: group_strategy, groups, json_params, template_content, type
  API: authorization, body, headers, method, output_type, params, retry_config, timeout, try_catch_config, url
  Plugin: plugin_id, plugin_name, retry_config, tool_id, tool_name, try_catch_config
  MCP: server_code, server_name, tool_name
  ParameterExtractor: extract_params, instruction, model_config, short_memory
  AppComponent: code, output_type, short_memory, stream_switch, type
  Output: output, stream_switch
  End: json_params, output_type, stream_switch, text_template
  IteratorStart, IteratorEnd, ParallelStart, ParallelEnd: ∅
  ```

- [ ] **Step 1: 写失败的测试**

```java
class AdminNodeChecksTest {
    @ParameterizedTest @MethodSource("completeSnapshots")
    void everyNodeOfEveryCompleteSamplePasses(long versionId) {
        Map<String, Object> g = AdminSnapshots.load(versionId);
        @SuppressWarnings("unchecked") List<Map<String, Object>> edges = (List<Map<String, Object>>) g.get("edges");
        for (Map<String, Object> n : AdminSnapshotsTest.nodes(g)) {
            assertTrue(AdminNodeChecks.check(n, edges).isEmpty(), () -> "snapshot " + versionId + " node " + n.get("id") + ": " + AdminNodeChecks.check(n, edges));
            @SuppressWarnings("unchecked") Map<String, Object> nodeParam = (Map<String, Object>) ((Map<String, Object>) n.get("data")).get("node_param");
            assertTrue(AdminNodeChecks.unknownNodeParamKeys((String) ((Map<String, Object>) n.get("data")).get("type"), nodeParam).isEmpty(),
                    () -> "snapshot " + versionId + " node " + n.get("id"));
        }
    }
    static Stream<Long> completeSnapshots() { return AdminSnapshots.COMPLETE.stream(); }

    // rejects(…)：加载样例 → 深拷贝目标节点 → 执行改动 → 断言：改之前无错误，改之后错误文本包含期望片段
    @Test void eachRuleRejectsWhatAdminRejects() {
        rejects(10020L, "LLM_9V8G", d -> param(d).remove("model_config"), "[modelConfig] is missing");
        rejects(10020L, "LLM_9V8G", d -> { param(d).put("prompt_content", ""); param(d).put("sys_prompt_content", ""); },
                "[User Prompt] and [System Prompt] are not empty at the same time");
        rejects(10020L, "LLM_9V8G", d -> param(d).put("prompt_content", ""), null);              // 系统提示词还在 → 仍然通过（null 表示"无错误"）
        rejects(10005L, "Script_Ylz6", d -> param(d).put("script_content", " "), "[Script] is empty");
        rejects(10005L, "Script_Ylz6", d -> input(d).get(0).put("value", null), "input param [input1] is empty or is illegal");
        rejects(10026L, "Retrieval_sjVQ", d -> input(d).get(0).put("value", null), "Input is empty");   // RetrievalExecuteProcessor:158-165 覆写了 checkInputParams，文案与基类不同
        rejects(10018L, "Judge_zMrH", d -> branch(d, "qZWF").put("conditions", List.of()), "No conditions selected;");
        rejects(10018L, "Judge_zMrH", d -> branch(d, "qZWF").put("id", "other"), "There are one or more conditional branches with no subsequent nodes;");
        rejects(10018L, "Judge_zMrH", d -> condition(branch(d, "qZWF"), 0).put("operator", ""), "Operator not selected;");
        rejects(10024L, "Classifier_wDI3", d -> param(d).put("conditions", List.of()), "[conditions] is missing;");
        rejects(10024L, "Classifier_wDI3", d -> ((List<Map<String, Object>>) param(d).get("conditions")).get(1).put("subject", ""), "[conditions.1.subject] is missing;");
        rejects(10024L, "Classifier_wDI3", d -> param(d).remove("model_config"), "[modelConfig] is missing");
        rejects(10027L, "ParameterExtractor_PDbI", d -> param(d).put("instruction", ""), "[instruction] is empty");
        rejects(10014L, "VariableHandle_SIIq", d -> param(d).put("template_content", ""), "Text content is empty");
        rejects(10014L, "VariableHandle_SIIq", d -> { param(d).put("type", "json"); param(d).put("json_params", List.of()); }, "No variables added");
        rejects(10014L, "VariableHandle_SIIq", d -> { param(d).put("type", "group"); param(d).put("groups", List.of()); }, "Group content is empty");
        rejects(10016L, "VariableAssign_HM3r", d -> param(d).put("inputs", List.of()), "No variables added");
        rejects(10016L, "VariableAssign_HM3r", d -> ((Map<String, Object>) ((List<?>) param(d).get("inputs")).get(0)).put("left",
                Map.of("key", "target", "value_from", "refer", "type", "String")), "[target] is empty");            // left 有 key 但没有 value
        rejects(10021L, "Iterator_NTHb", d -> data(d).put("input_params", List.of()), "input_params is required");
        rejects(10021L, "Iterator_NTHb", d -> { param(d).put("iterator_type", "byCount"); param(d).remove("count_limit"); }, "count_limit is required");
        rejects(10020L, "End_OJNP", d -> param(d).put("text_template", ""), "[output] is empty");
        rejects(10027L, "End_EOmR", d -> { param(d).put("output_type", "json"); param(d).put("json_params", List.of()); }, "[output] is empty");
    }
    @Test void judgeDefaultBranchWithoutEdgeIsRejected() {
        Map<String, Object> g = AdminSnapshots.load(10018L);
        List<Map<String, Object>> edges = new ArrayList<>(AdminSnapshots.edges(g));
        edges.removeIf(e -> "Judge_zMrH_default".equals(e.get("sourceHandle")));
        String text = String.join("\n", AdminNodeChecks.check(AdminSnapshots.node(g, "Judge_zMrH"), edges));
        assertTrue(text.contains("[default] The conditional branch does not have a subsequent node;"), text);
    }
    @Test void inputStartAndMarkersOnlyHaveTheBaseCheck() {
        for (long id : AdminSnapshots.COMPLETE)
            for (Map<String, Object> n : AdminSnapshots.nodes(AdminSnapshots.load(id))) {
                String type = (String) ((Map<String, Object>) n.get("data")).get("type");
                if (List.of("Start", "IteratorStart", "IteratorEnd", "ParallelStart", "ParallelEnd").contains(type))
                    assertTrue(AdminNodeChecks.check(n, List.of()).isEmpty(), "snapshot " + id + " " + n.get("id"));
            }
    }
    @Test void unknownNodeParamKeysAreReported() {
        assertEquals(List.of("prompt_template"), AdminNodeChecks.unknownNodeParamKeys("LLM", Map.of("prompt_template", "x", "prompt_content", "y")));
        assertTrue(AdminNodeChecks.unknownNodeParamKeys("Start", Map.of()).isEmpty());
    }
    // rule(…)：加载样例 → 深拷贝目标节点 → 执行改动 → 断言 check 返回的拼接文本包含期望片段（并且改之前为空）
}
```
说明：
- 辅助方法（测试类内）：`param(data)` = `data.node_param`；`input(data)` = `data.input_params`；`branch(data, id)` = `node_param.branches` 里 `id` 相同的那一项；`condition(branch, i)` = `branch.conditions.get(i)`；`data(node)` = `node.data`。`rejects(…, null)` 表示改动后**不应**有错误。
- Judge / Classifier 的出边检查依赖边：`rejects` 必须把样例的边一并传入 `check`。
- VariableAssign 的无左值文案是 `"[${left.key}] is empty"`（admin 源码如此）；样例的 `left` 没有 `key`，所以用例自己放一个带 `key` 的 `left`，期望 `"[target] is empty"`。

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='AdminNodeChecksTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- **计划与源码冲突（2026-12-23 实测）**：`RetrievalExecuteProcessor` 在 `:158-165` **覆写了** `checkInputParams`，它的输入错误文案是 `Input is empty`（且 `input_params` 为空时也报），**不是**基类的 `input param [<key>] is empty or is illegal`。计划原来那条断言已按源码改正；设计文档 §9.7 对此只写了"input_params 的 value 非空"，所以以源码为准。

- [ ] **Step 3: 实现**

逐类镜像下列方法的判定与文案（逐字）：基类 `AbstractExecuteProcessor#checkInputParams`（:867-884）与 `checkNodeParam`（:854-860）；`LLMExecuteProcessor#checkNodeParam`（:360-373）；`ScriptExecuteProcessor`（:241-258）；`RetrievalExecuteProcessor`（:175-190）；`JudgeExecuteProcessor`（:620-717）；`ClassifierExecuteProcessor`（:538-575）；`IteratorExecuteProcessor`（:1117-1139）；`ParallelExecuteProcessor`（:581-589）；`VariableHandleExecuteProcessor`（:247-265）；`VariableAssignExecuteProcessor`（:164-181）；`ParameterExtractorExecuteProcessor`（:298-312）；`MCPExecuteProcessor`（:156-167）；`APIExecuteProcessor`（:457-489）；`PluginExecuteProcessor`（:113-126）；`AppComponentExecuteProcessor`（:321-330）；`OutputExecuteProcessor`（:235-248）；`EndExecuteProcessor`（:250-269）。Start、Input 与四个容器标记节点只有基类检查（恒通过）。
Judge 的出边匹配用最终 handle：`source + "_" + 分支 id` 与 `source + "_default"`。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin
git commit -m "feat(admin): mirror admin's per-node publish checks and allowed node_param keys"
```

---

### Task 7: 共享修复集

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin/AdminNormalizers.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin/AdminNormalizersTest.java`

**Interfaces:**
- Produces: `public final class AdminNormalizers`
  - `static List<String> healNodesForPreflight(List<Map<String, Object>> nodes, ModelSelection selection)`：依次跑三个修复，返回被改动过的节点 id（按首次出现的顺序，去重，对应 Dify `heal_nodes_for_preflight` 的返回约定）；`selection` 可为 `null`（不盖模型）。
  - `static boolean normalizeValueFrom(Map<String, Object> node)`；`static boolean normalizeClassifierDefaultFirst(Map<String, Object> node)`；`static boolean stampSelectedModel(Map<String, Object> node, ModelSelection selection)`。都原地修改，返回是否改动。
- Consumes: `ModelSelection`、`AdminNodeTypes`。

- [ ] **Step 1: 写失败的测试**

```java
class AdminNormalizersTest {
    private static final ModelSelection GLM = new ModelSelection("9ec8c04a", "GLM-5.3-Flash", "chat");

    @ParameterizedTest @MethodSource("completeSnapshots")
    void healsAreNoOpsOnEveryCompleteSample(long versionId) {
        Map<String, Object> g = AdminSnapshots.load(versionId);
        @SuppressWarnings("unchecked") List<Map<String, Object>> nodes = (List<Map<String, Object>>) g.get("nodes");
        Map<String, Object> before = deepCopy(g);
        assertTrue(AdminNormalizers.healNodesForPreflight(nodes, GLM).isEmpty(), () -> "snapshot " + versionId);
        assertEquals(before, g);
    }
    static Stream<Long> completeSnapshots() { return AdminSnapshots.COMPLETE.stream(); }

    @Test void valueFromFollowsTheShapeOfTheValue() {
        Map<String, Object> node = llmWithInputParams(List.of(
                param("a", null, "${Start_x.city}"), param("b", null, "literal words"), param("c", null, "Start_x.city"), param("d", "input", "${Start_x.city}"), param("e", null, 42)));
        assertTrue(AdminNormalizers.normalizeValueFrom(node));
        Map<String, String> valueFrom = valueFromByKey(node);
        assertEquals("refer", valueFrom.get("a")); assertEquals("input", valueFrom.get("b")); assertEquals("refer", valueFrom.get("c"));
        assertEquals("input", valueFrom.get("d")); assertEquals("input", valueFrom.get("e"));
        assertFalse(AdminNormalizers.normalizeValueFrom(node));                     // 幂等
    }
    @Test void jsonParamsAreNormalizedToo() {
        Map<String, Object> node = endNodeWithJsonParams(List.of(param("out", null, "${LLM_x.output}")));
        assertTrue(AdminNormalizers.normalizeValueFrom(node));
        assertEquals("refer", ((Map<String, Object>) inputParams(node).get(0)).get("value_from"));
    }
    @Test void classifierDefaultMovesToTheFront() {
        Map<String, Object> node = node(10024L, "Classifier_wDI3");
        List<Map<String, Object>> conditions = conditions(node);
        conditions.add(0, conditions.remove(2));                                      // 把 IYQ3 挪到最前 → default 在第 2 位
        assertTrue(AdminNormalizers.normalizeClassifierDefaultFirst(node));
        assertEquals(List.of("default", "IYQ3", "HDEY"), conditions.stream().map(c -> c.get("id")).toList());
        assertFalse(AdminNormalizers.normalizeClassifierDefaultFirst(node));
    }
    @Test void classifierWithoutDefaultIsLeftAlone() {
        Map<String, Object> node = node(10024L, "Classifier_wDI3");
        conditions(node).remove(0);
        assertFalse(AdminNormalizers.normalizeClassifierDefaultFirst(node)); assertEquals(2, conditions(node).size());
    }
    @Test void selectedModelIsStampedOntoModelNodes() {
        Map<String, Object> node = node(10020L, "LLM_9V8G");
        param(node).put("model_config", new LinkedHashMap<>(Map.of("model_id", "old-model", "params", List.of("temperature=0.3"))));
        assertTrue(AdminNormalizers.stampSelectedModel(node, GLM));
        assertEquals(Map.of("model_id", "GLM-5.3-Flash", "provider", "9ec8c04a", "mode", "chat", "params", List.of("temperature=0.3"),
                "vision_config", Map.of("enable", false, "params", List.of())), param(node).get("model_config"));
        assertFalse(AdminNormalizers.stampSelectedModel(node, GLM));                 // 幂等
    }
    @Test void nonModelNodesAreUntouched() {
        Map<String, Object> node = node(10005L, "Script_Ylz6");
        assertFalse(AdminNormalizers.stampSelectedModel(node, GLM)); assertTrue(AdminNormalizers.healNodesForPreflight(List.of(node), GLM).isEmpty());
    }
    // healNodesForPreflight 返回被改动的节点 id，按首次出现顺序去重
    @Test void reportsChangedNodeIdsOnce() { /* 一个节点同时被两个修复改动 → 列表里只出现一次 */ }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='AdminNormalizersTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

- `normalizeValueFrom`（设计文档 §9.6 第 1 项）：对 `data.input_params` 与 `node_param.json_params` 的每个映射元素，缺 `value_from` 或其为 `null` 时：`value` 是字符串且（含 `${`，或是不带 `${` 的裸表达式——只含 `[0-9a-zA-Z\-._\[\]]` 且含 `.`，admin 的 `getExpressionFromBracket` 接受这种写法）→ `refer`；否则 → `input`。已有的 `value_from` 不动。
- `normalizeClassifierDefaultFirst`（第 2 项）：Classifier 的 `conditions` 里存在 `id == "default"` 且不在下标 0 → 移到下标 0；不存在则不动。
- `stampSelectedModel`（第 3 项）：LLM / Classifier / ParameterExtractor 的 `node_param.model_config`（不存在则创建空映射）：`model_id`、`provider` 以 `selection` 覆盖（值本来就相同时不算改动）；`mode` 缺失补 `selection.mode()`（selection 的 mode 也为空时补 `chat`）；`params` 缺失补 `[]`；`vision_config` 缺失补 `{enable: false, params: []}`。`selection` 为 `null` 时不改。
- `healNodesForPreflight`：对每个节点依次跑三者；按 Dify 的约定返回"被改动过的节点 id，按修复顺序、每个 id 只出现一次"。容器子节点也在 `nodes` 列表里（平铺），一并处理。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin
git commit -m "feat(admin): add the shared deterministic heal set"
```

---

### Task 8: 速查片段——基础与输出类节点

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin/AdminNodeSnippets.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin/AdminNodeSnippetsTest.java`

**Interfaces:**
- Produces: `public final class AdminNodeSnippets`
  - `static String exampleConfig(String nodeType)`：该类型最小合法 `config` 的 JSON 文本（**严格 JSON**，可直接被 Jackson 解析；即 `{"input_params": […], "output_params": […], "node_param": {…}}`；容器类型的 `node_param` 里不含 `block`）。未知类型抛 `IllegalArgumentException`。
  - `static String rules(String nodeType)`：该类型的硬规则（英文，给大模型看，Dify 速查片段的风格）。未知类型抛 `IllegalArgumentException`。
  - `static String snippet(String nodeType)`：Dify `_NODE_SNIPPETS` 的渲染形式——首行 `- <type>:`，随后是紧凑的单行 JSON，随后空行与规则正文。
  - `static String fallbackSnippet(String nodeType)`：`"- " + nodeType + ": emit the minimum valid config fields."`（Dify 对未知类型的回退）。
- Consumes: `AdminNodeChecks`、`AdminNodeTypes`。
- 本任务覆盖：`Start`、`LLM`、`Retrieval`、`Script`、`End`、`Output`（任务 9、10 覆盖其余）。

- [ ] **Step 1: 写失败的测试**

```java
class AdminNodeSnippetsTest {
    static Stream<String> basicTypes() { return Stream.of("Start", "LLM", "Retrieval", "Script", "End", "Output"); }

    @ParameterizedTest @MethodSource("basicTypes")
    void exampleIsStrictJsonWithOnlyTheThreeConfigKeys(String type) throws Exception {
        JsonNode example = new ObjectMapper().readTree(AdminNodeSnippets.exampleConfig(type));
        assertEquals(List.of("input_params", "output_params", "node_param"), fieldNames(example));
        for (JsonNode p : example.get("input_params")) { assertTrue(p.hasNonNull("key"), type); assertTrue(p.hasNonNull("value_from"), type); }
        for (JsonNode p : example.get("output_params")) assertTrue(p.hasNonNull("key"), type + " output_params");
    }
    @ParameterizedTest @MethodSource("basicTypes")
    void examplePassesTheAdminPublishChecks(String type) throws Exception {
        Map<String, Object> node = wrap(type, AdminNodeSnippets.exampleConfig(type));   // 包成内部形状节点，id 形如 "<Type>_a1b2"
        List<Map<String, Object>> edges = "End".equals(type) ? List.of() : List.of(edge(node.getId(), "End_a1b2"));
        assertTrue(AdminNodeChecks.check(node, edges).isEmpty(), () -> type + ": " + AdminNodeChecks.check(node, edges));
        assertTrue(AdminNodeChecks.unknownNodeParamKeys(type, nodeParam(node)).isEmpty(), type);
        assertFalse(nodeParam(node).containsKey("block"), type);
    }
    @ParameterizedTest @MethodSource("basicTypes")
    void everyInputParamCarriesAnExplicitValueFrom(String type) throws Exception {
        JsonNode example = new ObjectMapper().readTree(AdminNodeSnippets.exampleConfig(type));
        walkInputParams(example.get("node_param"), p -> assertTrue(p.hasNonNull("value_from"), type + " " + p));
    }
    @ParameterizedTest @MethodSource("basicTypes")
    void rulesStateTheHardRules(String type) {
        String rules = AdminNodeSnippets.rules(type);
        assertTrue(rules.contains("${"), type);                                              // 引用写法
        switch (type) {
            case "LLM" -> { assertTrue(rules.contains("prompt_content") && rules.contains("sys_prompt_content") && rules.contains("model_config"));
                             assertTrue(rules.toLowerCase().contains("example")); }              // "示例输出块里不要写占位符"
            case "Retrieval" -> assertTrue(rules.contains("knowledge_base_ids") && rules.contains("${sys.query}"));
            case "Script" -> { assertTrue(rules.contains("main()")); assertTrue(rules.contains("output_params")); }
            case "End" -> assertTrue(rules.contains("text_template") && rules.contains("json_params") && rules.contains("output_type"));
            case "Output" -> { assertTrue(rules.contains("successor")); }                         // Output 之后必须有后继节点
            case "Start" -> assertTrue(rules.contains("output_params") && rules.contains("Array<String>"));
            default -> fail("unexpected type " + type);
        }
    }
    @Test void snippetLooksLikeDifySnippets() throws Exception {
        String s = AdminNodeSnippets.snippet("LLM");
        assertTrue(s.startsWith("- LLM:\n")); String firstJsonLine = s.split("\n")[1];
        assertEquals(AdminNodeSnippets.exampleConfig("LLM"), firstJsonLine);       // 第二行是紧凑 JSON
        assertEquals("- LLM: emit the minimum valid config fields.", AdminNodeSnippets.fallbackSnippet("LLM"));
    }
    @Test void unknownTypesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> AdminNodeSnippets.exampleConfig("AppCustom"));
        assertThrows(IllegalArgumentException.class, () -> AdminNodeSnippets.rules("IteratorStart"));     // 生成器拥有的标记类型没有片段
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='AdminNodeSnippetsTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

每个类型的示例与规则都依据三处写成，并在类 Javadoc 里逐类型列出依据：
- 前端默认值：`graph/spring-ai-alibaba/spring-ai-alibaba-admin/frontend/packages/main/src/pages/App/Workflow/nodes/<Type>/schema.tsx` 与 `constant/index.ts`；
- 数据库样例：`AdminSnapshots.COMPLETE` 里对应的那一份（`docs/admin-db-snapshot/application_version/`）；
- 处理器源码（核对文档 §5 列了每类的 `node_param` 字段、输出键、发布校验）。

示例里的模型三元组写成占位形式并在规则里说明"copy the selected model from the prompt"：`"model_config": {"model_id": "<model_id>", "provider": "<provider>", "mode": "chat", "params": [], "vision_config": {"enable": false, "params": []}}`。引用一律用 `${node_id.key}`；容器/标记相关字段不出现。

每个类型的规则正文必须覆盖（英文）：
- **通用**（每个类型都写）：`input_params` 每个元素显式写 `value_from`（`refer` 或 `input`）；只用计划里给出的节点 id；不写 `id` / `name` / `type` / `position` / `width`；`config` 只含 `input_params`、`output_params`、`node_param` 三个键。
- **Start**：`output_params` 声明用户输入（`key` / `type` / `desc`），类型取值 `String`、`Number`、`Boolean`、`File`、`Array<String>`、`Array<Number>`、`Array<Boolean>`、`Array<Object>`、`Array<File>`、`Object`；`input_params` 留空；用户的 query 直接用 `${sys.query}`，不要声明成输入。
- **LLM**：提示词是单串 `${}` 模板（`sys_prompt_content`、`prompt_content`）；示例输出块里不要写占位符（Dify 同款经验，给出对/错对照）；`model_config` 原样照抄提示里给的选中模型；输出键是 `output` 和 `reasoning_content`。
- **Retrieval**：输入键固定为 `input`；`knowledge_base_ids` 只能取提示里列出的知识库 id；输出键是 `chunk_list`。
- **Script**：必须定义 `main()` 并返回 dict；返回的键与 `output_params` 一致；`script_type` 为 `python` 或 `javascript`；入参在脚本里用 `params['<key>']` 取，`script_content` 里不要写 `${…}`。
- **End**：`output_type` 为 `text` 时 `text_template` 非空，为 `json` 时 `json_params` 非空；整个工作流恰好一个 End。
- **Output**：用于中途展示；之后必须连后继节点（通常连到 End）。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin
git commit -m "feat(admin): add builder snippets for the basic and output node types"
```

---

### Task 9: 速查片段——控制流节点

**Files:**
- Modify: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin/AdminNodeSnippets.java`
- Modify: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin/AdminNodeSnippetsTest.java`
- 覆盖：`Judge`、`Classifier`、`Iterator`、`Parallel`。

- [ ] **Step 1: 写失败的测试**

把任务 8 的四个参数化用例的来源扩到 `controlFlowTypes()` = `Judge`、`Classifier`、`Iterator`、`Parallel`（发布校验用例里：Judge/Classifier 的每个分支都要在测试里连一条边，边用 `AdminBranchHandles.qualify(node.getId(), key)`；容器的 `input_params` 示例是数组来源），并新增：
```java
@Test void branchSnippetsCarryTheHandleContract() {
    String judge = AdminNodeSnippets.rules("Judge"), classifier = AdminNodeSnippets.rules("Classifier");
    assertTrue(judge.contains("\"default\"") && judge.contains("source_handle") && judge.contains("17") );   // 必须提到 17 个算子
    for (String op : new String[]{"equals", "notEquals", "isNull", "isNotNull", "greater", "greaterAndEqual", "less", "lessAndEqual", "isTrue", "isFalse",
            "lengthEquals", "lengthGreater", "lengthGreaterAndEqual", "lengthLess", "lengthLessAndEqual", "contains", "notContains"})
        assertTrue(judge.contains(op), op);
    assertTrue(classifier.contains("conditions[0]") && classifier.contains("default") && classifier.contains("subject"));
    assertTrue(AdminNodeSnippets.rules("Iterator").contains("${") && AdminNodeSnippets.rules("Iterator").contains("index"));
    assertTrue(AdminNodeSnippets.rules("Parallel").contains("concurrent_size"));
}
```
`examplePassesTheAdminPublishChecks` 的断言（2026-12-23 按源码修正）：**Judge** —— 示例节点 + 每个声明分支一条出边 → 无错误；**不连任何边**时 → 有错误（文案含 `no subsequent nodes` 或 `does not have a subsequent node`）。**Classifier 不做"不连边必须有错"的断言**：`ClassifierExecuteProcessor#checkNodeParam`（:538-575）只查基类输入、`modelConfig` 与 `conditions[].subject`，**其正文完全不使用 `graph`/edges**（已实测），所以不连边时它本来就该通过——计划原来把这条也套在 Classifier 上是错的。

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='AdminNodeSnippetsTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 新用例失败（`IllegalArgumentException`：类型尚无片段）。

- [ ] **Step 3: 实现**

规则正文必须覆盖：
- **Judge**：`branches` 必须含 `{"id": "default", "label": "Default Condition"}`；非 default 分支的 `id` 必须取计划里该节点出边的 `source_handle`（HANDLE CONTRACT）；17 个算子全集及各自适用的左值 `type`（核对文档 §5"Judge 算子"）；`logic` 为 `and` / `or`；左值 `left` 用 `value_from: "refer"`。
- **Classifier**：`conditions[0]` 必须是 `{"id": "default", "subject": ""}`；其余 `id` 取计划的 `source_handle`；`subject` 非空且写清类别含义；`model_config` 照抄；输出键 `subject`、`thought`；输入键固定 `input`。
- **Iterator**：`input_params` 是数组来源（`byArray`）；子节点用 `${容器id.键}` 取当前项、`${容器id.index}` 取轮次；容器输出用 `${子节点id.[键]}` 收集；`node_param` 里不要写 `block`（由运行器装配）；**`count_limit` 的实际上限是 500**（`IteratorExecuteProcessor.MAX_ITERATION_LIMIT = 500`，超出会被静默钳制到上限），规则里要写明"keep it within 500"。
- **Parallel**：同样是数组来源与 `${容器id.键}`；`concurrent_size` 取 1–10；**`batch_size` 的实际上限是 200**（`ParallelExecuteProcessor.MAX_BATCH_SIZE = 200`，超出静默钳制），规则里要写明 "keep it within 200"。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin
git commit -m "feat(admin): add builder snippets for the control-flow node types"
```

---

### Task 10: 速查片段——变量、参数提取与工具类节点；Planner 类型说明

**Files:**
- Modify: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin/AdminNodeSnippets.java`
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin/AdminNodeTypeDescriptions.java`
- Modify: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin/AdminNodeSnippetsTest.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin/AdminNodeTypeDescriptionsTest.java`
- 覆盖：`VariableHandle`、`VariableAssign`、`ParameterExtractor`、`MCP`、`API`、`Plugin`、`AppComponent`、`Input`。

**Interfaces:**
- Produces: `public final class AdminNodeTypeDescriptions`
  - `static String plannerLine(String nodeType)`：Planner 提示词"Available node types"清单里的一行，形如 `- "LLM"               — call the selected LLM with a system prompt and a user prompt.`（类型码用双引号，列对齐到第 24 列，与 Dify `planner_prompts.py:26-56` 的排版一致；类型说明内容对应设计文档 §10 的 admin 节点清单）。
  - `static String plannerTypeList()`：18 个可选类型各一行，按 `AdminNodeTypes.plannerVocabulary()` 的顺序。

- [ ] **Step 1: 写失败的测试**

- 把任务 8 的参数化用例扩到剩余 8 个类型（至此 `AdminNodeTypes.plannerVocabulary()` 的 18 个类型全部有示例与规则；发布校验用例：VariableAssign 的示例需要一条会话变量声明——由测试在检查前把 `global_config` 无关的校验略过：`AdminNodeChecks` 不校验会话变量，所以直接断言通过即可）。
- 新增对规则正文的关键词断言：
```java
@Test void dataAndToolSnippetsStateTheirContracts() {
    String vh = AdminNodeSnippets.rules("VariableHandle"), pe = AdminNodeSnippets.rules("ParameterExtractor"), api = AdminNodeSnippets.rules("API");
    assertTrue(vh.contains("template") && vh.contains("json") && vh.contains("group") && vh.contains("firstNotNull"));
    assertTrue(pe.contains("extract_params") && pe.contains("_is_completed"));
    assertTrue(api.contains("get") && api.contains("post") && api.contains("NoAuth") && api.contains("placeholder"));  // 占位 URL 必须改成引用 start 变量
    assertTrue(AdminNodeSnippets.rules("MCP").contains("server_code") && AdminNodeSnippets.rules("MCP").contains("tool_name"));
    assertTrue(AdminNodeSnippets.rules("Plugin").contains("plugin_id") && AdminNodeSnippets.rules("Plugin").contains("tool_id"));
    assertTrue(AdminNodeSnippets.rules("VariableAssign").contains("conversation."));
}
@Test void plannerTypeListCoversTheWholeVocabularyInOrder() {
    String list = AdminNodeTypeDescriptions.plannerTypeList();
    assertEquals(AdminNodeTypes.plannerVocabulary(), Arrays.stream(list.split("\n")).map(l -> l.replaceFirst("^- \"([A-Za-z]+)\".*$", "$1")).toList());
    assertTrue(AdminNodeTypeDescriptions.plannerLine("Judge").contains("condition"));       // 说明里点出用途
    assertTrue(AdminNodeTypeDescriptions.plannerLine("Classifier").contains("intent"));
    assertTrue(AdminNodeTypeDescriptions.plannerLine("Iterator").contains("item"));
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='AdminNodeSnippetsTest,AdminNodeTypeDescriptionsTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 新用例失败。

- [ ] **Step 3: 实现**

规则正文必须覆盖：
- **VariableHandle**：三种模式及各自的输出键（template → `output`；json → 各 key；group → 各 `group_name`）；`group_strategy` 为 `firstNotNull` / `lastNotNull`；模板用 `${}`。
- **VariableAssign**：赋值目标通常是会话变量 `${conversation.<key>}`，该变量必须在计划的 `conversation_variables` 里声明；`right` 的 `value_from` 三种取值。
- **ParameterExtractor**：输入键固定 `input`；`extract_params` 声明要抽取的参数；输出键是这些参数名加 `_is_completed`、`_reason`；`model_config` 照抄。
- **MCP**：`node_param` 三项身份字段只能取自提示里给出的选中工具；`input_params` 的键是工具参数名；输出键 `output`。
- **API**：`method` ∈ get/post/put/delete/patch；`authorization` 的 `NoAuth` / `ApiKeyAuth` / `BearerAuth`；占位 URL（example.com、`<your-domain>` 之类）必须改成引用 start 变量；输出由 `output_params` 声明。
- **Plugin**：身份四字段取自提示；`input_params` 是工具参数；输出键取自工具声明的输出。
- **AppComponent**：仅在提示里列出应用组件时才可使用；`code` 取自提示。
- **Input**：运行中暂停等待用户补充输入；`output_params` 声明要收集的字段；只在用户明确要求"中途补充信息"时使用。

- [ ] **Step 4: 运行测试与全量回归确认通过**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test`
Expected: 全过。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/admin generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/admin
git commit -m "feat(admin): add builder snippets for the remaining node types and planner type descriptions"
```
