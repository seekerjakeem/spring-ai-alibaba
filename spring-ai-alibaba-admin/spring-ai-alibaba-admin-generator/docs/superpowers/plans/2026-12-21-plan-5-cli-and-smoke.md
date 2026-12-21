# 实施计划 5：外层重试循环、资源目录、命令行测试用例与实况冒烟

> **构建约定（2026-12-21 迁入 fork 后）**：本模块是 spring-ai-alibaba-admin 的子模块。文中所有 `mvn` 命令都在 fork 的 `spring-ai-alibaba-admin/` 目录下执行，并带 `-pl :spring-ai-alibaba-admin-generator-core`；源码路径 `generator-core/src/…` 相对该目录下的 `spring-ai-alibaba-admin-generator/`。本文件与设计稿位于 `spring-ai-alibaba-admin-generator/docs/superpowers/`。

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在生成流水线外面包上 Dify Builder 的"最多 3 次、带错误反馈"重试循环；接入从 admin 库只读导出的资源目录；提供一个命令行测试用例（自然语言 + 选定模型 → admin 工作流 JSON 文件），并给出用真实模型跑 Dify 推荐示例的实况冒烟测试。

**Architecture:** `generator.builder.BuilderLoop` 只依赖 `WorkflowGenerator`，把结构化错误拼成纠正前缀重新生成。`cli` 包负责参数、密钥解析（不打印、不落盘）、资源文件读取与结果落盘。实况测试默认跳过（`SAAGEN_LIVE=1` 才运行）。

**Tech Stack:** Java 17、Jackson 2.18.2、JUnit 5.11.4。

**Spec:** `docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md` §7（外层循环）、§8、§11、§12、§13。Dify 源码：`services/dify_builder/agent/build.py:1580-1641`（常量与 `_terminal_retry_instruction`）、`:1767-1959`（`build_nodes` 的重试循环）。

**前置:** 计划 1–4b 已完成。

## Global Constraints

- 沿用计划 4a/4b 的约束（Maven 离线、提交规范、中文注释）。
- **密钥**：任何日志、输出文件、异常信息、测试输出里不得出现 API 密钥；密钥解析顺序固定为 环境变量 `SAAGEN_LLM_API_KEY` → `~/.claude/settings.json` 的 `env.ANTHROPIC_AUTH_TOKEN` → `--api-key-file` 指向的文件（取第一个非空来源）。
- **不写数据库、不调用 admin 的任何接口**：命令行只产出文件（用户手工导入）。
- 实况测试只在 `SAAGEN_LIVE=1` 时运行，其它情况下必须显示为跳过；它使用用户授权的 GLM 密钥，**只允许跑本计划列出的两条示例指令**。
- 外层循环的纠正前缀文案沿用 Dify Builder 的英文原文（`"Your previous attempt was rejected:\n…"`），拓扑指令改成 admin 的（恰好一个 Start、恰好一个 End）。

## Review Focus

1. 重试循环把上一次的**全部**结构化错误（码、detail、node id）带回模型，漏了或截断了会让重试失去意义：钉在任务 1 的 `secondAttemptCarriesEveryStructuredError`。
2. 模型调用本身失败（`MODEL_ERROR`）时也要进入重试，而不是直接返回：钉在任务 1 的 `modelErrorsAreRetriedToo`。
3. 密钥经由日志或异常信息泄漏：钉在任务 2 的 `apiKeyNeverAppearsInOutputs`。
4. 资源目录缺省时（没给 `--resources`）生成仍可进行，只是关闭工具与目录校验：钉在任务 1 的 `emptyResourcesDisableCatalogueChecks`、任务 2 的 `runsInTheNoToolsMode`。
5. 选定模型与"驱动生成的模型"是两个概念，混淆后节点里会被写进错误的模型：钉在任务 1 `BuilderLoopTest` 的 `generatorModelDrivesTheCallsWhileNodesKeepTheSelectedModel`。

---

