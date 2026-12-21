# Admin engine facts for validating generated workflow JSON

Root (all paths below are under it; `File.java:NN` refers to the absolute path in the File Index at the end):
`/Users/chenyaobang/Documents/11_DynamicWorkflow/graph/spring-ai-alibaba/spring-ai-alibaba-admin`

Method: source reading only (no build, no calls to the running admin/MySQL/Redis). Java source under `src/main` was read; `target/` and `~/.m2` were only listed/check-summed.

## Corrections to the premises (read first)

1. `checkWorkflowConfig` is NOT in `WorkflowInnerService`. It is `WorkflowExecuteManager#checkWorkflowConfig` (`WorkflowExecuteManager.java:794-809`). `WorkflowInnerService.java` (402 lines) has no such method.
2. Its only caller is `POST /console/v1/apps/{appId}/publish` (`AppController.java:179-180`). It is not called on create, update, debug run, stream, or the `/api/v1` paths.
3. On the wire, the workflow config is a nested JSON object, not a JSON string: `Application.config` is `Map<String,Object>` (`Application.java:61-62`) and is stored via `JsonUtils.toJson(application.getConfig())` (`AppServiceImpl.java:127-128`, `185-186`, `195-196`).
4. The core jar installed in `~/.m2` (2026-12-17 14:56) is older than the module's `target` jar (2026-12-18 15:33); three classes differ (details in section 5). Installed POMs carry a literal `${revision}` parent version.
5. The builder tables (`account`, `application`, `application_version`, ...) and the default-account seed are in `docker/middleware/init/mysql/agentscope-schema.sql`, not `admin-schema.sql` (which only has dataset/prompt/evaluator/experiment/model_config tables).

---

## 1. Static validation

### 1.1 Signature, kind, return
`WorkflowExecuteManager.java:794`
```java
public ExecuteProcessor.CheckFlowParamResult checkWorkflowConfig(WorkflowConfig appOrchestraConfig)
```
- Instance method on `@Component public class WorkflowExecuteManager` (`:91-92`), non-static. Class has a public constructor (`:102-108`).
- Returns `ExecuteProcessor.CheckFlowParamResult { boolean success; List<CheckNodeParamResult> checkNodeParamResults; }` (`ExecuteProcessor.java:94-109`); `CheckNodeParamResult { boolean success; List<String> errorInfos; String nodeId; String nodeName; String nodeType; }` (`:65-89`). `errorInfos` holds the exact error strings.
- Body (`:795-808`): `success=true`; builds a DAG with the private `constructGraph(WorkflowConfig)` (`:383-390`, only `addVertex`/`addEdge`); then for every node calls `processorMap.get(type + "ExecuteProcessor").checkNodeParam(graph, node)` (`:801-802`, `type` used as-is, no null check); failed node results are appended.

### 1.2 What it throws
The method itself never throws `BizException`. Uncaught runtime exceptions propagate:
- `NullPointerException`: unknown/case-mismatched `type` (map lookup returns null); `nodes`/`edges` null; `node.config` null; `node_param` shape gaps, e.g. `IteratorExecuteProcessor.java:1126` (`iterator_type` missing), `JudgeExecuteProcessor.java:628` (`branches` missing), `VariableAssignExecuteProcessor.java:167` (`inputs` missing), `VariableHandleExecuteProcessor.java:250,255,259` (`type`/`json_params`/`groups` missing).
- `RuntimeException` from `JsonUtils.fromMap` if `node_param` is not convertible (`JsonUtils.java:144-146`).
- jgrapht `IllegalArgumentException` for cycles or edges referencing unknown vertices (`org.jgrapht:jax... jgrapht-core 1.5.2`, `pom.xml:95`) — library behaviour, not verified by running.
- In the deployed instance these all become HTTP 500 `SYSTEM_ERROR`/`InternalError` (`GlobalExceptionHandler.java:143-145,158`), i.e. not distinguishable from a server fault.

The caller converts a `success=false` result into `BizException(ErrorCode.WORKFLOW_CONFIG_ILLEGAL.toError(msg))` (`AppController.java:181-191`) → HTTP 400, `code=400`, string code `"WorkflowConfigInvalid"`, message `"Workflow config is Illegal,please check the config,Node【<nodeName>】have a configuration error：\n<errorInfos joined by ;\n>\n"` (`ErrorCode.java:222-223`). The other code `WORKFLOW_CONFIG_INVALID` (`:218`, 400) is used elsewhere (execution/other controllers), not by publish validation.

### 1.3 What is needed to construct and run it
Constructor (`WorkflowExecuteManager.java:102-108`):
```java
public WorkflowExecuteManager(@Lazy Map<String, AbstractExecuteProcessor> processorMap,
        WorkflowInnerService workflowInnerService, ChatMemory conversationChatMemory, CommonConfig commonConfig)
```
- Only `processorMap` is touched by `checkWorkflowConfig`. The other three are not read by this method. No `@Autowired`/`@Resource` fields in the manager; no static registries.
- `processorMap` is Spring's map of `AbstractExecuteProcessor` beans keyed by bean name; every processor declares its name explicitly, e.g. `@Component("LLMExecuteProcessor")` (`LLMExecuteProcessor.java:85`). So the key is exactly `<type>ExecuteProcessor`, case-sensitive (`LLM`, `API`, `MCP`).
- `@Lazy` exists because `IteratorExecuteProcessor`/`ParallelExecuteProcessor` inject the manager back (`IteratorExecuteProcessor.java:91-97`, `ParallelExecuteProcessor.java:91-105`).
- `WorkflowInnerService` (`WorkflowInnerService.java:54-68`): `@Service`, constructor `(RedisManager redisManager)`; Redis-only.
- `CommonConfig` (`CommonConfig.java:36-107`): plain `@Configuration @Data` with hard-coded defaults, no `@ConfigurationProperties`; `new CommonConfig()` equals the deployed values.
- Base processor constructor (`AbstractExecuteProcessor.java:122-128`): `(RedisManager redisManager, WorkflowInnerService workflowInnerService, ChatMemory conversationChatMemory, CommonConfig commonConfig)`.
- Existing tests instantiate processors outside Spring with null/mocks: `JudgeExecuteProcessorTest.java:74` (`new JudgeExecuteProcessor(null, mock(WorkflowInnerService.class), null, null)`), `StartExecuteProcessorTest.java:69`.

### 1.4 Processor registry and per-node rules
"extra ctor deps" are in addition to the four base args. "input-param check" = `checkInputParams` (`AbstractExecuteProcessor.java:867-884`): every `config.input_params[]` item with `value == null` yields `"input param [<key>] is empty or is illegal"`. Processors without an override use the default `checkNodeParam` (`:853-860`) which always returns success.

