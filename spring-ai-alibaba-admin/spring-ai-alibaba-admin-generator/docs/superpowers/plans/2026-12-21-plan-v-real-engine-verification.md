# 实施计划 V：在真实 admin 引擎上验证生成的 workflow JSON

> **构建约定（2026-12-21 迁入 fork 后）**：本模块是 spring-ai-alibaba-admin 的子模块。文中所有 `mvn` 命令都在 fork 的 `spring-ai-alibaba-admin/` 目录下执行，并带 `-pl :<模块>`；源码路径相对该目录下的 `spring-ai-alibaba-admin-generator/`。本文件与设计稿位于 `spring-ai-alibaba-admin-generator/docs/superpowers/`。

**Goal:** 把生成的 workflow JSON 放到真实的 admin 引擎上验证，三层全部自动化：进程内调用 admin 的发布校验、通过本地 admin 接口真实执行、用真实配置校准这套验证本身。

**Spec:** `docs/superpowers/specs/2026-12-21-real-engine-verification-design.md`（用户已同意）。

**已核实的事实**（出处见 `docs/admin-engine-validation-facts.md`；本计划写进去的每个预期值都已实跑或读源码确认）：

- 发布校验是 `WorkflowExecuteManager#checkWorkflowConfig(WorkflowConfig)`（`WorkflowExecuteManager.java:794-809`）。它只用到一个依赖：处理器映射表，键是 `<节点类型>ExecuteProcessor`。22 个处理器都能用 `null` 协作对象构造。
- 28 份导出配置的校准结果：**22 份通过，4 份被引擎拒绝，2 份被预检拦下**。被拦下的 10003、10009 顶层没有 `nodes`——它们其实是 agent 应用的配置，不是工作流；不经预检直接交给引擎时引擎会抛 `NullPointerException`。对照数据库里的状态：已发布的 24 份中 22 份通过、2 份崩溃（都是没有节点的空壳）；1 份草稿通过；被拒的 4 份在数据库里都处于已删除状态。
- 调试运行：`POST /console/v1/apps/workflow/debug/run-task`，请求体 `{"app_id": …, "inputs": […]}`，返回 `data.task_id`。
- 查询结果：`POST /console/v1/apps/workflow/debug/get-task-process`，请求体 `{"task_id": …}`。**任务不存在时 HTTP 仍是 200**，但 `code` 为 500。状态为 `skip` 的节点会被过滤掉，不出现在结果里。
- 任务状态的取值：`executing`（进行中）、`success`、`fail`、`pause`、`stop`。成功时 `task_results[0].node_content` 是 End 节点的输出；失败时 `error_code` / `error_info` 有值。控制台调试的超时是 10 分钟，超时后状态为 `fail`、`error_info` 为 `timeout`。
- 登录：`POST /console/v1/auth/login`，请求体 `{"username": …, "password": …}`，返回 `data.access_token`。之后的请求带请求头 `Authorization: Bearer <token>`。
- 建应用：`POST /console/v1/apps`，请求体 `{"name": …, "type": "workflow", "config": {nodes, edges, global_config}}`。存配置：`PUT /console/v1/apps/{appId}`。删除：`DELETE /console/v1/apps/{appId}`（按 id 的软删除）。
- 端口：admin 后端用默认的 8080（用户 2026-12-21 停掉了占用该端口的容器 `ubuntu-learn-web`，端口已确认可用；`docker start ubuntu-learn-web` 可恢复该容器）。18080 不可用，它是 Nacos 的地址。

## Global Constraints

