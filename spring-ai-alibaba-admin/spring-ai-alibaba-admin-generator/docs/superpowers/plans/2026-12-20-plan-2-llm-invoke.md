# 实施计划 2：结果类型、LLM 客户端、响应解析与调用重试

> **构建约定（2026-12-21 迁入 fork 后）**：本模块是 spring-ai-alibaba-admin 的子模块。文中所有 `mvn` 命令都在 fork 的 `spring-ai-alibaba-admin/` 目录下执行，并带 `-pl :spring-ai-alibaba-admin-generator-core`；源码路径 `generator-core/src/…` 相对该目录下的 `spring-ai-alibaba-admin-generator/`。本文件与设计稿位于 `spring-ai-alibaba-admin-generator/docs/superpowers/`。

> **本模块里没有旧骨架包**（2026-12-22 核对）：计划最初写于独立工程时期，当时有 `llm`、`model`、`pipeline` 三个骨架包。迁入 fork 时只搬了 `jsonrepair` 包，那三个骨架包没有搬（它们的组成部分本来就是本计划要重写或删除的）。所以本计划里凡是"修改/删除/移动旧骨架文件"的地方都已改为"新建"；旧骨架的源码仍留在旧工程 `/Users/chenyaobang/Documents/11_DynamicWorkflow/saa-workflow-generator/src/main/java/com/example/saagen/`（`llm/`、`model/`、`pipeline/`），只作为**参考**（例如 Planner 契约的字段校验规则、旧客户端里那条要删掉的 GLM `thinking` 分支）。
>
> **本模块当前的状态**（2026-12-22 更新）：除 `jsonrepair` 包外，已交付 `generator`、`generator.invoke`（任务 1）、`llm`（任务 2）三个新包，模块全量 **2219** 个用例、0 失败 0 跳过。本计划每个任务收尾时的"全量回归"指的是"现有用例仍然全过，加上本任务新增的用例全过"；任务收尾时的期望总数就按这一版往下累加（任务 3 收尾 2226）。

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 提供结果信封与错误码、`LlmClient` / `OpenAiCompatClient`、`ResponseParser`（剥离 think 信封后交给 `JsonRepair`）、`LlmInvoker`（Dify 的瞬态重试与一次性纠正重试）与参数钳制，供后续的流水线移植使用。

**Architecture:** `generator` 根包放结果类型，`generator.invoke` 放阶段异常与重试逻辑，`generator.response` 只管把模型文本变成 JSON 树，`llm` 包只管 HTTP 与错误分类。全部是纯 Java，测试用脚本化假模型与本地 `HttpServer`，不联网。

**Tech Stack:** Java 17、JDK `java.net.http`、Jackson 2.18.2、JUnit 5.11.4（含 params）。

**Spec:** `docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md` §6、§7[4]、§8。Dify 源码：`runner.py:1106-1249`（重试）、`:571-577`（错误码映射）、`:3663-3706`（钳制）、`services/workflow_generator_response.py`、graphon `nodes/llm/reasoning.py:172-202`。

**前置:** 计划 1 已完成（`com.alibaba.cloud.ai.studio.generator.jsonrepair.JsonRepair` 可用）。

## Global Constraints

- 逐函数对应 Dify：尝试次数、退避时长、纠正消息的内容与位置、错误文案里**实际输出给用户的部分**（`detail`、拼接的 `error`）保持一致。日志文案沿用 Dify 的英文句子。
- 模型文本到 JSON 树一律经 `JsonRepair.loads`；JSON 值的类型与计划 1 的约定相同（`LinkedHashMap` / `ArrayList` / `String` / `Boolean` / `Double` / `Integer`·`Long`·`BigInteger`）。
- **保密**：任何异常信息、日志、纠正消息里不得出现 API 密钥；解析失败时不得夹带被拒绝的响应原文（只写异常类名）。
- 代码注释与 Javadoc 用中文；每个移植的方法 Javadoc 注明 Dify 来源（`@see runner.py:<行号> <函数名>`）。
- 不新增第三方依赖；Maven 一律离线：`mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='<类名>' -Dsurefire.failIfNoSpecifiedTests=false`。
- 提交信息用 conventional commits，作用域 `llm` 或 `generator`，结尾带 `Co-Authored-By: Claude Code <noreply@anthropic.com>`。
- 测试期望值来自 Dify 的实际行为：响应解析的期望值是用原版 `split_reasoning` + `json_repair` 实跑得到的；重试与纠正的断言移植自 `test_runner.py` 的 `TestBoundedFragmentRecovery` 与 `TestWorkflowGeneratorTransientRetry`。**实现与期望值不符时修实现，不改期望值。**
- 测试里比较 JSON 时统一用 Jackson 的 `JsonNode` 相等（`ObjectMapper.readTree`），避免 `Integer`/`Long` 装箱差异造成误判。

## Review Focus

1. API 密钥通过异常信息或日志泄漏（HTTP 错误体回显、请求体）：钉在任务 2 的 `OpenAiCompatClientTest.apiKeyNeverAppearsInExceptions`。
2. 推理模型把额度花在思考上、正文为空（`content: null`）：钉在任务 2 的 `nullContentBecomesEmptyText` 与任务 4 的 `emptyAnswerUsesTheCorrectiveRetry`。
3. 响应以不换行空格（U+00A0）开头、其后才是 `<think>`：Python 的 `lstrip()` 会先去掉它，Java 的 `String.strip()` 不会：钉在任务 3 的 `nonBreakingSpaceBeforeEnvelopeIsStrippedLikePython`。
4. 退避等待期间线程被中断：必须恢复中断标志并且不再重试：钉在任务 4 的 `interruptDuringBackoffRestoresTheFlagAndStops`。
5. 错误文案里的类型名必须是 Python 的类型名（`list` / `str` / `dict`…），否则与 Dify 的反馈文本不一致、后续移植的测试断言对不上：钉在任务 4 的 `nonObjectDetailUsesPythonTypeNames`。
6. 错误分类必须贴 Dify 的异常语义（限流与服务不可用重试，其余不重试），不能凭"这个码看着像临时的"自行加码：钉在任务 2 的 `statusCodesFollowTheZhipuaiPluginMapping`。