| type code | bean / `@Component` line | extra ctor deps | `checkNodeParam` rule (file:lines) |
|---|---|---|---|
| Start | StartExecuteProcessor `:50` | none | none (always success) |
| Input | InputExecuteProcessor `:53` | none | none |
| Output | OutputExecuteProcessor `:59` | none | node_param null → "[nodeParam] is null"; `output` blank → "[output] is empty" (`:235-248`) |
| VariableAssign | VariableAssignExecuteProcessor `:55` | none | `inputs` empty → "No variables added"; `pair.left.value` null → "[<key>] is empty" (`:163-180`) |
| VariableHandle | VariableHandleExecuteProcessor `:49` | none | type=template and `template_content` blank → "Text content is empty"; type=json and `json_params` empty → "No variables added"; type=group and `groups` empty → "Group content is empty" (`:247-265`) |
| AppCustom | no processor exists | — | NPE at manager `:801` |
| AgentGroup | no processor exists | — | NPE at manager `:801` |
| Script | ScriptExecuteProcessor `:64` | SandboxManager | input-param check; `script_content` blank → "[Script] is empty" (`:241-255`) |
| Classifier | ClassifierExecuteProcessor `:82` | ModelExecuteManager | input-param check; `model_config.model_id` blank → "[modelConfig] is missing"; `conditions` empty → "[conditions] is missing;"; non-`default` condition with empty subject → "[conditions.<i>.subject] is missing;" (`:538-575`) |
| LLM | LLMExecuteProcessor `:85` | StudioProperties, ModelExecuteManager, FileManager | `model_config.model_id` blank → "[modelConfig] is missing"; `prompt_content` and `sys_prompt_content` both blank → "[User Prompt] and [System Prompt] are not empty at the same time" (`:360-373`) |
| AppComponent | AppComponentExecuteProcessor `:75` | AppComponentManager | input-param check only (`:321-329`) |
| Judge | JudgeExecuteProcessor `:57` | none | input-param check; per non-default branch: no outgoing edge with `source_handle == <nodeId>_<branchId>` → "There are one or more conditional branches with no subsequent nodes;"; no conditions → "No conditions selected;"; left value null → "The left value is empty;"; operator blank → "Operator not selected;"; right null (unless operator is isTrue/isFalse/isNull/isNotNull) → "The left value is empty;" (`:620-717`) |
| Retrieval | RetrievalExecuteProcessor `:57` | DocumentRetrieverManager | input-param check; `knowledge_base_ids` empty → "[KnowledgeBase] is null" (`:175-189`) |
| API | APIExecuteProcessor `:76` | HttpClientManager | node_param `params[]`/`headers[]` null value → input-param error; `method` not one of post/get/put/delete/patch (case-insensitive) → "only POST/GET/PUT/DELETE/PATCH support" (`:457-481`) |
| Plugin | PluginExecuteProcessor `:57` | ToolExecutionService | input-param check only (`:113-121`) |
| MCP | MCPExecuteProcessor `:61` | McpServerService | input-param check only (`:156-166`) |
| ParameterExtractor | ParameterExtractorExecuteProcessor `:72` | ModelExecuteManager | `model_id` blank → "[modelConfig] is missing"; `instruction` blank → "[instruction] is empty" (`:298-311`) |
| IteratorStart | IteratorStartExecuteProcessor `:49` | none | none |
| Iterator | IteratorExecuteProcessor `:84` | WorkflowExecuteManager | input-param check; `iterator_type=byArray` with empty `input_params` → "input_params is required"; `iterator_type=byCount` with null `count_limit` → "count_limit is required" (`:1117-1139`) |
| IteratorEnd | IteratorEndExecuteProcessor `:51` | none | none |
| ParallelStart | ParallelStartExecuteProcessor `:50` | none | none |
| Parallel | ParallelExecuteProcessor `:84` | WorkflowExecuteManager | input-param check only (`:581-589`) |
| ParallelEnd | ParallelEndExecuteProcessor `:52` | none | none |
| End | EndExecuteProcessor `:62` | OutputExecuteProcessor | node_param null → "[nodeParam] is null"; output_type=text and `text_template` blank → "[output] is empty"; output_type=json and `json_params` empty → "[output] is empty" (`:250-269`) |

All `NodeParam` classes (the per-type `node_param` schema, Jackson `@JsonProperty` names): `APIExecuteProcessor.java:370`, `AppComponentExecuteProcessor.java:335`, `ClassifierExecuteProcessor.java:480`, `EndExecuteProcessor.java:206`, `IteratorExecuteProcessor.java:1145`, `JudgeExecuteProcessor.java:583`, `LLMExecuteProcessor.java:403`, `MCPExecuteProcessor.java:179`, `OutputExecuteProcessor.java:261`, `ParallelExecuteProcessor.java:595`, `ParameterExtractorExecuteProcessor.java:257`, `PluginExecuteProcessor.java:124`, `RetrievalExecuteProcessor.java:130`, `ScriptExecuteProcessor.java:218`, `VariableAssignExecuteProcessor.java:186`, `VariableHandleExecuteProcessor.java:192`. Shared `ModelConfig` (`model_id`, `model_name`, `provider`, `params[]`, `mode`, `vision_config`): `ModelConfig.java:36-64`.

### 1.5 Callers
| Endpoint | File:lines | Behaviour |
|---|---|---|
| `POST /console/v1/apps/{appId}/publish` | `AppController.java:167-196` | If `app.type == AppType.WORKFLOW` (`:175`): loads version `"latest"` (`:176`), `JsonUtils.fromJson(config, WorkflowConfig.class)` (`:177-178`), calls `checkWorkflowConfig` (`:179-180`), throws 400 `WORKFLOW_CONFIG_ILLEGAL` on failure (`:181-191`), then `appService.publishApp(appId)` (`:194`). For `type=basic` the service instead checks `AgentConfig.model_provider`/`model` (`AppServiceImpl.java:342-351`). |

No other caller exists in the four modules (grep over all sources: exactly two hits, the definition and this call).

### 1.6 JSON text → `WorkflowConfig`
Parsing on the server: `JsonUtils.fromJson(String, Class)` (`JsonUtils.java:70-77`) with a private static `ObjectMapper` (`:44`) configured `NON_NULL` inclusion, `FAIL_ON_UNKNOWN_PROPERTIES=false` (`:50`), `findAndRegisterModules()` (`:52`); no naming strategy (`:51` commented out). Unknown keys are silently ignored.

`WorkflowConfig.java` (`@Data`, `:32-33`):
| Property | JSON name | Type | Lines |
|---|---|---|---|
| nodes | `nodes` | `List<Node>` | `:38` |
| edges | `edges` | `List<Edge>` | `:43` |
| globalConfig | `global_config` (`@JsonProperty`) | `GlobalConfig` | `:48-49` |
| GlobalConfig.historyConfig | `history_config` | `HistoryConfig` | `:54-55` |
| GlobalConfig.variableConfig | `variable_config` | `VariableConfig` | `:57-58` |
| VariableConfig.conversationParams | `conversation_params` | `List<CommonParam>` | `:71-72` |
| HistoryConfig.historySwitch | `history_switch` | `Boolean` = false | `:85-86` |
| HistoryConfig.historyMaxRound | `history_max_round` | `Integer` = 5 | `:91-92` |

`Node.java` (`:31-32`): `id`, `name`, `desc`, `type` (String, plain names, `:34-40`), `config` → `NodeCustomConfig` (`:48-61`): `input_params` (`List<InputParam>`, `:52-53`), `output_params` (`List<OutputParam>`, `:55-56`), `node_param` (`Map<String,Object>`, `:58-59`). `InputParam`/`OutputParam extends CommonParam` (`:66-85`; OutputParam adds `properties` `:83`).
`CommonParam.java` (`:28-29`): `key`, `type`, `desc`, `value` (Object), `value_from`, `required` (Boolean), `default_value`.
`Edge.java` (`:28-29`): `id`, `source`, `source_handle` (`:47-48`), `target`, `target_handle` (`:61-62`). Handle convention documented at `:41-46,55-60`: `{nodeId}_{connectionPointId}` when multiple, else `{nodeId}`.

Node type enum `NodeTypeEnum.java:23-31` (`code` is the value used in JSON):
`Start`, `Input`, `Output`, `VariableAssign`, `VariableHandle`, `AppCustom`, `AgentGroup`, `Script`, `Classifier`, `LLM`, `AppComponent`, `Judge`, `Retrieval`, `API`, `Plugin`, `MCP`, `ParameterExtractor`, `IteratorStart`, `Iterator`, `IteratorEnd`, `ParallelStart`, `Parallel`, `ParallelEnd`, `End` (24 values; 22 have processors).