### Task 1: 资源目录接入与外层重试循环

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/builder/{WorkspaceResources,BuilderLoop}.java`
- Modify: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/GenerationRequest.java`（新增 `withInstruction(String)`、`withLlmClient(LlmClient)`）
- Modify (test): `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/{AdminFixtures,Graphs,ScriptedModel}.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/builder/{WorkspaceResourcesTest,BuilderLoopTest}.java`

**Interfaces:**
- Produces:
  - `public record WorkspaceResources(List<Map<String,Object>> models, List<Map<String,Object>> knowledgeBases, List<ToolCatalogueEntry> tools, List<Map<String,Object>> appComponents)`：
    - `static WorkspaceResources load(Path json)`（Jackson 读取 §11 格式的文件）。
    - `static WorkspaceResources empty()`。
    - `List<String> installedToolKeys()`（`ToolCatalogue.installedToolKeys(tools)`）。
    - `Set<String> knowledgeBaseIds()`、`Set<String> modelKeys()`（`provider + "/" + model_id`）。
    - `ValidationContext validationContext()`。
    - `boolean hasCatalogue()`——与 `empty()` 等价时为假（没有模型、知识库、工具、组件）。
    - `List<ToolCatalogueEntry> tools()` 里的 `parameters` 缺省（JSON 没有 `parameters` 键）必须保持为 `null`，不能变成空列表。
  - `public final class BuilderLoop`：
    - `static final int MAX_GENERATION_ATTEMPTS = 3`。
    - `static final String WORKFLOW_TOPOLOGY_DIRECTIVE`（admin 版：`"Build an admin WORKFLOW graph: it MUST begin with exactly one \"Start\" node and terminate in exactly one \"End\" node that returns the result. Do NOT generate IteratorStart / IteratorEnd / ParallelStart / ParallelEnd nodes or the End nodes of containers by hand — the generator synthesizes them. Every node except End must have an outgoing edge."`）。
    - `static String terminalRetryInstruction(String baseInstruction, GenerateResult result)`（← `build.py:1621-1641`：`"Your previous attempt was rejected:\n" + 每条错误一行 `"- {code}: {detail}"` +（有 node id 时）`" (node '{id}')"`，全部用换行连接；`errors` 为空而 `error` 非空时用 `error`；都没有则 `"the generated graph had no nodes"`；随后空行、`"Regenerate the COMPLETE graph. " + WORKFLOW_TOPOLOGY_DIRECTIVE`、空行、原指令）。
    - `record Attempt(int number, GenerateResult result) { List<GenerateError> errors() { return result.errors(); } }`
    - `record BuilderLoopResult(GenerateResult result, List<Attempt> attempts, boolean succeeded)`（`succeeded` = 最后一次结果 `errors` 为空）。
    - `static BuilderLoopResult run(GenerationRequest request)`：`attempt` 从 1 到 3；指令 = 第 1 次用原指令，之后用 `terminalRetryInstruction(原指令, 上一次结果)`；`result` 的 `errors` 为空 → 立即返回；否则继续。每次都通过 `request.withInstruction(指令)`（给 `GenerationRequest` 加这个 `withXxx` 便捷方法）。
- Consumes: 计划 4a 的 `ValidationContext`；任务 1 的 `ToolCatalogueEntry`、`ToolCatalogue`；计划 4b 的 `GenerationRequest`、`WorkflowGenerator`。

- [ ] **Step 1: 写失败的测试**

`WorkspaceResourcesTest`：
```java
@Test void loadsTheExportedCatalogue() {
    WorkspaceResources resources = WorkspaceResources.load(Path.of("docs/workspace-resources.json"));
    assertEquals(20, resources.models().size());
    assertEquals(Set.of("2133384050470051841"), resources.knowledgeBaseIds());
    assertEquals(Set.of("plugin:2133403477659926529/getPoem", "mcp:2133383258358964226/bing_search"), new HashSet<>(resources.installedToolKeys()));
    assertEquals("Regulations", resources.knowledgeBases().get(0).get("name"));
    assertEquals(5, ((Number) resources.knowledgeBases().get(0).get("document_count")).intValue());
    assertTrue(resources.hasCatalogue());
}
@Test void unknownParametersStayUnknown() {
    ToolCatalogueEntry bing = resources.tools().stream().filter(t -> "bing_search".equals(t.toolName())).findFirst().orElseThrow();
    ToolCatalogueEntry poem = resources.tools().stream().filter(t -> "getPoem".equals(t.toolName())).findFirst().orElseThrow();
    assertNull(bing.parameters());                                           // 导出文件里没有 parameters 键 = 未知
    assertEquals(1, poem.parameters().size());
    assertEquals("encode", poem.parameters().get(0).get("key"));
    assertEquals(List.of("content", "origin", "author", "category"), poem.outputs().stream().map(o -> o.get("key")).toList());
}
@Test void emptyResourcesDisableCatalogueChecks() {
    WorkspaceResources empty = WorkspaceResources.empty();
    assertFalse(empty.hasCatalogue());
    assertTrue(empty.installedToolKeys().isEmpty());
    assertNull(empty.validationContext().installedTools());                     // null = 不做目录类检查
    assertNull(empty.validationContext().knowledgeBaseIds());
    assertNull(empty.validationContext().modelKeys());
}
```
`BuilderLoopTest`（用 `AdminFixtures` + `ScriptedModel`）：
```java
@Test void aCleanFirstAttemptRunsOnce() {
    ScriptedModel model = new ScriptedModel(AdminFixtures.PLAN, AdminFixtures.CONFIGS);
    BuilderLoopResult loop = BuilderLoop.run(AdminFixtures.request(model, List.of()));
    assertTrue(loop.succeeded()); assertEquals(1, loop.attempts().size()); assertEquals(1, model.plannerCalls);
}
@Test void secondAttemptCarriesEveryStructuredError() {
    // 第一次：End 引用了 LLM 没有的输出 → UNRESOLVED_REFERENCE；第二次：正常
    ScriptedModel model = new ScriptedModel(AdminFixtures.PLAN, AdminFixtures.CONFIGS);
    Map<String, List<String>> responses = Map.of("node3", List.of(
            "{\"input_params\":[],\"output_params\":[],\"node_param\":{\"output_type\":\"text\",\"text_template\":\"${node2.nope}\",\"json_params\":[]}}",
            AdminFixtures.CONFIGS.get("node3")));
    model.responsesByNode = responses;
    BuilderLoopResult loop = BuilderLoop.run(AdminFixtures.request(model, List.of()));
    assertTrue(loop.succeeded()); assertEquals(2, loop.attempts().size()); assertEquals(2, model.plannerCalls);
    GenerateError first = loop.attempts().get(0).errors().get(0);
    assertEquals(ErrorCode.UNRESOLVED_REFERENCE, first.code());
    String secondInstruction = model.plannerMessages.get(1).get(1).content();        // 第二次的 Planner user 提示
    assertTrue(secondInstruction.startsWith("Your previous attempt was rejected:\n- UNRESOLVED_REFERENCE: Reference ${LLM_080o.nope} not declared on node 'LLM_080o' (node 'LLM_080o')"));
    assertTrue(secondInstruction.contains("Regenerate the COMPLETE graph. " + BuilderLoop.WORKFLOW_TOPOLOGY_DIRECTIVE));
    assertTrue(secondInstruction.trim().endsWith(AdminFixtures.request(model, List.of()).instruction()));
}
@Test void givesUpAfterThreeAttemptsAndReturnsTheLastErrors() {
    ScriptedModel model = new ScriptedModel(AdminFixtures.PLAN, AdminFixtures.CONFIGS);
    model.responsesByNode = Map.of("node3", List.of("{\"input_params\":[],\"output_params\":[],\"node_param\":{\"output_type\":\"text\",\"text_template\":\"${node2.nope}\",\"json_params\":[]}}"));
    BuilderLoopResult loop = BuilderLoop.run(AdminFixtures.request(model, List.of()));
    assertFalse(loop.succeeded()); assertEquals(3, loop.attempts().size()); assertEquals(3, model.plannerCalls);
    assertEquals(List.of(ErrorCode.UNRESOLVED_REFERENCE), codes(loop.result().errors()));
}
@Test void generatorModelDrivesTheCallsWhileNodesKeepTheSelectedModel() {
    // 夹具的 model() 恒为 "generator-model"（驱动生成）；selectedModel 是另一个模型（写进节点）
    ScriptedModel model = new ScriptedModel(AdminFixtures.PLAN, AdminFixtures.CONFIGS);
    GenerationRequest req = AdminFixtures.request(model, List.of(), "推荐一个城市的景点", new ModelSelection("p", "selected-model", "chat"));
    GenerateResult result = BuilderLoop.run(req).result();
    assertTrue(result.errors().isEmpty());
    Map<?, ?> nodeParam = (Map<?, ?>) Graphs.data(Graphs.node(result.config(), "LLM_080o")).get("node_param");
    assertEquals("selected-model", ((Map<?, ?>) nodeParam.get("model_config")).get("model_id"));
    assertTrue(model.messagesByNode.get("node2").get(0).get(1).content().contains("selected-model"));   // Builder 的 "Selected model" 段
    assertEquals("generator-model", model.model());
}
@Test void modelErrorsAreRetriedToo() {
    ScriptedModel model = new ScriptedModel(AdminFixtures.PLAN, AdminFixtures.CONFIGS);
    model.plannerFailures = List.of(new PermanentLlmException("boom"));          // 第 1 次 Planner 调用直接失败
    BuilderLoopResult loop = BuilderLoop.run(AdminFixtures.request(model, List.of()));
    assertTrue(loop.succeeded()); assertEquals(2, loop.attempts().size());
    assertEquals(ErrorCode.MODEL_ERROR, loop.attempts().get(0).errors().get(0).code());
    assertTrue(loop.attempts().get(0).errors().get(0).detail().startsWith("Failed to plan workflow: "));
}
```
说明：
- `generatorModelDrivesTheCalls…` 用到的 `AdminFixtures.request(model, tools, instruction, selection)`（用 `new AdminEngine(selection)` 构造 `engine`、`selectedModel = selection`）与 `Graphs.node(graph, id)`（按 `id` 找节点，找不到抛 `IllegalArgumentException`）是本任务补的测试辅助。约定：`GenerationRequest.engine` 由调用方按 `selectedModel` 构造，`BuilderLoop` 与 `WorkflowGenerator` 只透传（写进这两个类的类注释）。
- `ScriptedModel` 需要新增可改写字段 `plannerFailures`（第 n 次 Planner 调用抛给定的异常）；`responsesByNode` 对**每一轮**都生效（第二轮里 node3 的第 1 次响应仍是坏的那个 → 第二轮也会失败，所以 `givesUp…` 用例三次都失败）。

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='WorkspaceResourcesTest,BuilderLoopTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

- `WorkspaceResources`：按 §11 的文件格式读取；`parameters` 键缺失 → `null`；`empty()` 四个列表都为空；`validationContext()`：`hasCatalogue()` 为假 → 三个都为 `null`，否则 `installedTools = installedToolKeys()`（空目录 → 空集合，表示"没有任何工具可用"，任何工具节点都会被拒）、`knowledgeBaseIds`、`modelKeys`。
- `BuilderLoop.run` ← `build.py:1881-1935`：循环、失败判定（`errors` 非空或 `error` 非空或 `config.nodes` 为空）、纠正指令、3 次上限；每次尝试记录到 `java.util.logging`（INFO：第几次、错误码列表）。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。

- [ ] **Step 5: 提交**

```bash
git add -A generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator
git commit -m "feat(admin): add the workspace resource catalogue and the Dify-Builder retry loop"
```

---

### Task 2: 命令行测试用例

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/cli/{GenerateWorkflowCli,CliOptions,ApiKeyResolver,GeneratedWorkflowFiles,TimingLlmClient}.java`
- Modify: `pom.xml`（`exec-maven-plugin` 的 `mainClass` 改为 `com.alibaba.cloud.ai.studio.generator.cli.GenerateWorkflowCli`）
- Create: `README.md`（仓库根；怎么跑命令行、怎么导入）
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/cli/{CliOptionsTest,ApiKeyResolverTest,GeneratedWorkflowFilesTest,GenerateWorkflowCliTest}.java`

**Interfaces:**
- Produces:
  - `public record CliOptions(String instruction, String idealOutput, String model, String provider, String baseUrl, String generatorModel, Path resources /* 可空 */, Path out, String replyLanguage, Path apiKeyFile /* 可空 */, Map<String,Object> extraParams, int maxAttempts)`：`static CliOptions parse(String[] args)`；`--instruction`（必填）、`--model`（必填）、`--provider`（必填）、`--base-url`（默认 `https://open.bigmodel.cn/api/paas/v4`）、`--generator-model`、`--ideal-output`、`--resources`、`--out`（默认 `generated`）、`--reply-language`（默认 `zh-CN`）、`--api-key-file`、`--param k=json`（可重复）、`--max-attempts`（默认 3，范围 1–3）。缺必填或参数不认识 → 抛 `IllegalArgumentException`，文案列出用法。
  - `public final class ApiKeyResolver`：`static String resolve(Path settingsJson /* 可空：测试注入；默认 ~/.claude/settings.json */, Path apiKeyFile /* 可空 */, Function<String,String> env)`——顺序：`env.apply("SAAGEN_LLM_API_KEY")` → settings 的 `env.ANTHROPIC_AUTH_TOKEN` → 文件内容去首尾空白；都没有 → 抛 `IllegalStateException("No API key: set SAAGEN_LLM_API_KEY, or log in with Claude Code, or pass --api-key-file")`。
  - `public final class TimingLlmClient implements LlmClient`：包一层 `LlmClient`，每次调用记 INFO 日志（模型、消息数、耗时毫秒、响应字符数、结束原因）——不记消息内容、不记密钥。
  - `public final class GeneratedWorkflowFiles`：`static Path write(Path outDir, GenerateResult result, String instruction)`——建目录 `generated/<yyyyMMdd-HHmmss>-<指令前 20 个字符，非字母数字汉字替换成 _>/`，写 `config.json`（美化缩进，`result.config()`）与 `result.json`（完整信封，键序 `config, app_name, icon, message, error, errors`），返回目录；再写一个 `IMPORT.md`（怎么把 `config.json` 导入 admin：给出 `application_version` 的 `INSERT` 语句模板，`app_id` / `workspace_id` / `creator` 留占位符，`config` 用 `JSON_OBJECT`/参数绑定说明，提醒先备份）。
  - `public final class GenerateWorkflowCli`：
    - `public static int run(String[] args, PrintStream out, PrintStream err)`（返回退出码）与 `main`——生产入口，用真实的环境变量、`ApiKeyResolver`、`OpenAiCompatClient`。
    - `public static int run(CliOptions options, PrintStream out, PrintStream err, Function<String,String> env, BiFunction<String, LlmClient> clientFactory, Supplier<PromptTemplates> templates)`——可注入的全部接缝：`env` 取环境变量；`clientFactory` 收到（解析出的密钥，驱动生成的模型名）并返回 `LlmClient`（外面再包 `TimingLlmClient`）；`templates` 给提示词。上面的两个重载都走它。
    - `public static int run(CliOptions options, LlmClient model, PromptTemplates templates, PrintStream out)`——测试用的简写（不解析密钥、不联网）。