- 分层：`generator-core` 保持纯 Java（已有 `GeneratorLayeringTest` 把关）。**所有依赖 admin 的代码只放进新模块 `generator-integration`**，包 `com.alibaba.cloud.ai.studio.generator.integration`。
- `generator-integration` 的依赖：`generator-core`（compile）+ `spring-ai-alibaba-admin-server-core`（test scope，因为校验代码在测试和工具里调用；如需在 main 里提供工具类，则改为 compile，由任务 2 决定并在报告里说明理由）。**不**把它加为 server-start 的依赖。
- 不直接写数据库。所有对 admin 的写入都走接口，且只针对本工具创建的、名字带 `saagen-test-` 前缀的应用。删除只按创建时返回的 id。
- 登录密码从环境变量 `SAAGEN_ADMIN_PASSWORD` 读取（用户名默认 `saa`，可用 `SAAGEN_ADMIN_USERNAME` 覆盖）。**不写进代码、文档、日志、提交。** 密码缺失时，需要登录的测试整体跳过（用 `Assumptions.assumeTrue`，并写明原因），不算失败。
- 令牌只放在内存里，不落盘、不打印。任何日志和断言消息里都不得出现密码或令牌。
- 需要 admin 后端的测试默认不运行：只有设置了 `SAAGEN_ADMIN_URL`（例如 `http://localhost:8080`）才运行，否则整体跳过。这样默认构建不需要任何服务。
- 断言消息里不要打印整份配置或完整响应（可能含模型配置），只打印定位需要的字段。
- Maven 参数直接写在命令里，不经 shell 变量、不套 shell 函数。每次验证都要看到 `Tests run: N` 这一行，并与预期数字核对。
- 提交信息用 `type(admin): …`，结尾带 `Co-Authored-By: Claude Code <noreply@anthropic.com>`。只提交新模块目录里的文件；用户工作区里未提交的其它改动不提交、不改动。

## Review Focus

1. 结构预检是否把"引擎会崩溃的情形"都转成了明确错误，且**没有把能通过的配置误判为不通过**（28 份配置上的判定必须与已知结果逐份一致）。
2. 测试工具是否可能删到不是自己创建的应用（只允许按创建返回的 id 删除；删除前再核对一次名字带 `saagen-test-` 前缀）。
3. 密码与令牌是否可能泄漏到日志、断言消息或提交里。
4. 轮询的终止条件是否正确（`task_status` 不是 `executing` 就停），超时是否一定会结束。

---

### Task 1: 建立 integration 模块与进程内校验

**Files:**
- Create: `spring-ai-alibaba-admin-generator/pom.xml`（在 `<modules>` 里加 `generator-integration`）
- Create: `spring-ai-alibaba-admin-generator/generator-integration/pom.xml`
- Create: `generator-integration/src/main/java/com/alibaba/cloud/ai/studio/generator/integration/{EngineValidator,EngineValidationResult}.java`
- Test: `generator-integration/src/test/java/com/alibaba/cloud/ai/studio/generator/integration/{EngineValidatorTest,ExportedConfigsCalibrationTest}.java`

**Interfaces:**
- Consumes: admin core 的 `WorkflowExecuteManager`、`WorkflowConfig`、22 个 `*ExecuteProcessor`；`generator-core`（暂不使用其中的类）。
- Produces:
  - `public final class EngineValidator`：`public EngineValidator()`（用 `null` 协作对象构造 22 个处理器，组装校验器）；`public EngineValidationResult validate(String configJson)`。
  - `public record EngineValidationResult(boolean passed, List<String> errors, boolean engineCrashed)`：`passed` 为真表示 admin 的发布校验通过；`errors` 是每条错误一行（结构预检给出的，或引擎返回的"节点 <id>（<类型>）：<错误>"）；`engineCrashed` 为真表示引擎在校验时抛了异常（此时 `passed` 必为假，`errors` 里有一条说明异常类型）。
  - `static EngineValidationResult structuralPreCheck(String configJson)`：结构预检。公开，便于单独测试。

- [ ] **Step 0: 把预期结果固定下来**

  校准测试的对照表来自实跑，不是推测。28 份配置的已知结果：

  | 结果 | 数量 | 配置编号 |
  |---|---|---|
  | 通过 | 22 | 10000、10001、10002、10004、10005、10006、10007、10010、10011、10013、10014、10015、10016、10017、10018、10019、10020、10021、10024、10025、10026、10027 |
  | 被引擎拒绝（End 节点没有输出） | 3 | 10012、10022、10023 |
  | 被引擎拒绝（插件节点缺入参 `encode`） | 1 | 10008 |
  | 预检拦下（顶层没有 `nodes`） | 2 | 10003、10009 |

  这张表来自探针对 28 份配置的实跑输出（22 + 4 + 2 = 28）。实现时以测试的实际输出为准；如有出入，停下来报告，不要改表来凑数。