---

### Task 1: 结果类型、错误码与阶段异常

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/{ErrorCode,GenerateError,GenerateResult,PlanEvent}.java`（`generator` 包在本模块里是新包）
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/invoke/{StageJsonException,StageSchemaException}.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/GenerateResultTest.java`

**Interfaces:**
- Produces:
  - `public enum ErrorCode`，23 个值按此顺序：`INVALID_JSON, INVALID_SCHEMA, EMPTY_INSTRUCTION, INSTRUCTION_TOO_LONG, DUPLICATE_NODE_ID, GRAPH_CYCLE, EMPTY_PLAN, UNKNOWN_NODE_REFERENCE, INVALID_CONTAINER, UNRESOLVED_REFERENCE, UNKNOWN_TOOL, MISSING_TERMINAL, MISSING_START, DANGLING_EDGE, INVALID_BRANCH_HANDLE, INVALID_HTTP_BODY, MODEL_ERROR, MISSING_SUCCESSOR, MULTIPLE_TERMINAL, INVALID_NODE_ID, MISSING_DEFAULT_BRANCH, UNWIRED_BRANCH, UNKNOWN_RESOURCE`。
  - `public record GenerateError(ErrorCode code, String detail, String nodeId)`：`static GenerateError of(ErrorCode code, String detail)`；`static GenerateError of(ErrorCode code, String detail, String nodeId)`（`nodeId` 为 `null` 或空串时存 `null`）；`Map<String, Object> toMap()`（`code` 为名称字符串；仅当 `nodeId` 非 `null` 时含 `node_id`）。
  - `public record GenerateResult(Map<String, Object> config, String appName, String icon, String message, String error, List<GenerateError> errors)`：`static GenerateResult empty()`；`static Map<String, Object> emptyConfig()`；`static Map<String, Object> defaultGlobalConfig()`；`GenerateResult withErrors(List<GenerateError> errors)`；`Map<String, Object> toMap()`（键序 `config, app_name, icon, message, error, errors`）。
  - `public record PlanEvent(String title, String description, String appName, String icon, List<Map<String, Object>> nodes, List<Map<String, Object>> startInputs)`：`Map<String, Object> toMap()`（键序 `title, description, app_name, icon, nodes, start_inputs`）。
  - `public final class StageJsonException extends RuntimeException`：`public final String stage` 字段；构造器 `(String stage, String detail)`，消息 = `stage + " JSON invalid: " + detail`。`StageSchemaException` 同理，消息 = `stage + " schema invalid: " + detail`。
- Consumes: 无。

- [ ] **Step 1: 写失败的测试**

```java
class GenerateResultTest {
    private static JsonNode json(String text) {                    // Jackson 2.17.3 的 readTree(String) 抛受检异常，实现时用 try/catch 包成 UncheckedIOException
        return JSON.readTree(text);
    }

    @Test void emptyResultCarriesTheAdminSkeleton() {
        GenerateResult r = GenerateResult.empty();
        assertEquals("", r.appName()); assertEquals("", r.icon()); assertEquals("", r.message());
        assertEquals("", r.error()); assertTrue(r.errors().isEmpty());
        assertEquals(json("{\"nodes\":[],\"edges\":[],\"global_config\":{\"history_config\":{\"history_switch\":false,\"history_max_round\":5},"
                + "\"variable_config\":{\"conversation_params\":[]}}}"), JSON.valueToTree(r.config()));
    }
    @Test void withErrorsJoinsDetailsWithSemicolons() {
        GenerateResult r = GenerateResult.empty().withErrors(List.of(
                GenerateError.of(ErrorCode.MISSING_START, "a"), GenerateError.of(ErrorCode.GRAPH_CYCLE, "b", "n1")));
        assertEquals("a; b", r.error()); assertEquals(2, r.errors().size());
        assertFalse(r.errors().get(0).toMap().containsKey("node_id"));
        assertEquals("n1", r.errors().get(1).toMap().get("node_id"));
        assertEquals("GRAPH_CYCLE", r.errors().get(1).toMap().get("code"));
        assertNull(GenerateError.of(ErrorCode.EMPTY_PLAN, "x", "").nodeId());
    }
    @Test void toMapUsesTheEnvelopeKeys() {
        assertEquals(List.of("config", "app_name", "icon", "message", "error", "errors"),
                new ArrayList<>(GenerateResult.empty().toMap().keySet()));
        assertEquals(List.of("title", "description", "app_name", "icon", "nodes", "start_inputs"),
                new ArrayList<>(new PlanEvent("t", "d", "n", "📦", List.of(), List.of()).toMap().keySet()));
    }
    @Test void errorCodeHasTheDifyCodesPlusTheAdminAdditionsInOrder() {
        assertEquals("INVALID_JSON,INVALID_SCHEMA,EMPTY_INSTRUCTION,INSTRUCTION_TOO_LONG,DUPLICATE_NODE_ID,GRAPH_CYCLE,EMPTY_PLAN,"
                + "UNKNOWN_NODE_REFERENCE,INVALID_CONTAINER,UNRESOLVED_REFERENCE,UNKNOWN_TOOL,MISSING_TERMINAL,MISSING_START,DANGLING_EDGE,"
                + "INVALID_BRANCH_HANDLE,INVALID_HTTP_BODY,MODEL_ERROR,MISSING_SUCCESSOR,MULTIPLE_TERMINAL,INVALID_NODE_ID,"
                + "MISSING_DEFAULT_BRANCH,UNWIRED_BRANCH,UNKNOWN_RESOURCE",
                String.join(",", Arrays.stream(ErrorCode.values()).map(Enum::name).toList()));
    }
    @Test void stageExceptionsCarryTheStageAndDifyWording() {
        assertEquals("Planner JSON invalid: Non-object JSON: list", new StageJsonException("Planner", "Non-object JSON: list").getMessage());
        assertEquals("Builder node2 schema invalid: missing 'config' object",
                new StageSchemaException("Builder node2", "missing 'config' object").getMessage());
        assertEquals("Builder node2", new StageSchemaException("Builder node2", "x").stage);
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='GenerateResultTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败（类不存在）。

- [ ] **Step 3: 实现**

- 按 Interfaces 实现六个类型；`withErrors` 返回新的 `GenerateResult`（`error` = 各 `detail` 用 `"; "` 拼接，对应 Dify `_errors_to_str`）；`emptyConfig()` 的 `global_config` 结构来自设计文档 §9.5。
- `ErrorCode` 的前 17 个值与旧工程的 `model/GeneratorTypes.java` 相同（可对照该文件核对顺序与文案），后 6 个是 admin 侧新增的；**不要**把旧文件搬过来，只按 Interfaces 里的顺序与名称新建。

- [ ] **Step 4: 运行测试与全量回归确认通过**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test`
Expected: 全过（原有 2201 个用例仍然全过；本任务的测试块是 5 个用例，所以全量为 2206）。