- Consumes: 计划 2 的 `OpenAiCompatClient`；任务 1。

- [ ] **Step 1: 写失败的测试**

`CliOptionsTest`：
```java
@Test void parsesEveryOption() {
    CliOptions o = CliOptions.parse("--instruction", "查询知识库，然后以 Markdown 格式输出答案", "--model", "GLM-5.3-Flash", "--provider", "9ec8c04a",
            "--base-url", "https://example.invalid/v1", "--generator-model", "GLM-5.4", "--ideal-output", "一段 Markdown", "--resources", "docs/workspace-resources.json",
            "--out", "target/generated-test", "--reply-language", "en", "--api-key-file", "/tmp/k", "--param", "temperature=0.3", "--param", "thinking={\"type\":\"disabled\"}",
            "--max-attempts", "2");
    assertEquals("查询知识库，然后以 Markdown 格式输出答案", o.instruction());
    assertEquals("GLM-5.4", o.generatorModel());
    assertEquals(Path.of("docs/workspace-resources.json"), o.resources());
    assertEquals("en", o.replyLanguage());
    assertEquals(0.3, o.extraParams().get("temperature"));
    assertEquals(Map.of("type", "disabled"), o.extraParams().get("thinking"));
    assertEquals(2, o.maxAttempts());
}
@Test void defaultsAndValidation() {
    CliOptions o = CliOptions.parse("--instruction", "x", "--model", "m", "--provider", "p");
    assertEquals("https://open.bigmodel.cn/api/paas/v4", o.baseUrl()); assertEquals(Path.of("generated"), o.out()); assertEquals("zh-CN", o.replyLanguage()); assertEquals(3, o.maxAttempts());
    assertThrows(IllegalArgumentException.class, () -> CliOptions.parse("--instruction", "x"), "--model is required");
    assertThrows(IllegalArgumentException.class, () -> CliOptions.parse("--instruction", "x", "--model", "m", "--provider", "p", "--max-attempts", "4"));
    assertThrows(IllegalArgumentException.class, () -> CliOptions.parse("--instruction", "x", "--model", "m", "--provider", "p", "--bogus"));
}
```
`ApiKeyResolverTest`：
```java
@Test void precedenceIsEnvThenClaudeCodeSettingsThenFile(@TempDir Path dir) throws Exception {
    Path settings = dir.resolve("settings.json"); Files.writeString(settings, "{\"env\":{\"ANTHROPIC_AUTH_TOKEN\":\"from-settings\"}}");
    Path file = dir.resolve("key"); Files.writeString(file, " from-file\n");
    assertEquals("from-env", ApiKeyResolver.resolve(settings, file, name -> "from-env".equals(name) ? "from-env" : null));
    assertEquals("from-settings", ApiKeyResolver.resolve(settings, file, name -> null));
    assertEquals("from-file", ApiKeyResolver.resolve(dir.resolve("missing.json"), file, name -> null));
    assertThrows(IllegalStateException.class, () -> ApiKeyResolver.resolve(dir.resolve("missing.json"), null, name -> null));
    assertFalse(ApiKeyResolver.resolve(settings, file, name -> null).isBlank());
}
```
`GeneratedWorkflowFilesTest`：
```java
@Test void writesConfigResultAndImportNotes(@TempDir Path dir) throws Exception {
    Path out = GeneratedWorkflowFiles.write(dir, GenerateResult.empty(), "查询知识库，然后以 Markdown 格式输出答案");
    assertTrue(Files.readString(out.resolve("config.json")).contains("\"nodes\""));
    assertTrue(Files.readString(out.resolve("result.json")).contains("\"errors\""));
    String notes = Files.readString(out.resolve("IMPORT.md"));
    assertTrue(notes.contains("INSERT INTO application_version")); assertTrue(notes.contains("config.json"));
    assertTrue(out.getFileName().toString().matches("\\d{8}-\\d{6}-查询知识库_然后以_Markdown_格式"));          // 取指令前 20 个字符
}
```
目录名规则：指令里只保留字母、数字、汉字、下划线，其它连续字符压成一个 `_`，取前 20 个字符（"查询知识库，然后以 Markdown 格式输出答案" → `查询知识库_然后以_Markdown_格式`）。