- [ ] **Step 1: 写失败的测试**

`ExportedConfigsCalibrationTest`（用 28 份导出配置校准）：

```java
// 对照表：28 份从本地 admin 数据库导出的真实配置，admin 发布校验对它们的判定已实跑确认
private static final Set<Integer> PASSES = Set.of(10000, 10001, 10002, 10004, 10005, 10006, 10007, 10010, 10011, 10013,
        10014, 10015, 10016, 10017, 10018, 10019, 10020, 10021, 10024, 10025, 10026, 10027);
private static final Map<Integer, String> REJECTED = Map.of(10012, "[output] is empty", 10022, "[output] is empty",
        10023, "[output] is empty", 10008, "input param [encode] is empty or is illegal");
private static final Set<Integer> CRASHES = Set.of(10003, 10009);

@Test
void everyExportedConfigGetsItsKnownVerdict() {
    EngineValidator validator = new EngineValidator();
    for (int id = 10000; id <= 10027; id++) {
        EngineValidationResult result = validator.validate(exported(id));
        if (PASSES.contains(id)) {
            assertTrue(result.passed(), () -> "config " + id + " should pass: " + result.errors());
        }
        else if (REJECTED.containsKey(id)) {
            assertFalse(result.passed(), "config " + id + " should be rejected");
            String expected = REJECTED.get(id);
            assertTrue(result.errors().stream().anyMatch(e -> e.contains(expected)),
                    () -> "config " + id + " should report " + expected + " but reported " + result.errors());
        }
        else {
            assertFalse(result.passed(), "config " + id + " should not pass");
            assertTrue(result.engineCrashed(), "config " + id + " is the engine-crash case: " + result.errors());
        }
    }
}
```

`EngineValidatorTest`（预检与崩溃处理的边界）：