- [ ] **Step 5: 提交**

```bash
git add -A generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator
git commit -m "feat(admin): add result envelope, plan event, error codes and stage exceptions"
```

---

### Task 2: LLM 客户端

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/llm/{LlmClient,OpenAiCompatClient,LlmException,TransientLlmException,PermanentLlmException}.java`（`llm` 包在本模块里是新包，五个文件全部新建）
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/llm/OpenAiCompatClientTest.java`

**参考**：旧工程有同名骨架（`llm/LlmClient.java` 26 行、`OpenAiCompatClient.java` 101 行、两个异常类各 16 行），可按需对照其 HTTP 调用写法；但**不要照抄**：旧实现里有一条"模型名含 glm 就写入 `thinking: disabled`"的分支，本任务要删掉（见 Step 3 最后一条）。

**Interfaces:**
- Produces:
  - `LlmClient`：嵌套 `record Message(String role, String content)`（新增 `static Message system(String content)`、`static Message user(String content)`；`toMap()` 返回 `LinkedHashMap`，键序 `role`、`content`）；嵌套 `record LlmResponse(String text, long promptTokens, long completionTokens, String finishReason)`（保留三参构造器，`finishReason` 为 `null`）；`String model()`；`LlmResponse chat(List<Message> messages, Map<String, Object> params)`。
  - `public class LlmException extends RuntimeException`；`TransientLlmException`、`PermanentLlmException` 改为继承它（保留现有两个构造器）。
  - `OpenAiCompatClient`：构造器 `OpenAiCompatClient(String baseUrl, String apiKey, String model)`（连接超时 10s、请求超时 300s）与 `OpenAiCompatClient(String baseUrl, String apiKey, String model, Duration connectTimeout, Duration requestTimeout)`。
- Consumes: 无。
- 约束：本任务只新建 `llm` 包，不碰别的包。四个构造器/记录的要求见 Interfaces（`LlmResponse` 的三参构造器是给 `finishReason` 缺省用的）。

- [ ] **Step 1: 写失败的测试**