`GenerateWorkflowCliTest`（假模型 + 临时目录）：
```java
@Test void runsInTheNoToolsModeAndWritesFiles(@TempDir Path dir) {
    ScriptedModel model = new ScriptedModel(AdminFixtures.PLAN, AdminFixtures.CONFIGS);
    int code = GenerateWorkflowCli.run(new CliOptions("推荐一个城市的景点", "", "GLM-5.3-Flash", "9ec8c04a", "https://example.invalid/v1", null, null, dir.resolve("out"), "zh-CN", null, Map.of(), 3), model, new AdminPromptTemplates(), new PrintStream(OutputStream.nullOutputStream()));
    assertEquals(0, code);
    try (Stream<Path> dirs = Files.list(dir.resolve("out"))) {
        assertTrue(dirs.anyMatch(d -> Files.exists(d.resolve("config.json")) && Files.exists(d.resolve("result.json"))));
    }
}
@Test void apiKeyNeverAppearsInOutputs(@TempDir Path dir) throws Exception {
    List<String> logged = new ArrayList<>();
    Handler handler = new Handler() {
        @Override public void publish(LogRecord r) { logged.add(String.valueOf(r.getMessage())); }
        @Override public void flush() {}
        @Override public void close() {}
    };
    Logger logger = Logger.getLogger("com.alibaba.cloud.ai.studio.generator");
    logger.addHandler(handler);
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    String[] args = {"--instruction", "推荐一个城市的景点", "--model", "GLM-5.3-Flash", "--provider", "9ec8c04a", "--base-url", "https://example.invalid/v1", "--out", dir.toString()};
    AtomicReference<String> seenKey = new AtomicReference<>();
    try {
        int code = GenerateWorkflowCli.run(args, new PrintStream(stdout, true), System.err,
                name -> "SAAGEN_LLM_API_KEY".equals(name) ? "env-secret-key-123" : null,
                (key, model) -> { seenKey.set(key); return new ScriptedModel(AdminFixtures.PLAN, AdminFixtures.CONFIGS); }, AdminPromptTemplates::new);
        assertEquals(0, code);
        assertEquals("env-secret-key-123", seenKey.get());                       // 密钥只到达 clientFactory
    } finally { logger.removeHandler(handler); }
    StringBuilder everything = new StringBuilder(stdout.toString()).append(String.join("\n", logged));
    try (Stream<Path> files = Files.walk(dir)) { files.filter(Files::isRegularFile).forEach(f -> { try { everything.append(Files.readString(f)); } catch (IOException e) { throw new UncheckedIOException(e); } }); }
    assertFalse(everything.toString().contains("env-secret-key-123"));
}
@Test void boundaryRejectionExitsWithOne(@TempDir Path dir) {
    ScriptedModel model = new ScriptedModel(AdminFixtures.PLAN, AdminFixtures.CONFIGS);
    int code = GenerateWorkflowCli.run(new CliOptions("   ", "", "m", "p", "https://example.invalid/v1", null, null, dir.resolve("out"), "zh-CN", null, Map.of(), 3), model, new AdminPromptTemplates(), new PrintStream(OutputStream.nullOutputStream()));
    assertEquals(1, code); assertEquals(0, model.plannerCalls);
}
```
`runsInTheNoToolsMode…` 与 `boundaryRejection…` 走测试用的简写重载；`apiKeyNeverAppearsInOutputs` 走全接缝重载（环境变量经 `env` 注入、密钥只应到达 `clientFactory`）。

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='CliOptionsTest,ApiKeyResolverTest,GeneratedWorkflowFilesTest,GenerateWorkflowCliTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败。