```java
@Test void emptyNodeListIsReportedNotCrashed() {
    EngineValidationResult r = EngineValidator.structuralPreCheck("{\"nodes\": [], \"edges\": [], \"global_config\": {}}");
    assertFalse(r.passed());
    assertTrue(r.errors().stream().anyMatch(e -> e.contains("nodes")));
}
@Test void configWithoutNodesKeyIsReported() {
    EngineValidationResult r = EngineValidator.structuralPreCheck("{\"edges\": [], \"global_config\": {}}");
    assertFalse(r.passed());
}
@Test void invalidJsonIsReported() {
    EngineValidationResult r = EngineValidator.structuralPreCheck("{not json");
    assertFalse(r.passed());
    assertTrue(r.errors().stream().anyMatch(e -> e.contains("JSON")));
}
@Test void unknownNodeTypeIsReportedWithItsId() {
    EngineValidationResult r = new EngineValidator()
        .validate("{\"nodes\": [{\"id\": \"Foo_abcd\", \"type\": \"Foo\", \"config\": {}}], \"edges\": [], \"global_config\": {}}");
    assertFalse(r.passed());
    assertTrue(r.errors().stream().anyMatch(e -> e.contains("Foo_abcd")));
}
@Test void missingMandatorySectionIsReported() {
    // Judge 节点没有 branches：引擎在这里会空指针
    String config = "{\"nodes\": [{\"id\": \"Judge_abcd\", \"type\": \"Judge\", \"config\": {\"node_param\": {}}}], \"edges\": [], \"global_config\": {}}";
    assertFalse(new EngineValidator().validate(config).passed());
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-integration -q test -Dtest='EngineValidatorTest,ExportedConfigsCalibrationTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 编译失败（类不存在）。

- [ ] **Step 3: 实现**

  1. `generator-integration/pom.xml`：父为 `spring-ai-alibaba-admin-generator`，依赖 `generator-core`（compile）与 `spring-ai-alibaba-admin-server-core`（test）。**不声明任何版本号**（由 admin 父 pom 管理）。JAX-RS / Spring 相关依赖不引入。
  2. 父 pom 的 `<modules>` 加入 `generator-integration`。
  3. `EngineValidator`：
     - 构造：用反射或逐个 `new` 构造 22 个处理器，协作对象传 `null`。键是 `类名`（如 `LLMExecuteProcessor`）。`new WorkflowExecuteManager(processors, null, null, null)`。
     - `validate`：先 `structuralPreCheck`；预检不通过直接返回（`engineCrashed=false`）。然后用 `JsonUtils.fromJson(json, WorkflowConfig.class)` 解析，再调 `checkWorkflowConfig`。把每个未通过节点的 `errorInfos` 整理成"节点 <nodeId>（<nodeType>）：<错误，分号分隔>"。引擎抛出 `Throwable` 中除 `VirtualMachineError` 以外的异常时，返回 `engineCrashed=true`，错误信息只含异常类名，**不含配置内容**。
     - `structuralPreCheck` 用 Jackson 解析成树（不用 admin 的类）。规则只有下面几条，全部来自实测，**不要凭想象扩充**：
       - JSON 不合法 → "不是合法的 JSON"。
       - 顶层不是对象、没有 `nodes`、或 `nodes` 不是数组 → "缺少 nodes"。
       - `nodes` 是空数组 → "nodes 为空"（实测：已发布的空壳配置 10003、10009 正是这种，引擎在这里空指针）。
       - 节点的 `type` 缺失，或不在 22 种有处理器的类型里（`AppCustom`、`AgentGroup` 没有处理器）→ "节点 <id> 的类型 <type> 没有对应的处理器"。
       - 节点没有 `node_param` 对象 → "节点 <id>（<type>）缺少 node_param"。**实测**：10 种类型在缺少 `node_param` 时引擎崩溃；给一个空的 `node_param: {}` 后其中 7 种（API、Classifier、Iterator、LLM、ParameterExtractor、Retrieval、Script）会恢复正常并给出准确的字段级错误，所以这类节点只需保证 `node_param` 存在，缺什么字段交给引擎去报。
       - `Judge`、`VariableAssign`、`VariableHandle` 的 `node_param` 是空对象 → "节点 <id>（<type>）的 node_param 为空"。**实测**：这 3 种即使给了空对象仍然崩溃（分别为缺 `branches`、`inputs`、`type`）。
     - 预检只负责"不让引擎崩溃"；字段缺什么由引擎自己报，这样错误信息最准确。
  4. 测试里读取 28 份配置：从模块的 `docs/admin-db-snapshot/application_version/<id>.json` 读。用"从类路径位置向上找到含 `docs/` 的模块目录"的方式定位（与 `GeneratorLayeringTest` 相同的做法）。

- [ ] **Step 4: 运行测试确认通过**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-integration test -Dtest='EngineValidatorTest,ExportedConfigsCalibrationTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 全过；`Tests run: 6, Failures: 0, Errors: 0, Skipped: 0`（`EngineValidatorTest` 5 个 + `ExportedConfigsCalibrationTest` 1 个）。

- [ ] **Step 5: 全量构建确认没有影响别的模块**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-integration,:spring-ai-alibaba-admin-generator-core test`
Expected: 两个模块全过；core 模块仍是 `Tests run: 51`；integration 模块 `Tests run: 8`。另跑一次 `mvn -o compile`（整个 admin 反应堆）确认 `BUILD SUCCESS`。

- [ ] **Step 6: 提交**

```bash
git add spring-ai-alibaba-admin/spring-ai-alibaba-admin-generator
git commit -m "feat(admin): add the generator integration module with in-process engine validation"
```

---

### Task 2: 命令行校验工具

**Files:**
- Create: `generator-integration/src/main/java/com/alibaba/cloud/ai/studio/generator/integration/ValidateConfigCli.java`