用 JDK 自带的 `com.sun.net.httpserver.HttpServer` 起一个临时端口的服务（`@BeforeAll` / `@AfterAll`），按测试设置的状态码、响应体、应答前的延迟来应答，并记录收到的请求路径、请求体、`Authorization` 头。辅助方法：`reply(int status, String body)`、`client(String path)`（密钥固定为 `secret-key`、模型 `m`）、`chat()`（发一条 user 消息，参数为空）、`tree(String)`。
```java
@Test void sendsAnOpenAiCompatibleChatCompletion() {
    reply(200, "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"{\\\"a\\\": 1}\"},\"finish_reason\":\"stop\"}],"
            + "\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":3}}");
    LlmClient.LlmResponse r = client("/v1").chat(List.of(LlmClient.Message.system("s"), LlmClient.Message.user("u")), Map.of("temperature", 0.2));
    assertEquals("{\"a\": 1}", r.text()); assertEquals(5, r.promptTokens()); assertEquals(3, r.completionTokens()); assertEquals("stop", r.finishReason());
    assertEquals("/v1/chat/completions", lastRequestPath());
    assertEquals(tree("{\"model\":\"m\",\"messages\":[{\"role\":\"system\",\"content\":\"s\"},{\"role\":\"user\",\"content\":\"u\"}],"
            + "\"stream\":false,\"temperature\":0.2}"), tree(lastRequestBody()));
    assertEquals("Bearer secret-key", lastAuthorizationHeader());
}
@Test void nullContentBecomesEmptyText() {
    reply(200, "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":null},\"finish_reason\":\"length\"}],\"usage\":{}}");
    LlmClient.LlmResponse r = chat();
    assertEquals("", r.text()); assertEquals(0, r.promptTokens()); assertEquals(0, r.completionTokens()); assertEquals("length", r.finishReason());
}
@Test void statusCodesFollowTheZhipuaiPluginMapping() {
    // 瞬态 = 限流 + 服务不可用（GLM 插件 _transform_invoke_error 的 429 / >=500 两支）。
    for (int status : new int[]{429, 500, 501, 502, 503}) {
        reply(status, "{\"error\":\"x\"}");
        assertThrows(TransientLlmException.class, this::chat, "HTTP " + status);
    }
    // 永久 = 其余状态码，包括 408/409/425 —— 通用 OpenAI 兼容插件会把所有非 200 抛成基类 InvokeError，
    // 那等于全都不重试；GLM 插件只认 429 与 >=500，所以这里贴 GLM（见 docs/reference/dify-plugins/README.md）。
    for (int status : new int[]{400, 401, 403, 404, 408, 409, 422, 425}) {
        reply(status, "{\"error\":\"x\"}");
        assertThrows(PermanentLlmException.class, this::chat, "HTTP " + status);
    }
}
@Test void ioProblemsAreTransient() {
    replyLater(200, 400, okBody("late"));                 // 400ms 后才应答
    assertThrows(TransientLlmException.class,
            () -> new OpenAiCompatClient(baseUrl(), "secret-key", "m", Duration.ofMillis(500), Duration.ofMillis(150)).chat(oneUserMessage(), Map.of()));
    assertThrows(TransientLlmException.class,
            () -> new OpenAiCompatClient("http://127.0.0.1:1/v1", "secret-key", "m", Duration.ofMillis(500), Duration.ofMillis(500)).chat(oneUserMessage(), Map.of()));
    reply(200, "");                                   // 200 但响应体为空：Dify 抛基类 InvokeError，不重试
    assertThrows(PermanentLlmException.class, this::chat);
    reply(200, "[]");                                 // 200 但不是 JSON 对象，同样不重试
    assertThrows(PermanentLlmException.class, this::chat);
}
@Test void apiKeyNeverAppearsInExceptions() {
    reply(401, "{\"error\":\"rejected token secret-key\"}");
    PermanentLlmException e = assertThrows(PermanentLlmException.class, this::chat);
    assertFalse(String.valueOf(e.getMessage()).contains("secret-key")); assertTrue(e.getMessage().contains("401"));
    assertTrue(e.getMessage().contains("rejected token ***"));
}
@Test void noProviderSpecificParamsAreAddedSilently() {
    reply(200, okBody("x"));
    client("/v1").chat(oneUserMessage(), Map.of("max_tokens", 1024, "top_p", 0.9));
    JsonNode body = tree(lastRequestBody());
    assertEquals(1024, body.get("max_tokens").intValue()); assertEquals(0.9, body.get("top_p").doubleValue(), 0.0);
    assertNull(body.get("thinking"));                     // 不得像旧骨架那样对 GLM 硬编码关闭思考
}
@Test void trailingSlashInBaseUrlIsTolerated() {
    reply(200, okBody("x"));
    client("/v1/").chat(oneUserMessage(), Map.of());
    assertEquals("/v1/chat/completions", lastRequestPath());
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='OpenAiCompatClientTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败（`Message.system`、`finishReason`、超时构造器不存在）。

- [ ] **Step 3: 实现**

- 请求体 = `LinkedHashMap{model, messages[{role, content}], stream: false}` 之后 `putAll(params)`；`baseUrl` 末尾的 `/` 去掉；端点 `{baseUrl}/chat/completions`。
- 状态码分类（2026-12-22 改为严格贴 Dify，出处见设计文档 §8 与 `docs/reference/dify-plugins/README.md`）：**HTTP 429、HTTP ≥ 500 → `TransientLlmException`**；**其它 ≥ 400 → `PermanentLlmException`**（含 400、401、403、404、408、409、422、425）。异常信息 = `"HTTP " + status + ": " + 响应体前 500 个字符`，写入前把其中出现的密钥替换成 `***`。
- `IOException`（含连接/读取超时、连接被拒）→ `TransientLlmException`；**响应体为空、不是 JSON、或不是 JSON 对象 → `PermanentLlmException`**（Dify 的基类 `InvokeError`，不重试）；`InterruptedException` → 恢复中断标志并抛 `PermanentLlmException("Interrupted")`。
- 只取 `choices[0].message.content`（缺失或 `null` 为 `""`）；`usage` 缺失时两个 token 数为 0；`finish_reason` 缺失为 `null`。
- 删除旧实现里"模型名含 glm 就写入 `thinking: disabled`"的分支。

- [ ] **Step 4: 运行测试与全量回归确认通过**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test`
Expected: 全过。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/llm generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/llm
git commit -m "feat(admin): rebuild the OpenAI-compatible client with Dify-style error classification"
```

---

### Task 3: 响应解析

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/response/ResponseParser.java`
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/text/PyText.java`
- Modify: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/PyStr.java`（仅把类与 `isSpace` 改为 `public`，供复用，避免重复实现同一判定）
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/response/ResponseParserTest.java`

**Interfaces:**
- Produces:
  - `public final class ResponseParser`：`public static Object parse(String text)`；`public static Object parse(String text, Function<String, Object> loader)`；包内可见 `static String stripLeadingThinkEnvelopes(String text)`、`static String splitReasoningSeparated(String text)`。
  - `public final class PyText`：`public static String strip(String s)`、`public static String lstrip(String s)`、`public static String rstrip(String s)`（Python `str.strip` 语义，空白判定调用 `PyStr.isSpace`）。
- Consumes: `JsonRepair.loads`（计划 1）。

- [ ] **Step 1: 写失败的测试**

```java
class ResponseParserTest {
    private static JsonNode parse(String text) { return JSON.valueToTree(ResponseParser.parse(text)); }
    private static JsonNode json(String text) { return JSON.readTree(text); }