- [ ] **Step 3: 实现**

- `GenerateWorkflowCli.run(args, out, err)`：解析参数 → 解析密钥 → 建 `OpenAiCompatClient(baseUrl, key, generatorModel or model)` 并用 `TimingLlmClient` 包一层 → `WorkspaceResources.load`（没给 `--resources` → `empty()`）→ 组装 `GenerationRequest`（`engine = new AdminEngine(selectedModel)`、`templates = new AdminPromptTemplates()`、`knowledgeBases = resources.knowledgeBases()`、`toolCatalogueEntries = resources.hasCatalogue() ? resources.tools() : null`、`modelParameters = extraParams`、`replyLanguage`）→ `BuilderLoop` 循环 `maxAttempts` 次（`MAX_GENERATION_ATTEMPTS` 与 `--max-attempts` 取小）→ 打印每次尝试的错误码与 detail、`plan` 事件的节点列表 → 成功：`GeneratedWorkflowFiles.write` 并打印目录，退出码 0；失败：退出码 1。**不打印密钥、不打印模型响应原文。**
- `ApiKeyResolver`、`TimingLlmClient`、`GeneratedWorkflowFiles`、`README.md`（运行命令、参数说明、导入步骤、实况冒烟的开启方式）。

- [ ] **Step 4: 运行测试与手动确认**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test`
Expected: 全过。
手动：`mvn -o -pl :spring-ai-alibaba-admin-generator-core -q exec:java -Dexec.mainClass=com.alibaba.cloud.ai.studio.generator.cli.GenerateWorkflowCli -Dexec.args="--help"` 打印用法。

- [ ] **Step 5: 提交**

```bash
git add -A generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator pom.xml README.md
git commit -m "feat(admin): add the natural-language to admin workflow CLI test case"
```

---

### Task 3: 实况冒烟（可选运行）

**Files:**
- Create: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/cli/LiveSmokeTest.java`