**Interfaces:**
- Consumes: 任务 1 的 `EngineValidator`。
- Produces: `public final class ValidateConfigCli`，`main(String[] args)`：参数 `<config.json> [<config.json> …]`；全部通过时退出码 0，否则 1。每个文件输出一行 `<文件名>: 通过` 或 `<文件名>: 未通过`，未通过的随后缩进列出错误行。

- [ ] **Step 1: 写失败的测试**

```java
@Test void exitCodeIsZeroWhenAllPassAndOneOtherwise() throws Exception {
    Path pass = Files.createTempFile("cfg-pass", ".json");
    Files.writeString(pass, exported(10000));
    Path fail = Files.createTempFile("cfg-fail", ".json");
    Files.writeString(fail, exported(10012));
    assertEquals(0, ValidateConfigCli.run(new String[] { pass.toString() }));
    assertEquals(1, ValidateConfigCli.run(new String[] { fail.toString() }));
    assertEquals(1, ValidateConfigCli.run(new String[] { pass.toString(), fail.toString() }));
}
```
（`run` 是包内可见的方法，返回退出码；`main` 调用它并 `System.exit`。测试调 `run`，不调 `main`。）

- [ ] **Step 2–4: 实现、运行、通过**

  实现 `run`：逐个读文件、调 `EngineValidator.validate`、输出。文件读不到时输出一行错误并计为未通过。

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-integration test -Dtest='ValidateConfigCliTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: `Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`。

- [ ] **Step 5: 提交**

```bash
git commit -m "feat(admin): add a command-line validator for workflow configs"
```

---

### Task 3: admin 接口客户端（登录、建应用、存配置、调试运行、清理）

**Files:**
- Create: `generator-integration/src/main/java/com/alibaba/cloud/ai/studio/generator/integration/admin/{AdminClient,AdminApiException}.java`

**Interfaces:**
- Consumes: 本地 admin 的 HTTP 接口。
- Produces:
  - `public final class AdminClient implements AutoCloseable`：`AdminClient(String baseUrl)`；`void login(String username, char[] password)`；`String createWorkflowApp(String name, String configJson)` 返回 appId；`void updateConfig(String appId, String configJson)`；`String runDebug(String appId, Map<String, Object> inputs)` 返回 taskId；`JsonObject getTaskProcess(String taskId)`；`void deleteApp(String appId)`；`close()`。
  - 传输层用 JDK 自带的 `java.net.http.HttpClient` 与 Jackson，**不引入新的依赖**。
  - 响应统一处理：HTTP 非 2xx、或响应体 `code != 200`，都抛 `AdminApiException`（消息里带接口路径与返回的 `message`，**不带请求体和令牌**）。

- [ ] **Step 1: 写失败的测试**

  这一组测试需要后端，用 `SAAGEN_ADMIN_URL` 控制：没有这个环境变量就整体跳过。

```java
// 需要 admin 后端：export SAAGEN_ADMIN_URL=http://localhost:8080 SAAGEN_ADMIN_PASSWORD=…
static AdminClient client() {
    Assumptions.assumeTrue(System.getenv("SAAGEN_ADMIN_URL") != null,
        "set SAAGEN_ADMIN_URL to run tests against a local admin backend");
    AdminClient c = new AdminClient(System.getenv("SAAGEN_ADMIN_URL"));
    c.login(System.getenv().getOrDefault("SAAGEN_ADMIN_USERNAME", "saa"), System.getenv("SAAGEN_ADMIN_PASSWORD").toCharArray());
    return c;
}

@Test void createsRunsAndDeletesATestApp() {
    try (AdminClient c = client()) {
        String appId = c.createWorkflowApp("saagen-test-" + UUID.randomUUID(), PASSING_CONFIG);
        try {
            JsonObject first = c.getTaskProcess("no-such-task");
            // 任务不存在：HTTP 200 但 code=500，不能当成成功
            assertEquals(500, first.get("code").getAsInt());
            String taskId = c.runDebug(appId, Map.of("query", "hello"));
            JsonObject r = poll(c, taskId);
            assertEquals("success", r.get("data").getAsJsonObject().get("task_status").getAsString());
        }
        finally {
            c.deleteApp(appId);
        }
    }
}
```
  `PASSING_CONFIG` 是一份手写的最小工作流：Start → End，不调用模型，调试必然成功。**它的内容要先写出来并实测能跑通**（见 Step 0）。