Shape actually written by the official frontend (for reference): node = `{id, name, parent_id, desc, config:{input_params, output_params, node_param}, position, width, height, type}`; edge = `{id, source, target, source_handle, target_handle}` (`frontend/packages/main/src/pages/App/Workflow/utils/transform.ts:37-69`). `position`/`width`/`height`/`parent_id` are not fields of the runtime `Node` and are ignored.

---

## 2. Execution (`WorkflowExecuteManager.java`)

### 2.1 Public methods
| Line | Signature |
|---|---|
| 110 | `public Boolean stopTask(String taskId)` |
| 124-125 | `public TaskRunResponse runTask(ApplicationVersion appVersion, List<TaskRunParam> inputParams, String conversationId, WorkflowContext workflowContext)` |
| 169 | `public String execute(ApplicationVersion applicationVersion, WorkflowContext context)` |
| 183 | `public String execute(String config, WorkflowContext context)` |
| 195 | `public String execute(WorkflowConfig workflowConfig, WorkflowContext context)` |
| 207 | `public String execute(WorkflowContext context)` |
| 256 | `public void syncExecute(WorkflowConfig appOrchestraConfig, WorkflowContext context) throws InterruptedException` |
| 400 | `public DirectedAcyclicGraph<String, Edge> constructGraph(List<Node> nodes, List<Edge> edges)` (adds connectivity checks `:418-445`) |
| 646 | `public WorkflowConfig constructDebugConfig4Fragment(List<Node> nodes, List<Edge> edges)` (mutates the passed lists, adds `Start_1`/`End_1`) |
| 758 | `public Map<String, Object> constructDebugVariables(Map<String, Object> inputMap)` |
| 794 | `checkWorkflowConfig` (section 1) |

### 2.2 Inputs
- `ApplicationVersion` (`ApplicationVersion.java:28-65`): `workspace_id`, `app_id`, `status` (AppStatus), `config` (String), `version`, `description`, `gmt_create`, `gmt_modified`, `creator`, `modifier`.
- `TaskRunParam extends CommonParam` (`TaskRunParam.java:22-27`) plus `source` (`"sys"` → sysMap, anything else → userMap; `:133-144`). A `sys` key named `sys.query` is the usual user query (`debugInit` adds it, `WorkflowController.java:238-244`).
- `WorkflowContext extends RequestContext` (`WorkflowContext.java:49-125`): `appId, taskId, conversationId, taskStatus, taskResult, errorCode, errorInfo, error, invokeSource` (default `"api"`, `:82`), `userMap, sysMap, workflowConfig, variablesMap, nodeResultMap, executeOrderList, usages, stream, version`, plus inherited `requestId, accountId, username, accountType, workspaceId, callerIp`.
- Preconditions: `RequestContextHolder.getRequestContext()` must be non-null on the calling thread (`runTask` `:126`, `stopTask` `:111`); `context.invokeSource` must be a valid `InvokeSourceEnum` name (`:159`, `:512`). `InvokeSourceEnum.java:23-24`: `console` (cached, 600 s timeout), `api` (not cached, 600 s), `async` (cached, 12 h).

### 2.3 How results come back
- All start methods are asynchronous: `execute(WorkflowContext)` generates a task id, caches the context, and submits `syncExecute` to the static pool `ThreadPoolUtils.taskExecutorService` (`:238-245`). `runTask` returns `TaskRunResponse { task_id, conversation_id, request_id }` (`TaskRunResponse.java:29-36`).
- `syncExecute` (`:256-312`) runs a monitor thread that queues executable nodes (`executeMonitorThread` `:323-361`, `canExecute` in `WorkflowInnerService.java:169-236`) and executes each via `nodeExecutorService` → `executeNodeWork` (`:529-625`), which dispatches `processorMap.get(capitalizeFirstLetter(node.getType()) + "ExecuteProcessor").execute(graph, node, context)` (`:602-605`).
- State lives in the in-memory `WorkflowContext` and a Redis copy under key `workflow_task_context_{workspaceId}_{taskId}` (`CacheConstants.java:59`; TTL 1 h, `WorkflowInnerService.java:129,137,146`). Per node: `NodeResult` (`NodeResult.java:32-98`: `node_id, node_name, node_type, node_status, output (JSON string), input, error_code, error_info, error, node_exec_time, usages, is_multi_branch, multi_branch_results, ...`); statuses `success|fail|skip|executing|pause|stop` (`NodeStatusEnum.java:23-24`).
- Streaming is emulated by polling: console SSE polls Redis and emits `ApiTaskMsg` (`WorkflowController.java:599-639`); the `/api/v1` path polls the in-memory context and emits `WorkflowResponse` through a Reactor `Sinks.many().unicast()` (`WorkflowServiceImpl.java:309-361`).
- Stop sets `taskStatus=stop` in the cached context (`:110-122`). Resume only rewrites the Redis copy of the paused Input node result to `executing` (`WorkflowController.java:418-449`); the Input node thread polls Redis every 500 ms for at most `inputTimeout` (5 min) (`InputExecuteProcessor.java:93-117`), so resume works only while the original task thread is alive.
- End detection keys off node id prefixes `End_`/`IteratorEnd_`/`ParallelEnd_` (`:498-502`), and `preCheck` exempts only those prefixes from the "must have a successor" rule (`AbstractExecuteProcessor.java:184-189`).

### 2.4 Injected fields of the manager
| Field | Type | Line |
|---|---|---|
| processorMap | `@Lazy Map<String, AbstractExecuteProcessor>` | 94 |
| workflowInnerService | `WorkflowInnerService` (Redis via `RedisManager`) | 96 |
| conversationChatMemory | `ChatMemory` (impl `ConversationChatMemory`, Redis-backed: `ConversationChatMemory.java:37-50`) | 98 |
| commonConfig | `CommonConfig` (POJO defaults) | 100 |

Static (non-bean) dependencies used during execution: `RequestContextHolder` ThreadLocal (`RequestContextHolder.java:32-55`), `ThreadPoolUtils` static pools 100-200 threads (`ThreadPoolUtils.java:42-69`) wrapped by `RequestContextThreadPoolWrapper` (propagates the request context to worker threads, `:54-67,115-128`), `IdGenerator`, `JsonUtils`, `LogUtils` (SLF4J only, `LogUtils.java:37-49`), `VariableUtils`, `WorkflowContext.deepCopy` (Java serialization, `:132-152`).

### 2.5 Collaborators by processor and external systems
| Collaborator | Used by | External system |
|---|---|---|
| `RedisManager` (Redisson `RedissonClient`, `RedisManager.java:43-57`) | every processor, `WorkflowInnerService`, `ConversationChatMemory`, `TokenManager`, services | Redis |
| `ModelExecuteManager` → `ModelFactory` → `ProviderManager` | LLM, Classifier, ParameterExtractor | MySQL/Redis (provider credential) + OpenAI-compatible HTTP |
| `FileManager` → `OssManager` (`FileManager.java:49-58`) | LLM (vision media) | local storage path / Aliyun OSS |
| `HttpClientManager` (Apache HttpClient, `:66-73`) | API node | arbitrary HTTP endpoints |
| `McpServerService` | MCP node | MCP servers |
| `ToolExecutionService` | Plugin node | plugin/tool runtime |
| `DocumentRetrieverManager` → `VectorStoreFactory`, `ModelFactory`, `KnowledgeBaseService` (`:41-52`) | Retrieval node | Elasticsearch vector store, embedding model HTTP, MySQL |
| `SandboxManager` (`@Resource ScriptEngineManager`, `:59-60`; GraalVM/Nashorn in-process, `:72-99,133-151,205-214`) | Script node | none (in-process engine) |
| `AppComponentManager` → `AppComponentService`, `PluginService`, `@Lazy AgentService`, `WorkflowService` (`:79-93`) | AppComponent node | MySQL + nested execution |
| `WorkflowExecuteManager` (circular) | Iterator, Parallel | nested sub-workflows |
| `AppService`/`AppVersionMapper` (MyBatis-Plus) | controllers, `WorkflowServiceImpl` | MySQL |