**Interfaces:**
- Produces: `class LiveSmokeTest`（`@EnabledIfEnvironmentVariable(named = "SAAGEN_LIVE", matches = "1")`）：
  - `static final List<String> DIFY_RECOMMENDED = ["查询知识库，然后以 Markdown 格式输出答案", "把文本翻译成多种语言"]`。
  - 每条指令跑 3 次 `GenerateWorkflowCli.run`（真实 `OpenAiCompatClient`，密钥由 `ApiKeyResolver` 解析，`--resources docs/workspace-resources.json`，输出到 `generated/live/<时间戳>-<指令>/`），断言退出码 0 且 `result.json` 的 `errors` 为空；把每次的耗时、尝试次数、节点数打印出来。
- Consumes: 任务 1、2。

- [ ] **Step 1: 写测试**

```java
@Test void difyRecommendedExamplesProduceRunnableWorkflows() throws Exception {
    Path out = Path.of("generated", "live");
    Files.createDirectories(out);
    int successes = 0;
    for (int run = 1; run <= 3; run++) {
        for (String instruction : DIFY_RECOMMENDED) {
            long start = System.nanoTime();
            int code = GenerateWorkflowCli.run(new CliOptions(instruction, "", "GLM-5.3-Flash", "9ec8c04a", "https://open.bigmodel.cn/api/paas/v4", null,
                    Path.of("docs/workspace-resources.json"), out, "zh-CN", null, Map.of(), 3), null, new AdminPromptTemplates(), System.out);
            assertEquals(0, code, instruction);
            successes++;
        }
    }
    assertEquals(6, successes);
}
```
说明：上面要求 6 次全成——与设计文档 §13 的验收（每条至少 2/3 次）一致但更严；保留"全成"的断言，失败的用例信息里带上输出目录便于排查。

- [ ] **Step 2: 确认默认构建跳过它**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='LiveSmokeTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: `Tests run: 1, Failures: 0, Errors: 0, Skipped: 1`（未设 `SAAGEN_LIVE`）。

- [ ] **Step 3: 控制者运行实况冒烟并把结果写进台账**

Run: `SAAGEN_LIVE=1 mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='LiveSmokeTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 全过。失败的输出保留在 `generated/live/`，逐个分析是模型问题、提示词问题还是校验器漏放，记入台账并回到对应计划修。

- [ ] **Step 4: 提交**

```bash
git add generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/cli/LiveSmokeTest.java
git commit -m "test(admin): add the opt-in live smoke test on Dify's recommended examples"
```