- [ ] **Step 0: 启动后端并实测最小工作流**

  1. 启动后端（默认端口 8080，不改任何配置文件）：在 fork 的 `spring-ai-alibaba-admin/spring-ai-alibaba-admin-server-start/` 目录下执行 `SPRING_PROFILES_ACTIVE=local mvn -o spring-boot:run -Dspring-boot.run.arguments=--server.port=8080`，输出重定向到 `/tmp/saagen-admin-backend.log`。等 `GET /console/v1/system/health` 返回 `ok`。
  2. 手写最小工作流 `Start → End`，用接口建一个 `saagen-test-` 应用并调试运行，确认 `task_status=success` 且 `task_results` 非空。把成功的配置原样保存为测试资源 `generator-integration/src/test/resources/minimal-workflow.json`。
  3. 删除这个临时应用。
  4. **后端保持运行**到任务 3、4 完成；完成后端由控制者负责停止（只停止自己启动的那个进程，按进程号）。

- [ ] **Step 2–5: 实现、运行、通过、提交**

Run: `SAAGEN_ADMIN_URL=http://localhost:8080 SAAGEN_ADMIN_PASSWORD=<从环境传入，不要写在命令历史里> mvn -o -pl :spring-ai-alibaba-admin-generator-integration test -Dtest='AdminClientTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 后端运行时 `Tests run: 1, Failures: 0`；不设 `SAAGEN_ADMIN_URL` 时 `Tests run: 1, Skipped: 1`。

实现要点：
- `login` 用 `POST /console/v1/auth/login`，把返回的 `access_token` 存进私有字段；之后的请求加请求头 `Authorization: Bearer <token>`。`password` 参数用完立即把字符数组清零。
- `createWorkflowApp`：`POST /console/v1/apps`，请求体 `{"name": …, "type": "workflow", "config": <配置作为嵌套 JSON 对象>}`；返回 `data`（appId 字符串）。
- `runDebug`：`POST /console/v1/apps/workflow/debug/run-task`，请求体 `{"app_id": …, "inputs": [{"key": "query", "source": "sys", "value": …}]}`；返回 `data.task_id`。
- `getTaskProcess`：`POST /console/v1/apps/workflow/debug/get-task-process`，请求体 `{"task_id": …}`；**返回整个响应体的 `JsonObject`**（含 `code`），由调用方判断，因为"任务不存在"也是 HTTP 200。
- `deleteApp`：`DELETE /console/v1/apps/{appId}`。
- 轮询辅助方法（测试侧）：每 1 秒查一次，最多 120 秒；`task_status` 不是 `executing` 就返回；超时抛断言错误并带上最后一次的 `task_status`。

```bash
git commit -m "feat(admin): add an admin API client for the verification tests"
```

---

### Task 4: 真实执行验证（手写最小工作流跑通）

**Files:**
- Create: `generator-integration/src/test/java/com/alibaba/cloud/ai/studio/generator/integration/RealExecutionSmokeTest.java`

**Interfaces:**
- Consumes: 任务 1 的 `EngineValidator`，任务 3 的 `AdminClient`。
- Produces: 无新接口。

- [ ] **Step 1: 写测试**

```java
// 真实执行：同一份配置先过引擎校验，再导入 admin 真实运行。需要后端（SAAGEN_ADMIN_URL）。
@Test void minimalWorkflowRunsEndToEnd() {
    String config = resource("/minimal-workflow.json");
    assertTrue(new EngineValidator().validate(config).passed(), "must pass engine validation first");
    try (AdminClient c = client()) {
        String appId = c.createWorkflowApp("saagen-test-" + UUID.randomUUID(), config);
        try {
            String taskId = c.runDebug(appId, Map.of("query", "hello"));
            JsonObject r = poll(c, taskId);
            JsonObject data = r.get("data").getAsJsonObject();
            assertEquals("success", data.get("task_status").getAsString(), () -> "task failed: " + data.get("error_info"));
            for (JsonElement e : data.getAsJsonArray("node_results")) {
                JsonObject node = e.getAsJsonObject();
                assertEquals("success", node.get("node_status").getAsString(), () -> "node " + node.get("node_id") + " did not succeed");
            }
            JsonArray results = data.getAsJsonArray("task_results");
            assertFalse(results.isEmpty(), "the End node produced no output");
        }
        finally {
            c.deleteApp(appId);
        }
    }
}
```

- [ ] **Step 2: 验证测试确实会失败（负向对照）**

  临时把断言改成期望 `fail` 之类没有意义的值，确认测试失败后改回——或者更直接：写第二个用例，用一份**引擎校验不通过**的配置（例如 End 节点没有输出），确认它被 `EngineValidator` 拦下、**不会**走到创建应用那一步（用一个计数器或断言 `createWorkflowApp` 未被调用）。

- [ ] **Step 3: 运行、通过**

Run: `SAAGEN_ADMIN_URL=http://localhost:8080 SAAGEN_ADMIN_PASSWORD=… mvn -o -pl :spring-ai-alibaba-admin-generator-integration test -Dtest='RealExecutionSmokeTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: `Tests run: 2, Failures: 0, Errors: 0, Skipped: 0`。