### 2.6 Could execution run outside a Spring container? (facts)
- Manager and all 22 processors use constructor injection only (no field injection), and existing unit tests build processors with `null`/Mockito (`JudgeExecuteProcessorTest.java:74`, `StartExecuteProcessorTest.java:69`). `checkWorkflowConfig` needs nothing beyond the processor map.
- Deeper collaborators are field-injected and therefore not constructor-wireable: `ModelExecuteManager.modelFactory` (`@Resource`, `ModelExecuteManager.java:52-53`), `ModelFactory.providerMap/providerManager/observationRegistry/customChatModelConvention` (`@Resource`, `ModelFactory.java:64-75`), `SandboxManager.engineManager` (`:59-60`), `ModelManager` (`:46-50`), `WorkflowServiceImpl` (`:89-99`). `ProviderManager extends ServiceImpl<ProviderMapper, ProviderEntity>` (`ProviderManager.java:52`) needs a DataSource and mapper proxies.
- Hard environmental needs even for a trivial graph: a reachable Redis (or a stand-in `RedisManager`) for context caching, a set `RequestContextHolder` context, and the static thread pools. LLM/Retrieval/API/Plugin/MCP nodes additionally need the field-injected chain above plus provider credentials from the DB. So a container-free execution is plausible only for graphs limited to Start/Input/Output/End/Variable nodes with a faked/real Redis; I found no existing code or test that executes a graph outside Spring.

### 2.7 LLM call
- Interface: Spring AI. `ModelExecuteManager.java:63-64` `public Flux<AgentResponse> stream(String provider, String modelId, Map<String, Object> parameterMap, List<Message> messages)`; it obtains `ChatModel chatModel = modelFactory.getChatModel(provider)` (`:65`) and calls through `ChatClient` (`:101-109`). Messages are Spring AI `SystemMessage`/`UserMessage` built in `LLMExecuteProcessor.innerExecute` (`:118-160`), which blocks on `stream...blockLast()` (`:155-160`).
- Model instance is obtained by **provider** name, not model id: `ModelFactory.getChatModel(String provider)` (`ModelFactory.java:82-94`) → `providerManager.getProviderDetail(provider, false)` for the credential (`:147-156`; blank api key → `BizException INVALID_PARAMS "api key is invalid."`), builds a fresh `OpenAiApi`/`OpenAiChatModel` per call (`:87-93`, comment "only for OpenAI compatible API" `:84-85`). `modelId` is only passed as `OpenAiChatOptions.builder().model(modelId)` (`ModelExecuteManager.java:67`).
- Parameter keys honored (`ModelExecuteManager.java:68-97`): `temperate` (sic, Double → temperature), `max_tokens` (Integer), `top_p`, `presence_penalty`, `frequency_penalty` (Double), `seed` (Integer), `response_format` (String). Other keys are ignored.

---

## 3. REST API (end-to-end path)

Global facts:
- No global prefix: no `server.servlet.context-path`/`spring.mvc.servlet.path` in `application.yml`; `WebConfig.java` adds only an argument resolver (`:21-24`), CORS for all origins (`:26-34`) and static resources (`:36-68`). Local base: `http://localhost:8080` (`Makefile:253`; frontend proxy default `frontend/packages/main/.umirc.ts:185`); docker maps `8080:8080` (`deploy/docker-compose/docker-compose-service.yaml:241`).
- Response envelope `Result<T>` (`Result.java:40-61`): JSON keys `request_id`, `trace_id`, `data`, `code`, `message` (field `success` is `@JsonIgnore` `:53-54`); nulls omitted (`JacksonConfig.java:24`). Success: `code=200`, `message="success"`. Errors: HTTP status = `Error.statusCode`, body `Result{code=<status>, message}` (`GlobalExceptionHandler.java:147-160`); malformed JSON → 400 `InvalidJson` (`:98-117`).
- HTTP object mapper: `JacksonConfig.java:20-31` (`@Primary`, `FAIL_ON_UNKNOWN_PROPERTIES` disabled `:29`, dates as timestamps `:26`).
- Query objects annotated `@ApiModelAttribute` are bound by JSON-converting the query-parameter map (`ApiModelAttributeMethodArgumentResolver.java:61-78`), so parameter names are the JSON property names (`app_id`, `type`, `status`, `name`, `current`, `size`).
- `AppType` JSON values: `"basic"`, `"workflow"` (`AppType.java:38-45`). `AppStatus` JSON values: `"deleted"`, `"draft"`, `"published"`, `"published_editing"` (`AppStatus.java:31-41`).

All endpoints below are synchronous request/response unless marked SSE; "debug run" returns immediately with a task id (execution continues in background).

### a. Create app
| Method & path | File:lines | Request | Response |
|---|---|---|---|
| `POST /console/v1/apps` | `AppController.java:69-86` | body `Application` | `Result<String>` (new appId) |

`Application` fields (`Application.java:38-80`): `app_id` (String), `name` (String; required non-blank, `:76-78`; must be unique in workspace → 400 `AppNameExists`, `AppServiceImpl.java:99-102`), `description`, `type` (AppType; column NOT NULL, `agentscope-schema.sql:44`), `status`, `config` (`Map<String,Object>`; required non-null `AppController.java:80-82`; this is where `{nodes, edges, global_config}` goes), `pub_config` (Map), `icon`, `source` (default "console"), `gmt_create`, `gmt_modified`, `configStr`/`pubConfigStr` (`@JsonIgnore`, derived). Creates app row status `draft` and version `"1"` status `draft` with the config (`AppServiceImpl.java:104-129`).

### b. Create/update version and save config
| Method & path | File:lines | Request | Response |
|---|---|---|---|
| `PUT /console/v1/apps/{appId}` | `AppController.java:94-113` | body `Application` (`name` required non-blank; `config` replaced when non-null) | `Result<Void>` |
| `POST /console/v1/apps/{appId}/copy` | `AppController.java:243-253` | none | `Result<String>` (new appId; copies latest version) |

- `updateApp` (`AppServiceImpl.java:151-228`): if app status is `published` → inserts a NEW version copied from the published one with the new config, status draft, version = n+1 (`:172-191`); otherwise overwrites `config` of the latest version in place (`:193-204`). After publishing, the app becomes `published` (`:358`), so later PUTs create new draft versions. No workflow validation happens here.
- Entity/table: `AppVersionEntity` `@TableName("application_version")` (`AppVersionEntity.java:35-36`; `config` String `:54`; id auto `:39-40`); mapper `AppVersionMapper extends BaseMapper<AppVersionEntity>` (`AppVersionMapper.java:28`); DTO `ApplicationVersion` (fields in 2.2). Writes: `appVersionMapper.insert` (`AppServiceImpl.java:129`, `188`), `appVersionMapper.updateById(latestVersion)` (`:201`).
- Table DDL: `agentscope-schema.sql:62-80` (`config LONGTEXT`, `version VARCHAR(32)`, `status TINYINT`).
- No dedicated "import version" endpoint writes this table. DSL import (g) stores into an in-memory map only (`AppSaverConfiguration.java:32`, `AppMemorySaver.java:29-32,50-53`).