    @Test void leadingPairedEnvelopeIsRemoved() {
        assertEquals(json("{\"a\": 1}"), parse("<think><!--dify-deepseek-reasoning-->{\"config\": {}}</think>\n{\"a\": 1}"));
        assertEquals(json("{\"nodes\": []}"), parse("<think>plan: {\"x\": 1}</think>\n\n```json\n{\"nodes\": []}\n```"));
        assertEquals(json("{\"k\": \"v\"}"), parse("<think>first</think><think>second</think>{\"k\": \"v\"}"));
        assertEquals(json("{\"k\": \"v\"}"), parse("  <THINK kind=\"x\">y</THINK>\n{\"k\": \"v\"}"));
    }
    @Test void unclosedEnvelopeMeansThereIsNoAnswer() {
        assertEquals(json("\"\""), parse("<think><!--dify-deepseek-reasoning-->{\"a\": 1}"));
        assertEquals(json("\"\""), parse("<think>unclosed {\"a\": 1}"));
        assertEquals(json("\"\""), parse("<think>\n\n</think>\n\n"));
        assertEquals(json("\"\""), parse("<think>a</think>   "));
    }
    @Test void tagsInsideTheAnswerArePreserved() {
        assertEquals(json("{\"title\": \"<think>Announcement label</think>\", \"n\": 1}"), parse("{\"title\": \"<think>Announcement label</think>\", \"n\": 1}"));
        assertEquals(json("{\"a\": 1}"), parse("<thinkish>{\"a\": 1}</thinkish>"));          // 不是 think 开标签，整段照常修复
        assertEquals(json("{\"a\": 1}"), parse("<think>a</think>{\"a\": 1}<think>b</think>"));
    }
    @Test void dirtyAnswersGoThroughJsonRepair() {
        assertEquals(json("{\"a\": [1, 2], \"b\": {\"c\": true}}"), parse("```json\n{\"a\": [1, 2], \"b\": {\"c\": true}}\n```"));
        assertEquals(json("{\"a\": 1}"), parse("Here you go:\n{\"a\": 1}\nHope it helps."));
        assertEquals(json("{\"a\": 1}"), parse("{'a': 1}"));
        assertEquals(json("[1, 2]"), parse("[1, 2]"));
        assertEquals(json("\"\""), parse("")); assertEquals(json("\"\""), parse("   ")); assertEquals(json("null"), parse("null"));
    }
    @Test void nonBreakingSpaceBeforeEnvelopeIsStrippedLikePython() {
        assertEquals(json("{\"a\": 1}"), parse(" <think>x</think> {\"a\": 1}"));
        assertEquals(json("{\"a\": 1}"), parse("<think> x</think> {\"a\": 1}"));
    }
    @Test void injectedLoaderSeesOnlyTheAnswer() {
        List<String> seen = new ArrayList<>();
        Object result = ResponseParser.parse("<think>r</think> {\"a\": 1}", t -> { seen.add(t); return Map.of("a", 1); });
        assertEquals(List.of("{\"a\": 1}"), seen); assertEquals(json("{\"a\": 1}"), JSON.valueToTree(result));
    }
    @Test void pyTextStripsPythonWhitespace() {
        assertEquals("x", PyText.strip("   x\t\n")); assertEquals("x ", PyText.lstrip(" x ")); assertEquals(" x", PyText.rstrip(" x "));
        assertEquals("", PyText.strip("   ")); assertEquals("", PyText.strip(""));
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='ResponseParserTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败（类不存在）。

- [ ] **Step 3: 实现**

- `stripLeadingThinkEnvelopes` 逐句对应 `services/workflow_generator_response.py:22-35`：`answer = PyText.lstrip(text)`；只要 `answer.toLowerCase().startsWith("<think")`：找第一个 `</think>`（不分大小写）；信封 = 到闭合标签末尾的子串（找不到则整段）；`splitReasoningSeparated(envelope)` 非空 → `break`；没有闭合标签 → `answer = ""` 并 `break`；否则 `answer = PyText.lstrip(answer.substring(closing.end()))`。
- `splitReasoningSeparated` 逐句对应 graphon `reasoning.py:186-202`，只返回 `clean_text`：`_THINK_PATTERN` = `<think(?:\s[^<>]{0,512})?>(.*?)</think>`（`CASE_INSENSITIVE | DOTALL`）；去掉全部匹配；再用 `<think(?:\s[^<>]{0,512})?>(?:(?!</think>)[\s\S])*\z`（`CASE_INSENSITIVE`）找尾部未闭合的块并从其起点截断；最后把 `\n\s*\n` 折叠为 `\n\n` 并 `PyText.strip`。
- `parse(text, loader)` = `loader.apply(stripLeadingThinkEnvelopes(text))`；`parse(text)` = `parse(text, JsonRepair::loads)`。

- [ ] **Step 4: 运行测试与全量回归确认通过**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test`
Expected: 全过。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/PyStr.java
git commit -m "feat(admin): port Dify's workflow-generator response parsing"
```

---

### Task 4-1: 调用器、重试预算与参数钳制

> 覆盖说明（2026-12-22）：任务 4-1 的测试块之外，控制者另加了 4 条用例（`ed8ecb1cb`），钉住测试块没覆盖的行为：`params` 原样转发（含 `null`）、注入解析器抛出未特别处理的异常时算解析失败且文案只带类名、`validate` 抛出非 schema 异常时原样穿出、提供方错误穿过解析层不被计入解析失败。审查者列出的另外几处仍是空白（六条日志模板的文案、`requestedMaxTokens` 分支、`sleeper == null` 的默认、`MODEL_ERROR` 这个第三分支），Dify 自己也没移植对应的日志测试，属已知范围选择。

> 2026-12-22 拆分：原「任务 4」一分为二。本任务只做调用器、重试预算与参数钳制；`PyRepr` 与 `PlannerContract` 挪到下面的「任务 4-2」，原因是旧骨架的 `PlannerContract` 文案与 Dify 并不一致（用 Java 的 `Map.toString()` 代替 Python 的 `repr`，还把 `malformed edge entry` 一支并进了别的分支），照搬会违背本计划的全局约束「错误文案里实际输出给用户的部分保持一致」，而修它需要一个 Python `repr` 的实现。

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/invoke/{LlmInvoker,Sleeper,ParamClamp}.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/invoke/{LlmInvokerTest,ParamClampTest}.java`

**Interfaces:**
- Consumes: 任务 2 的 `LlmClient`、任务 3 的 `ResponseParser`、任务 1 的 `ErrorCode` 与阶段异常；计划 1 的 `JsonRepairException`。
- Produces:
  - `@FunctionalInterface public interface Sleeper { void sleep(long millis) throws InterruptedException; }`，`Sleeper DEFAULT = Thread::sleep`。
  - `public final class LlmInvoker`：
    - `public static final int INVOKE_MAX_ATTEMPTS = 3`；`public static final long[] INVOKE_BACKOFF_MILLIS = {500, 1500}`；`public static final String JSON_RETRY_HINT`（Dify `_JSON_RETRY_HINT` 原文）。
    - `public static LlmClient.LlmResponse invokeWithRetry(LlmClient llm, List<LlmClient.Message> messages, Map<String, Object> params, String stage, Sleeper sleeper)`
    - `public static Map<String, Object> invokeAndParseJson(LlmClient llm, List<LlmClient.Message> messages, Map<String, Object> params, String stage, Consumer<Map<String, Object>> validate, Function<String, Object> parser, Sleeper sleeper)`（`validate` 可为 `null`；`parser` 为 `null` 时用 `ResponseParser::parse`）
    - `public static ErrorCode stageErrorToEnvelopeCode(RuntimeException e)`
    - `public static String pythonTypeName(Object value)`（`dict` / `list` / `str` / `float` / `int` / `bool` / `NoneType`）
  - `public final class ParamClamp`：`public static Map<String, Object> clampForPlanner(Map<String, Object> params, Number modelMaxTokens)`（可为 `null`）；`public static Map<String, Object> clampForToolRouter(Map<String, Object> params)`。都不修改入参。

- [ ] **Step 1: 写失败的测试**

`LlmInvokerTest` 用一个脚本化的 `ScriptedLlm implements LlmClient`（按调用顺序返回预设响应或抛预设异常；记录每次调用的消息列表 `List<List<Message>> messageLists`；`calls` 计数；`lastMessageOfCall(n)`）和一个把时长记进 `List<Long> delays` 的 `Sleeper`。`msgs()` = 一条 system + 一条 user 消息。
```java
private static final Consumer<Map<String, Object>> REQUIRE_CONFIG_OBJECT = parsed -> {
    if (!(parsed.get("config") instanceof Map)) throw new StageSchemaException("Builder node2", "missing 'config' object");
};

@Test void retriesTransientThenSucceeds() {
    ScriptedLlm llm = new ScriptedLlm().fail(new TransientLlmException("connection reset")).respond("ok");
    assertEquals("ok", LlmInvoker.invokeWithRetry(llm, msgs(), Map.of(), "Planner", sleeper).text());
    assertEquals(2, llm.calls); assertEquals(List.of(500L), sleeper.delays);
}
@Test void givesUpAfterThreeTransientAttempts() {
    ScriptedLlm llm = new ScriptedLlm().alwaysFail(new TransientLlmException("503 from upstream"));
    assertThrows(TransientLlmException.class, () -> LlmInvoker.invokeWithRetry(llm, msgs(), Map.of(), "Planner", sleeper));
    assertEquals(3, llm.calls); assertEquals(List.of(500L, 1500L), sleeper.delays);
}
@Test void doesNotRetryPermanentErrors() {
    ScriptedLlm llm = new ScriptedLlm().alwaysFail(new PermanentLlmException("bad key"));
    assertThrows(PermanentLlmException.class, () -> LlmInvoker.invokeWithRetry(llm, msgs(), Map.of(), "Planner", sleeper));
    assertEquals(1, llm.calls); assertTrue(sleeper.delays.isEmpty());
}
@Test void interruptDuringBackoffRestoresTheFlagAndStops() {
    ScriptedLlm llm = new ScriptedLlm().alwaysFail(new TransientLlmException("x"));
    Sleeper interrupting = millis -> { throw new InterruptedException("boom"); };
    try {
        assertThrows(TransientLlmException.class, () -> LlmInvoker.invokeWithRetry(llm, msgs(), Map.of(), "Planner", interrupting));
        assertTrue(Thread.interrupted());                // 取出并确认中断标志已被恢复
        assertEquals(1, llm.calls);
    } finally { Thread.interrupted(); }
}
@ParameterizedTest(name = "[{index}] {0} then {1} -> {2}") @CsvSource({"[],{},INVALID_SCHEMA", "{},[],INVALID_JSON", "[],[],INVALID_JSON"})
void jsonAndConfigFailuresShareTwoAttempts(String first, String second, String code) {
    ScriptedLlm llm = new ScriptedLlm().respond(first).respond(second);
    RuntimeException e = assertThrows(RuntimeException.class,
            () -> LlmInvoker.invokeAndParseJson(llm, msgs(), Map.of(), "Builder node2", REQUIRE_CONFIG_OBJECT, null, sleeper));
    assertEquals(ErrorCode.valueOf(code), LlmInvoker.stageErrorToEnvelopeCode(e)); assertEquals(2, llm.calls);
}
@Test void invalidConfigCorrectsOnTheSecondAttempt() {
    ScriptedLlm llm = new ScriptedLlm().respond("{}").respond("{\"config\": {\"x\": 1}}");
    Map<String, Object> parsed = LlmInvoker.invokeAndParseJson(llm, msgs(), Map.of(), "Builder node2", REQUIRE_CONFIG_OBJECT, null, sleeper);
    assertEquals(tree("{\"config\": {\"x\": 1}}"), JSON.valueToTree(parsed)); assertEquals(2, llm.calls);
    List<LlmClient.Message> first = llm.messageLists.get(0), second = llm.messageLists.get(1);
    assertEquals(first.size() + 1, second.size()); assertEquals(first, second.subList(0, first.size()));
    LlmClient.Message correction = second.get(second.size() - 1);
    assertEquals("user", correction.role());
    JsonNode feedback = tree(correction.content());
    assertEquals(LlmInvoker.JSON_RETRY_HINT, feedback.get("instruction").asText()); assertEquals("Builder node2", feedback.get("stage").asText());
    assertEquals("INVALID_SCHEMA", feedback.get("code").asText());
    assertEquals("Builder node2 schema invalid: missing 'config' object", feedback.get("detail").asText());
}
@ParameterizedTest(name = "[{index}] {0}") @CsvSource({"[],list", "\"\"\"private-rejected-value\"\"\",str", "3.5,float", "7,int", "true,bool", "null,NoneType"})
void nonObjectDetailUsesPythonTypeNames(String answer, String typeName) {
    ScriptedLlm llm = new ScriptedLlm().respond(answer);
    StageJsonException e = assertThrows(StageJsonException.class,
            () -> LlmInvoker.invokeAndParseJson(llm, msgs(), Map.of(), "Planner", null, null, sleeper));
    assertEquals("Planner JSON invalid: Non-object JSON: " + typeName, e.getMessage()); assertEquals(2, llm.calls);
    assertEquals("INVALID_JSON", tree(llm.lastMessageOfCall(2).content()).get("code").asText());
    assertEquals("Planner JSON invalid: Non-object JSON: " + typeName, tree(llm.lastMessageOfCall(2).content()).get("detail").asText());
}
@Test void rejectedResponseTextIsNeverEchoed() {
    ScriptedLlm llm = new ScriptedLlm().respond("\"private-rejected-value\"");
    StageJsonException e = assertThrows(StageJsonException.class,
            () -> LlmInvoker.invokeAndParseJson(llm, msgs(), Map.of(), "Builder node2", null, null, sleeper));
    String correction = llm.lastMessageOfCall(2).content();
    assertFalse(correction.contains("private-rejected-value")); assertFalse(String.valueOf(e.getMessage()).contains("private-rejected-value"));
    assertTrue(correction.contains("Non-object JSON: str"));
}
@Test void parserExceptionReportsOnlyItsClass() {
    Function<String, Object> throwing = t -> { throw new JsonRepairException("private-parser-response-body"); };
    ScriptedLlm llm = new ScriptedLlm().respond("anything");
    StageJsonException e = assertThrows(StageJsonException.class,
            () -> LlmInvoker.invokeAndParseJson(llm, msgs(), Map.of(), "Builder node2", null, throwing, sleeper));
    assertEquals("Builder node2 JSON invalid: JSON parse failed: JsonRepairException", e.getMessage()); assertEquals(2, llm.calls);
    assertFalse(llm.lastMessageOfCall(2).content().contains("private-parser-response-body"));
}
@Test void emptyAnswerUsesTheCorrectiveRetry() {
    ScriptedLlm llm = new ScriptedLlm().respond("").respond("{\"a\": 1}");
    assertEquals(tree("{\"a\": 1}"), JSON.valueToTree(LlmInvoker.invokeAndParseJson(llm, msgs(), Map.of(), "Planner", null, null, sleeper)));
    assertEquals(2, llm.calls);
}
@Test void validObjectNeedsNoCorrection() {
    ScriptedLlm llm = new ScriptedLlm().respond("{\"a\": 1}");
    assertEquals(tree("{\"a\": 1}"), JSON.valueToTree(LlmInvoker.invokeAndParseJson(llm, msgs(), Map.of(), "Planner", null, null, sleeper)));
    assertEquals(1, llm.calls);
}
```

`ParamClampTest`（移植 `test_clamp_for_planner_*` 与 `test_planner_token_budget.py`）：
```java
@Test void plannerClampLowersHighTemperatureAndKeepsTheRest() {
    Map<String, Object> in = new LinkedHashMap<>(Map.of("temperature", 0.9, "max_tokens", 1024));
    Map<String, Object> out = ParamClamp.clampForPlanner(in, null);
    assertEquals(0.2, (Double) out.get("temperature")); assertEquals(1024, out.get("max_tokens")); assertEquals(0.9, in.get("temperature"));
}
@Test void plannerClampPreservesLowTemperature() {
    assertEquals(0.3, ParamClamp.clampForPlanner(Map.of("temperature", 0.3), null).get("temperature"));
}
@Test void plannerClampInjectsDefaults() {
    assertEquals(0.2, ParamClamp.clampForPlanner(Map.of(), null).get("temperature"));
    assertEquals(16384, ParamClamp.clampForPlanner(Map.of(), null).get("max_tokens"));
}
@ParameterizedTest @CsvSource({"8192.0,8192", "384000.0,16384", "1024.0,1024", "0.5,16384"})
void injectedBudgetRespectsTheModelMaximum(double maximum, int expected) {
    assertEquals(expected, ParamClamp.clampForPlanner(Map.of("temperature", 0.7), maximum).get("max_tokens"));
}
@Test void explicitBudgetAndOtherChoicesArePreserved() {
    Map<String, Object> out = ParamClamp.clampForPlanner(Map.of("max_tokens", 1024, "thinking", true, "reasoning_effort", "high"), 4096.0);
    assertEquals(1024, out.get("max_tokens")); assertEquals(true, out.get("thinking")); assertEquals("high", out.get("reasoning_effort"));
    assertEquals(0.2, out.get("temperature"));
}
@Test void nonNumericTemperatureIsLeftAlone() {
    assertEquals("high", ParamClamp.clampForPlanner(Map.of("temperature", "high"), null).get("temperature"));
}
@Test void toolRouterClampIsFixed() {
    Map<String, Object> in = Map.of("temperature", 0.9, "max_tokens", 1024);
    Map<String, Object> out = ParamClamp.clampForToolRouter(in);
    assertEquals(0.1, (Double) out.get("temperature")); assertEquals(256, out.get("max_tokens")); assertEquals(1024, in.get("max_tokens"));
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test -Dtest='LlmInvokerTest,ParamClampTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败（类不存在）。

- [ ] **Step 3: 实现**

- `invokeWithRetry` ← `runner.py:1106-1155`：`attempt` 从 0 到 2：调用；只捕获 `TransientLlmException`：已是最后一次尝试则抛出它；否则按 `INVOKE_BACKOFF_MILLIS[min(attempt, 1)]` 退避（`sleeper.sleep`；若抛 `InterruptedException` → 恢复中断标志并抛出刚捕获的瞬态异常）。永久异常原样抛出。每次重试记一条 INFO 日志（沿用 Dify 的句子）。
- `invokeAndParseJson` ← `runner.py:1157-1249`：两次尝试；有上一次的错误时在原消息后追加一条 `user` 消息，内容为 `LinkedHashMap{instruction: JSON_RETRY_HINT, stage, code: stageErrorToEnvelopeCode(lastError).name(), detail: lastError.getMessage()}` 的 **Python `json.dumps` 默认格式**——键序 `instruction`、`stage`、`code`、`detail`；分隔符是 `", "` 与 `": "`（**逗号和冒号后各有一个空格**，实测原版消息如此）；非 ASCII 转义成 `\uXXXX`（Python 的 `ensure_ascii=True`）。测试用 JSON 树比较看不出来，但**发给模型的字节与 Dify 不同**，所以实现里要用 Jackson 的 `ObjectMapper` 配 `DefaultPrettyPrinter` 式的分隔符，或等价地手工拼出这个格式；；解析用 `parser.apply(text)`，任何异常 → `StageJsonException(stage, "JSON parse failed: " + e.getClass().getSimpleName())`；结果不是 `Map` → `StageJsonException(stage, "Non-object JSON: " + pythonTypeName(parsed))`；`validate` 抛 `StageSchemaException` 则记为上一次错误；两次都失败抛出最后一次的错误。每次调用记录一条 INFO 日志（阶段、第几次尝试、响应字符数），**不记录响应内容**。
- `stageErrorToEnvelopeCode` ← `runner.py:571-577`。
- `ParamClamp.clampForPlanner` ← `runner.py:3663-3698`：复制入参；`temperature` 缺省补 0.2；**数值**且 > 0.5 则改为 0.2。**`Boolean` 必须算数值**：实测原版 `_clamp_for_planner`，Python 的 `bool` 是 `int` 的子类，所以 `temperature=True`（> 0.5）会被钳成 0.2、`temperature=False` 原样保留（假值不大于 0.5），`isinstance(True, (int, float))` 为真。**Java 里 `Boolean` 不是 `Number`**，所以这条不能靠 `instanceof Number` 实现，必须显式把 `Boolean` 当数值处理（`true` → 0.2、`false` 保持原值）；`max_tokens` 缺省时取 `modelMaxTokens`（非 `null` 且 `1 <= modelMaxTokens < 16384` 时取其整数值）否则 16384；显式给定的 `max_tokens` 原样保留。`clampForToolRouter` ← `:3701-3706`：`temperature` 0.1、`max_tokens` 256。
- 参照旧工程的 `PlannerContract` 新建本模块的 `PlannerContract`（校验规则逐条对照，包名与异常 import 用本模块的）与其 6 个契约测试；旧工程的 `pipeline` 包与 `LlmJsonParserTest` 留在旧工程里（本模块没有这两个东西可删，`LlmJsonParserTest` 的职责由 `LlmInvokerTest` + `ResponseParserTest` 覆盖）。

- [ ] **Step 4: 运行测试与全量回归确认通过**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core test`
Expected: 全过；`generator/invoke`、`generator/planner` 两个新包出现，模块全量通过。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/invoke generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/invoke
git commit -m "feat(admin): port Dify's invoke retry, JSON correction retry and parameter clamps"
```

---

### Task 4-2: PyRepr 与 Planner 契约（从任务 4 拆出）

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/graph/PyRepr.java`（原计划 4a·任务 1 的 `PyRepr` 提前到这里建立；接口在计划 4a 写的 `repr(String)`、`reprList(List)` 之外，再加一个对任意 JSON 值的 `repr(Object)`）
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/generator/planner/PlannerContract.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/PyReprTest.java`、`generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/generator/planner/PlannerContractTest.java`

**为什么需要 PyRepr**：`PlannerContract` 逐句对应 Dify `_validate_planner_schema`（`runner.py:1318-1352`），它的三条错误文案里带 `{node!r}` / `{node_id!r}` / `{edge!r}`，即 Python 的 `repr`：
`malformed node entry: {node!r}`、`node missing non-empty id: {node!r}`、`duplicate node id: {node_id!r}`、`malformed edge entry: {edge!r}`、`edge missing source or target: {edge!r}`、`edge references unknown node: {edge!r}`。
这些文案既进结果信封的 `detail`（给用户看），也进纠正消息的 `detail`（给模型看），所以必须是 Python `repr` 的字节，不能是 Java `Map.toString()`。

**与 Dify 的唯一有意差别**：生成器拥有的标记类型。Dify 检查的是 `("iteration-start", "loop-start")`，本模块按设计文档 §9.1 换成 admin 的四个标记 `IteratorStart`、`IteratorEnd`、`ParallelStart`、`ParallelEnd`（设计文档附录：校验原样、仅替换标记类型）。

**逐句对应的其余细节**（实测 Dify 行为，实现时不得走样）：
- `not isinstance(node, dict) or not node.get("node_type")` 用的是 **Python 真值判断**：`node_type` 为 `123`、非空列表等真值都算合法；只有 `None`、`""`、`0`、`False`、`[]`、`{}` 才算缺失。不能改成「必须是字符串」。
- `not isinstance(edge, dict)` 是**单独一支**（`malformed edge entry`），排在 source/target 检查之前。
- id 的空白判定是 `node_id.strip()`（Python 的空白集，用 `PyText.strip`），不是 `isBlank()`。

期望值由控制者在简报里用 Python 实跑给出。