- [ ] **Step 4: 提交**

```bash
git commit -m "test(admin): verify a workflow on the real engine end to end"
```

---

### Task 5: 收尾

- [ ] **Step 1: 默认构建不需要任何服务**

  Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-integration test`
  Expected: 需要后端的测试显示为跳过（`Skipped` 增加），其余全过。

- [ ] **Step 2: 停止自己启动的后端**

  按 PID 停止任务 3 里自己启动的后端进程。**只停自己启动的那个**；`ubuntu-learn-web` 容器和 8080 端口不碰。

- [ ] **Step 3: 更新文档**

  路线图 `docs/superpowers/plans/ROADMAP.md` 里计划 V 标记为完成；在 `docs/admin-engine-validation-facts.md` 末尾追加一节"实测结果"：最小工作流的调试运行返回了什么。

- [ ] **Step 4: 提交**

```bash
git commit -m "docs(admin): real-engine verification complete"
```

---

## 验收标准

1. `mvn -o -pl :spring-ai-alibaba-admin-generator-core,:spring-ai-alibaba-admin-generator-integration test` 全过；不设环境变量时需要服务的测试显示为跳过，而不是失败。
2. 28 份导出配置的判定与已知结果逐份一致。
3. 手写的最小工作流在本地 admin 里真实运行成功，End 节点有输出；测试应用运行后被删除。
4. 整个 admin 反应堆 `mvn -o compile` 成功；server-start 的依赖树里没有新模块。

## 风险与对策

| 风险 | 对策 |
|---|---|
| 后端启动失败（依赖的中间件没运行） | 中间件容器当前都在运行；启动日志在 `/tmp/saagen-admin-backend.log`。失败时把日志末尾写进报告，不猜原因 |
| 端口 8080 被占 | 8080 由用户腾出；若再次被占，可用 `--server.port=<空闲端口>` 启动，不停别人的容器 |
| 登录密码没有传入 | 测试跳过并写明原因，不中断构建 |
| 引擎的类路径很重（admin core 依赖很多） | 只把 admin core 声明为 test 依赖；integration 模块自身不启动 Spring 容器 |
| 调试运行长时间不结束 | 轮询有 120 秒上限；引擎自己的超时是 10 分钟 |

---

## 修订记录

**2026-12-21 初稿。** 写入计划前实测或读源码确认过的事实：发布校验的依赖与 22 个处理器的构造方式、28 份配置的校准结果、调试接口与任务状态的取值（`executing` / `success` / `fail` / `pause` / `stop`）、"任务不存在"时 HTTP 200 + `code=500`、端口 8080 被占用与 18088 空闲。