### c. List / lookup
| Method & path | File:lines | Request | Response |
|---|---|---|---|
| `GET /console/v1/apps` | `AppController.java:154-160` | query `AppQuery`: `app_id`, `type` (String), `status` (AppStatus) + `name`, `current` (default 1), `size` (default 10) (`AppQuery.java:29-41`, `BaseQuery.java:42-54`) | `Result<PagingList<Application>>` (`PagingList.java:39-48`: `current,size,total,records`); each `Application.config` = latest version config as object, `pub_config` = published version config (`AppServiceImpl.java:697-716`) |
| `GET /console/v1/apps/{appId}` | `AppController.java:137-147` | path | `Result<Application>` (404 `AppNotFound` if absent) |
| `GET /console/v1/apps/{appId}/versions` | `AppController.java:204-217` | query as above | `Result<PagingList<ApplicationVersion>>` (`records[].config` is the JSON string) |
| `GET /console/v1/apps/{appId}/versions/{version}` | `AppController.java:225-236` | `version` = `"latest"`, `"lastPublished"` or numeric string (`AppServiceImpl.java:420-455`) | `Result<ApplicationVersion>` |

### d. Debug (class prefix `/console/v1/apps`, `WorkflowController.java:105`)
| Method & path | Lines | Request body | Response | Notes |
|---|---|---|---|---|
| `POST .../workflow/debug/init` | 203-254 | `InitRequest { app_id: String, version: String }` (`InitRequest.java:24-27`) | `Result<List<TaskRunParam>>` | Uses version `"latest"`; returns Start node `output_params` (as user params) plus `sys.query` (`:216-246`); errors → 500 `WorkflowDebugInitError` |
| `POST .../workflow/debug/run-task` | 133-150 | `TaskRunRequest { app_id, inputs: List<TaskRunParam>, conversation_id, version }` (`TaskRunRequest.java:30-38`) | `Result<TaskRunResponse { task_id, conversation_id, request_id }>` | Version default `"latest"`; invoke source `console`; no config validation |
| `POST .../workflow/debug/get-task-process` | 162-192 | `ProcessGetRequest { task_id }` (`ProcessGetRequest.java:29-30`) | `Result<ProcessGetResponse { task_id, request_id, conversation_id, task_status, task_results: List<ProcessOutput>, error_code, error_info, task_exec_time, node_results: List<NodeResult> }>` (`ProcessGetResponse.java:31-82`) | Reads Redis; unknown task → `Result.error(WORKFLOW_NODE_DEBUG_FAIL)` (HTTP 200, `code=500`); exceptions → `WORKFLOW_DEBUG_GET_PROCESS_FAIL` |
| `POST .../workflow/debug/resume-task` | 367-460 | `TaskResumeRequest { app_id, task_id, conversation_id, resume_node_id, resume_parent_id, input_params: List<CommonParam> }` (`TaskResumeRequest.java:31-47`) | `Result<TaskResumeResponse { task_id, request_id }>` | See 2.3 for semantics |
| `POST .../workflow/debug/part-graph/run-task` | 471-502 | `TaskPartGraphRequest { app_id, nodes: List<Node>, edges: List<Edge>, input_params: List<CommonParam> }` (`TaskPartGraphRequest.java:33-44`) | `Result<TaskPartGraphResponse { task_id, request_id }>` | Wraps the fragment with synthetic `Start_1`/`End_1`; calls the public `constructGraph(List,List)` so connectivity IS checked here (`:648`) |
| `POST .../workflow/debug/part-graph/stop-task` | 504-511 | `TaskStopRequest { task_id }` (`TaskStopRequest.java:29-30`) | `Result<Boolean>` | Works for any task of the caller's workspace despite the path name |
| `POST .../workflow/{appId}/run_stream` | 524-552 | `ApiTaskRunRequest { inputs: List<TaskRunParam>, conversation_id }` (`ApiTaskRunRequest.java:26-29`) | SSE (`text/event-stream`); each `data` frame is an `ApiTaskMsg` JSON (`ApiTaskMsg.java:30-77`: `event` = `Message`/`Error`/`Paused`/`Finished`, `task_id, conversation_id, node_id, node_name, node_type, node_status, node_msg_seq_id, node_is_completed, text_content, error_code, error_message, pause_data, pause_type`) | No named SSE events (`SseEmitter.send(Object)` only, `:749,761,795,803`). Uses version `"lastPublished"` (`:563`), so the app must be published first |

Open API (API-key auth, `ChatController.java:79`, prefix `/api/v1/apps`):
| Method & path | Lines | Request | Response |
|---|---|---|---|
| `POST /api/v1/apps/workflow/completions` | 156-199 | `WorkflowRequest { app_id, conversation_id, request_id, messages: List<ChatMessage>, stream (default false), draft (default false), input_params: List<TaskRunParam> }` (`WorkflowRequest.java:41-60`) | `stream=false`: raw `WorkflowResponse` JSON string (`WorkflowResponse.java:42-73`: `request_id, conversation_id, task_id, node_id, node_name, node_type, node_status, node_msg_seq_id, node_is_completed, status (completed/failed/in_progress/pause), message, error`); `stream=true`: SSE of `WorkflowResponse` JSON. Loads published config, or draft when `draft=true` (`WorkflowServiceImpl.java:255-267`) |
| `POST /api/v1/apps/workflow/async-completions` | 302-309 | `WorkflowRequest` | `Result<TaskRunResponse>` (version `"lastPublished"`, invoke source `async`, `WorkflowServiceImpl.java:154-160`) |
| `POST /api/v1/apps/workflow/async-results` | 321-399 | `AsyncResultRequest { task_id }` | `Result<AsyncResultResponse { task_id, request_id, conversation_id, task_status, error_code, error_info, task_exec_time, outputs[] { content, node_id, node_name, node_type, node_status } }>` (Output/End nodes only) |
| `POST /api/v1/apps/workflow/stop-completions` | 311-319 | `TaskStopRequest { task_id }` | `Result<Boolean>` |

### e. Publish
| Method & path | File:lines | Request | Response |
|---|---|---|---|
| `POST /console/v1/apps/{appId}/publish` | `AppController.java:167-196` | none | `Result<Void>`; 400 `WorkflowConfigInvalid` with per-node messages when `checkWorkflowConfig` fails |

`AppServiceImpl.publishApp` (`:323-376`): marks the latest non-deleted version `published`, app `published`, refreshes the Redis app cache, rebuilds reference rows via `referService.constructRefers(app)` (`:366-375`; parses the config, `ReferServiceImpl.java:144-181`).

### f. Delete
| Method & path | File:lines | Request | Response |
|---|---|---|---|
| `DELETE /console/v1/apps/{appId}` | `AppController.java:120-130` | none | `Result<Void>`; soft-deletes app and all its versions (`AppServiceImpl.java:235-261`) |

No endpoint to delete a single version was found (AppController exposes only list/get for versions).

### g. DSL import (no auth interceptor covers `/graph-studio/**`)
Mappings live on the interface `DSLAPI.java`, implemented by `DSLController.java:29-32` (`@RequestMapping("graph-studio/api/dsl")`, scanned by the main app).
| Method & path | File:lines | Request | Response |
|---|---|---|---|
| `POST /graph-studio/api/dsl/import` | `DSLAPI.java:81-89` | body `DSLParam { content: String, dialect: String }` (`DSLParam.java:20-26`) | `R<App>` (`R.java:18-26`: `code, msg, data, timestamp`) |
| `POST /graph-studio/api/dsl/import-file` | `DSLAPI.java:91-106` | multipart `file` + query `dialect` | `R<App>` |
| `GET /graph-studio/api/dsl/export/{id}?dialect=` | `DSLAPI.java:53-61` | — | `R<String>` |
| `GET /graph-studio/api/dsl/export-file/{id}?dialect=` | `DSLAPI.java:63-79` | — | octet-stream |

Dialects (`DSLDialectType.java:24-30`): `dify`, `studio` (JSON), `custom`, `saa-agent`; adapters `StudioDSLAdapter`, `DifyDSLAdapter`, `CustomDSLAdapter`, `AgentDSLAdapter` (`.../generator/service/dsl/adapters/`). Studio validation (`StudioDSLAdapter.java:306-324`): `type` must be `workflow` (case-insensitive), `config` non-null and convertible to `WorkflowConfig` with a lenient mapper (`:60-62`). The imported app is saved by `AppMemorySaver` (in-memory, `AppSaverConfiguration.java:25-32`), so this path never writes `application_version` and never runs `checkWorkflowConfig`. The standalone `GeneratorApplication` main class (`GeneratorApplication.java:45-50`) additionally exposes a mock login (`MockLoginController`, `:57-86`); it is excluded from the real app's component scan (`SaaStudioAdmin.java:45-51`).

### h. Health
| Method & path | File:lines | Auth | Response |
|---|---|---|---|
| `GET /console/v1/system/health` | `SystemController.java:81-84` | excluded | plain text `ok` |
| `GET /console/v1/system/global-config` | `SystemController.java:42-62` | excluded | `Result<{ login_method, upload_method }>` |
| `GET /actuator/health` | `application.yml:33-38` (base-path `/actuator`, `show-details: always`); starter dep `spring-ai-alibaba-admin-server-start/pom.xml:255-256`; used by docker healthcheck `docker-compose-service.yaml:275` | none (not matched by any interceptor) | actuator health; exposure includes not configured (default health only) — not verified against a running instance |

---

## 4. Authentication and authorization

- Interceptors (`InterceptorConfig.java:42-51`):
  - `TokenAuthInterceptor` on `/console/v1/**` and `/starter.zip`; excluded: `/console/v1/auth/login`, `/console/v1/auth/refresh-token`, `/console/v1/system/**`, `/swagger-ui/**`, `/v3/api-docs/**`, `/test/**` (`:46-48`).
  - `ApiKeyAuthInterceptor` on `/api/v1/**` (`:50`).
  - No localhost/IP exemption anywhere: `callerIp` is only recorded (`TokenAuthInterceptor.java:107`). Paths outside both patterns (`/actuator/**`, `/graph-studio/api/**`, legacy `/api/**`) have no auth interceptor.
- Console token (`TokenAuthInterceptor.java:64-112`): header `Authorization: Bearer <accessToken>` (prefix constant `ApiConstants.TOKEN_PREFIX = "Bearer"`, `ApiConstants.java:42`); if the header is absent, a request parameter `access_token` is accepted (`:74-76`); wrong prefix or unknown token → HTTP 401, `code=401`, `InvalidAccessToken` (`:77-92,120-133`). Token validation is a Redis lookup `access_token:<token>` → accountId (`TokenManager.java:107-110,155-157`), not signature verification. Tokens are JWTs signed with a random per-process HS256 key (`TokenManager.java:47,82-90`), so they are instance-specific. Default lifetimes: access 7200 s, refresh 2 592 000 s (`JwtConfigProperties.java:33,38`); no override found in the yml files. On success a `RequestContext` is put in the thread-local (`:101-110`).
- Login: `POST /console/v1/auth/login` (`AuthController.java:55-67`), body `LoginRequest { username: String, password: String }` (`LoginRequest.java:26-38`); response `Result<TokenResponse { access_token, refresh_token, expires_in (unix seconds) }>` (`TokenResponse.java:33-53`). Verification: `AccountServiceImpl.login` (`:97-122`) looks up `account` by username and checks `PasswordCryptUtils.match` (`:103`); Argon2id (BouncyCastle; iterations 2, memory 65536 KB, hash 32 B, parallelism 1 — `PasswordCryptUtils.java:31-82`). Failure → 401 `AccountLoginError`; missing default workspace → 404. Refresh: `POST /console/v1/auth/refresh-token` (`AuthController.java:74-82`), body `RefreshTokenRequest { refreshToken }`. Logout: `POST /console/v1/auth/logout` (`:89-98`).
- Where credentials live: table `account` (DDL `agentscope-schema.sql:5-29`; `password VARCHAR(255)` holds the Argon2id hash, `type` `basic|admin`), entity `AccountEntity`. Default account: seeded by `INSERT INTO account` at `agentscope-schema.sql:390-394` (account_id `10000`, username `saa`, type `admin`, status 1; default workspace id `1` via `:397-399`). The plaintext password is documented in `frontend/README.md:93` (username) and `:96` (password) — value deliberately not copied here. Also referenced as build-time env `DEFAULT_USERNAME`/`DEFAULT_PASSWORD` (`frontend/packages/main/.umirc.ts:9-10`). No registration endpoint: `AccountController.createAccount` requires an admin (`AccountServiceImpl.java:313-316,599-608`).
- Workspace scoping: every app/version query filters by `RequestContext.workspaceId` = the account's default workspace (`TokenAuthInterceptor.java:105`; `AppServiceImpl.java:291,389,425`). No role check on app endpoints.
- API key (openapi): `POST /console/v1/api-keys` with body `ApiKey { description }` (required, `ApiKeyController.java:56-70`) → `Result<String>` = numeric id. Retrieve the key value with `GET /console/v1/api-keys/{id}` (`:117-127`; returns unmasked `api_key`, `ApiKeyServiceImpl.java:343-358`), list via `GET /console/v1/api-keys` (`:134-140`). Key generation `IdGenerator.genApiKey()` (`ApiKeyServiceImpl.java:90`), stored AES-encrypted (`:91`), cached in Redis. `/api/v1/**` accepts only `Authorization: Bearer <api_key>` (`ApiKeyAuthInterceptor.java:72-83`); failure → 401 `InvalidApiKey`. Table `api_key` DDL `agentscope-schema.sql:111-128`.

---

## 5. Build facts

| Item | Value | Source |
|---|---|---|
| Parent (admin root) | `com.alibaba.cloud.ai:spring-ai-alibaba-admin:${revision}`, packaging `pom`, no `<parent>` of its own | `pom.xml:17-26` |
| Modules | `spring-ai-alibaba-admin-server-start`, `-core`, `-runtime`, `-openapi` | `pom.xml:28-33` |
| `revision` | `1.0.0-SNAPSHOT` | `pom.xml:138` (re-declared `spring-ai-alibaba-admin-server-start/pom.xml:54`) |
| Core coordinates | `com.alibaba.cloud.ai:spring-ai-alibaba-admin-server-core:1.0.0-SNAPSHOT`, default `jar` packaging (no `<packaging>` tag) | `spring-ai-alibaba-admin-server-core/pom.xml:4-11` |
| Runtime coordinates | `com.alibaba.cloud.ai:spring-ai-alibaba-admin-server-runtime:1.0.0-SNAPSHOT`, default `jar` | `spring-ai-alibaba-admin-server-runtime/pom.xml:4-11` |
| Managed in parent `dependencyManagement` | runtime and core at `${revision}`; imports `spring-boot-dependencies` and `spring-ai-bom` | `pom.xml:141-166` |
| Java | 17 | `pom.xml:44-46`; core `:22`; start `:15-17` |
| Spring Boot | 3.3.6 | `pom.xml:50`; start `:19` |
| Spring AI | 1.1.2 (bom) | `pom.xml:49` |
| spring-ai-alibaba version | 1.0.0.3 in root and core; start overrides 1.0.0.4 | `pom.xml:48`; core `:100-101`; start `:18,79-81,278-280` |
| Key versions | jgrapht 1.5.2, mybatis-plus 3.5.9, redisson 3.27.2, elasticsearch 8.13.4, graalvm js 22.3.1 / polyglot+python 24.2.1, rocketmq-client 5.0.7, jjwt 0.12.6, mcp 0.9.0, mysql 8.0.33, lombok 1.18.30 (provided) | `pom.xml:53-123`; core `:28-30`; runtime `:27-29` |
| Core depends on runtime | yes (compile scope) | core `:51-52` |
| Installable | yes: jar packaging, listed in `<modules>`; root `spring-boot-maven-plugin` has `skip=true` (`pom.xml:430-440`), only start re-enables repackage with mainClass `com.alibaba.cloud.ai.studio.admin.SaaStudioAdmin` (`spring-ai-alibaba-admin-server-start/pom.xml:317-333`) | — |
| Core transitive footprint | compile scope includes mysql-connector-j, redisson starter, druid, mybatis-plus, OSS SDK, rocketmq-client, elasticsearch, graalvm js/python/polyglot, mcp, swagger parsers, spring-ai-openai/pdf/elasticsearch-store/tika/markdown readers | core `:26-249` |

Note: the repo-level `CLAUDE.md` describes the root reactor (Spring Boot 4.2.0 / Spring AI 2.1.0); the admin project is a separate build with the versions above.

Local repository state (read-only inspection of `~/.m2/repository/com/alibaba/cloud/ai/`):
- `spring-ai-alibaba-admin-server-core-1.0.0-SNAPSHOT.jar` installed 2026-12-17 14:56 (754 960 B); `spring-ai-alibaba-admin-server-runtime-1.0.0-SNAPSHOT.jar` 2026-12-17 10:54; start fat jar 2026-12-15 11:21 (447 MB).
- Module `target/spring-ai-alibaba-admin-server-core-1.0.0-SNAPSHOT.jar` is newer (2026-12-18 15:33, 754 984 B). Class checksum comparison m2 vs target: DIFF for `AbstractExecuteProcessor`, `StartExecuteProcessor`, `JudgeExecuteProcessor`; SAME for `WorkflowExecuteManager`, `ClassifierExecuteProcessor`, `LLMExecuteProcessor`, `WorkflowConfig`, `AppServiceImpl`, `ModelExecuteManager`. Sources modified 2026-12-18 15:24 (`AbstractExecuteProcessor.java`, `StartExecuteProcessor.java`) and 13:48 (`JudgeExecuteProcessor.java`). Runtime jars m2 vs target have identical size/entry count (263) but different bytes.
- Installed core and runtime POMs keep the literal placeholder: `<parent><version>${revision}</version>` (installed core POM line 7, runtime POM line 7). `flatten-maven-plugin` is only a version property (`pom.xml:133`, start `:45`), never bound in `<build>`. A marker file `~/.m2/repository/com/alibaba/cloud/ai/spring-ai-alibaba-admin/${revision}/spring-ai-alibaba-admin-${revision}.pom.lastUpdated` (2026-12-17 16:18) records a failed remote resolution of `com.alibaba.cloud.ai:spring-ai-alibaba-admin:pom:${revision}` (HTTP 400 / handshake errors from the configured repositories). Consequence for a consumer build was not verified (no Maven run allowed).
- The code version of the running admin instance is unknown (not queried); the start fat jar in m2 predates the Dec 17-18 source edits.

---

## 6. Why an in-process `checkWorkflowConfig` can differ from the deployed instance

1. Validation happens only at publish, only for `type=workflow` (`AppController.java:175-192`). Create/update/debug-run accept any JSON that deserializes; an invalid config can be saved and executed before publish.
2. No graph connectivity check inside `checkWorkflowConfig`: it uses the private `constructGraph(WorkflowConfig)` (`WorkflowExecuteManager.java:383-390`); the checks "at least one in-degree-0 node / out-degree-0 node / all reachable" exist only in the public `constructGraph(List,List)` (`:400-448`), which is used by part-graph debug (`:648`), not by publish validation or normal execution (`:259`).
3. Most malformed configs surface as NPE/IllegalArgumentException → HTTP 500 `InternalError` (see 1.2), not as a 400 config error; an in-process harness must decide how to treat these.
4. Unknown JSON keys are ignored everywhere (`JsonUtils.java:50`, `JacksonConfig.java:29`, `node_param` is `Map<String,Object>` → `NodeParam` via `fromMap`). Misspelled keys are dropped silently; only some are caught indirectly (e.g. missing `prompt_content`).
5. Case sensitivity: publish validation looks up `type + "ExecuteProcessor"` verbatim (`:800-801`); execution capitalizes the first letter (`:602-605`). Only the exact `NodeTypeEnum` codes work in both.
6. `AppCustom` and `AgentGroup` are valid enum values but have no processor → NPE.
7. No referential validation: `model_config.model_id` only non-blank (`LLMExecuteProcessor.java:364-367`), `provider` not checked at all, `knowledge_base_ids` only non-empty (`RetrievalExecuteProcessor.java:183-187`), `server_code`/`tool_id`/component `code` not checked. Existence of models/KBs/MCP servers/tools in the workspace's DB is only discovered at execution time (`ModelFactory.java:147-156`, `ModelExecuteManager.java:65`).
8. Execution-time conventions absent from static validation: node id prefixes `End_`/`IteratorEnd_`/`ParallelEnd_` (`WorkflowExecuteManager.java:498-502`, `AbstractExecuteProcessor.java:184-189`); branch handles `{nodeId}_{branchId}` and fail branch `{nodeId}_fail` used by Judge/Classifier/try-catch (`AbstractExecuteProcessor.java:344-364`, `JudgeExecuteProcessor.java:638-643`); every `input_params[]` item must carry a non-null `value` (`:867-884`); `input_param.value_from` must be `refer` for context lookups (`:588-596`).
9. Debug endpoints bypass publish validation and use different versions: `debug/*` → `"latest"`, `run_stream` → `"lastPublished"` (`WorkflowController.java:140-143,211-214,563`); `/api/v1/.../completions` → published unless `draft=true` (`WorkflowServiceImpl.java:255-267`).
10. Front-end-only validation: a client-side checklist computed from per-node `checkValid` functions (`frontend/packages/spark-flow/src/components/CheckListBtn/index.tsx:24-42`; implementations in `frontend/packages/main/src/pages/App/Workflow/nodes/<Type>/schema.tsx` for Parallel, VariableAssign, LLM, ParameterExtractor, API, Input, Output, Start, Script, End, Classifier, Iterator, Retrieval, VariableHandle) blocks the Publish button (`frontend/packages/main/src/pages/App/Workflow/index.tsx:205-219`). These TypeScript rules are not replicated on the backend, so a generated config can pass the backend while failing the UI checklist, or vice versa.
11. Publishing then rebuilds `reference` rows from the config (`AppServiceImpl.java:366-375`, `ReferServiceImpl.java:144-181`); it parses the config again and could fail on shapes the validator tolerated (not exercised).
12. Environment-dependent behaviour at execution: timeouts per invoke source (`InvokeSourceEnum.java:23-24`), Redis availability for all context caching, provider credentials from the DB.
13. An existing doc `docs/workflow-node-config-reference-v2.md` (176 KB, "工作流节点配置参考手册 v2") documents per-node `node_param` tables and rules; I only cross-checked its top-level section. Its line 42 mentions an `application.config_str` draft store, which does not exist as a column (`application` DDL `agentscope-schema.sql:35-56`); `configStr` is a `@JsonIgnore` DTO field derived from the latest version (`Application.java:54-55`, `AppServiceImpl.java:703-707`).

## Not found / not verified
- No endpoint to delete a single application version; no DB-backed import endpoint for versions.
- Not verified by running: Jackson rejecting a JSON string for `config` (expected `MismatchedInputException`, inferred from `Map<String,Object>`), jgrapht exception types, consumer-side Maven resolution of the `${revision}` parent, actuator exposure set, the code version of the running instance.
- The default password value was not read or copied (pointer only).

## File Index (absolute)
Admin root = `/Users/chenyaobang/Documents/11_DynamicWorkflow/graph/spring-ai-alibaba/spring-ai-alibaba-admin`
- `pom.xml` → `ADMIN_ROOT/pom.xml`
- `spring-ai-alibaba-admin-server-core/pom.xml` → `ADMIN_ROOT/spring-ai-alibaba-admin-server-core/pom.xml`
- `spring-ai-alibaba-admin-server-runtime/pom.xml` → `ADMIN_ROOT/spring-ai-alibaba-admin-server-runtime/pom.xml`
- `spring-ai-alibaba-admin-server-start/pom.xml` → `ADMIN_ROOT/spring-ai-alibaba-admin-server-start/pom.xml`
- Core workflow: `ADMIN_ROOT/spring-ai-alibaba-admin-server-core/src/main/java/com/alibaba/cloud/ai/studio/core/workflow/` → `WorkflowInnerService.java`, `WorkflowConfig.java`, `WorkflowContext.java`; `.../core/workflow/runtime/WorkflowExecuteManager.java`; `.../core/workflow/processor/ExecuteProcessor.java`, `AbstractExecuteProcessor.java`; `.../core/workflow/processor/impl/<Type>ExecuteProcessor.java`
- Core base/config/utils: `ADMIN_ROOT/spring-ai-alibaba-admin-server-core/src/main/java/com/alibaba/cloud/ai/studio/core/base/service/AppService.java`, `.../core/base/service/impl/AppServiceImpl.java`, `.../core/base/service/impl/WorkflowServiceImpl.java`, `.../core/base/service/impl/AccountServiceImpl.java`, `.../core/base/service/impl/ApiKeyServiceImpl.java`, `.../core/base/service/impl/ReferServiceImpl.java`, `.../core/base/entity/AppEntity.java`, `.../core/base/entity/AppVersionEntity.java`, `.../core/base/mapper/AppVersionMapper.java`, `.../core/base/manager/{ModelExecuteManager,RedisManager,TokenManager,FileManager,HttpClientManager,SandboxManager,DocumentRetrieverManager,AppComponentManager,ProviderManager,ModelManager}.java`, `.../core/base/constants/CacheConstants.java`, `.../core/model/llm/ModelFactory.java`, `.../core/config/{CommonConfig,MybatisPlusConfig,JwtConfigProperties}.java`, `.../core/context/RequestContextHolder.java`, `.../core/utils/LogUtils.java`, `.../core/utils/security/PasswordCryptUtils.java`, `.../core/utils/concurrent/{ThreadPoolUtils,RequestContextThreadPoolWrapper}.java`, `.../core/agent/memory/ConversationChatMemory.java`
- Runtime: `ADMIN_ROOT/spring-ai-alibaba-admin-server-runtime/src/main/java/com/alibaba/cloud/ai/studio/runtime/` → `utils/JsonUtils.java`, `exception/BizException.java`, `constants/ApiConstants.java`, `enums/{ErrorCode,AppType}.java`, `domain/{Result,RequestContext,Error,BaseQuery,PagingList}.java`, `domain/app/{Application,ApplicationVersion,AppQuery}.java`, `domain/account/{LoginRequest,TokenResponse,ApiKey}.java`, `domain/workflow/{Node,Edge,CommonParam,NodeResult,NodeTypeEnum,NodeStatusEnum,InvokeSourceEnum}.java`, `domain/workflow/inner/ModelConfig.java`, `domain/workflow/debug/*.java`; `ADMIN_ROOT/spring-ai-alibaba-admin-server-runtime/src/main/java/com/alibaba/cloud/ai/studio/runtime/enums/AppStatus.java`
- Openapi: `ADMIN_ROOT/spring-ai-alibaba-admin-server-openapi/src/main/java/com/alibaba/cloud/ai/studio/controller/ChatController.java`, `.../interceptor/ApiKeyAuthInterceptor.java`
- Start: `ADMIN_ROOT/spring-ai-alibaba-admin-server-start/src/main/java/com/alibaba/cloud/ai/studio/admin/SaaStudioAdmin.java`, `.../admin/config/{WebConfig,JacksonConfig}.java`, `.../admin/builder/controller/{AppController,WorkflowController,AuthController,AccountController,ApiKeyController,SystemController}.java`, `.../admin/builder/interceptor/{InterceptorConfig,TokenAuthInterceptor}.java`, `.../admin/builder/advice/GlobalExceptionHandler.java`, `.../admin/builder/resolver/ApiModelAttributeMethodArgumentResolver.java`, `.../admin/builder/generator/GeneratorApplication.java`, `.../admin/builder/generator/api/DSLAPI.java`, `.../admin/builder/generator/controller/DSLController.java`, `.../admin/builder/generator/config/AppSaverConfiguration.java`, `.../admin/builder/generator/saver/AppMemorySaver.java`, `.../admin/builder/generator/param/DSLParam.java`, `.../admin/builder/generator/service/dsl/DSLDialectType.java`, `.../admin/builder/generator/service/dsl/AbstractDSLAdapter.java`, `.../admin/builder/generator/service/dsl/adapters/{StudioDSLAdapter,DifyDSLAdapter,CustomDSLAdapter,AgentDSLAdapter}.java`
- Start resources: `ADMIN_ROOT/spring-ai-alibaba-admin-server-start/src/main/resources/application.yml`
- Tests: `ADMIN_ROOT/spring-ai-alibaba-admin-server-core/src/test/java/com/alibaba/cloud/ai/studio/core/workflow/processor/impl/{JudgeExecuteProcessorTest,StartExecuteProcessorTest}.java`
- Schema: `ADMIN_ROOT/docker/middleware/init/mysql/agentscope-schema.sql` (builder tables + seed), `ADMIN_ROOT/docker/middleware/init/mysql/admin-schema.sql` (legacy admin tables only)
- Frontend/docs: `ADMIN_ROOT/frontend/README.md`, `ADMIN_ROOT/frontend/packages/main/.umirc.ts`, `ADMIN_ROOT/frontend/packages/main/src/services/appManage.ts`, `ADMIN_ROOT/frontend/packages/main/src/pages/App/Workflow/index.tsx`, `ADMIN_ROOT/frontend/packages/main/src/pages/App/Workflow/utils/transform.ts`, `ADMIN_ROOT/frontend/packages/spark-flow/src/components/CheckListBtn/index.tsx`, `ADMIN_ROOT/docs/workflow-node-config-reference-v2.md`
- Deploy/build: `ADMIN_ROOT/Makefile`, `ADMIN_ROOT/deploy/docker-compose/docker-compose-service.yaml`
- Local Maven repo: `/Users/chenyaobang/.m2/repository/com/alibaba/cloud/ai/spring-ai-alibaba-admin-server-core/1.0.0-SNAPSHOT/`, `/Users/chenyaobang/.m2/repository/com/alibaba/cloud/ai/spring-ai-alibaba-admin-server-runtime/1.0.0-SNAPSHOT/`, `/Users/chenyaobang/.m2/repository/com/alibaba/cloud/ai/spring-ai-alibaba-admin/${revision}/`
