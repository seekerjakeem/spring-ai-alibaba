# 实施路线图（自然语言生成 admin 工作流）

> **构建约定（2026-12-21 迁入 fork 后）**：本模块是 spring-ai-alibaba-admin 的子模块。文中所有 `mvn` 命令都在 fork 的 `spring-ai-alibaba-admin/` 目录下执行，并带 `-pl :spring-ai-alibaba-admin-generator-core`；源码路径 `generator-core/src/…` 相对该目录下的 `spring-ai-alibaba-admin-generator/`。本文件与设计稿位于 `spring-ai-alibaba-admin-generator/docs/superpowers/`。

> 控制者台账的磁盘副本。上下文被压缩后先读这里，再读各计划自己的 `.superpowers/sdd/<plan>/progress.md`。
> 进度看板（可随时在浏览器打开的 HTML）：`.superpowers/sdd/progress.html`，工作区根目录另存一份 `graph/saagen-进度看板.html`。它是**快照**，不连线上数据，改完代码要重新生成。
> 设计依据：`docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md`。
> 执行方式：superpowers 的 subagent-driven-development，每个任务一个实现者 + 一个独立审查者。

| # | 计划 | 内容 | 状态 |
|---|---|---|---|
| V | `docs/superpowers/plans/2026-12-21-plan-v-real-engine-verification.md` | 真实引擎验证：迁入 fork + 三层自动验证（进程内发布校验、本地 admin 真实执行、端到端） | **已完成**（2026-12-21；第三层 2026-12-26 补齐）。前两层已打通并自动化：`EngineValidator` 进程内调用 admin 的发布校验（28 份导出配置校准：22 通过 / 4 被引擎拒绝 / 2 被预检拦下）；`AdminClient` + `RealExecutionSmokeTest` 在本地 admin 真实运行手写的最小工作流。**第三层（自然语言 → 生成 → 导入运行）已于 2026-12-26 跑通**：计划 5 实况冒烟生成的两份 workflow（Retrieval 4 节点 / 翻译 3 节点）导入本地 admin 后调试运行 `task_status=success`、节点全 success（翻译真实输出「【English】Hello, world / 【日本語】こんにちは、世界」）；测试应用已删（无活跃 `saagen-test-*`） |
| 1 | `2026-12-19-plan-1-json-repair-port.md` | json-repair 0.60.1 移植（2023 条黄金语料；6 个任务 + 3b 差分模糊工具 + 4a/4b/6b 追补） | **代码已完成**（2026-12-22）：任务 1–6、3b、4a、4b、6b 全部交付并复审通过。上游测试搬运 97/97（`UpstreamCasesTest`）、黄金语料 2023/2023、模块全量 **2206/0/0**。6b 复审的 1 处 Low 已修（`0bbb4f1b7`）。参照副本已核为官方原版（wheel RECORD 28/28 + GitHub v0.60.1 标签 + PyPI sdist 三方一致）。独立复算已完成（与自带工具不同的 `ast` 逐文件数函数名：六个文件 112 个在范围内函数，搬运 97 / 记录排除 15 / 未归属 0，逐文件分布吻合） |
| 2 | `2026-12-20-plan-2-llm-invoke.md` | 结果类型、LLM 客户端、响应解析、调用重试与参数钳制（4 个任务，任务 4 拆为 4-1/4-2） | **已完成**（2026-12-22/23）。四类交付：结果信封与错误码、LLM 客户端、响应解析、调用器与参数钳制；外加 `PyRepr` 与 Planner 契约。每个任务都通过独立审查，审查后修补已落地（含一处真实的 Python/Java 大小写折叠分歧、三处注释里的假事实）。模块 **2394/0/0**；`PyRepr` 的字符串/浮点/可打印判定与 Planner 契约都与真实 Python 做过差分验证（0 处不一致） |
| 3 | `2026-12-20-plan-3-admin-rules.md` | admin 引擎规则：词表、id 方案、`${}` 引用语法、输出声明、分支 handle、发布校验镜像、修复集、速查片段（10 个任务） | **已完成**（2026-12-23）。10 个任务全部交付，每个都经过独立审查。任务 8–10 在审查之后做的修复都做过范围化复审；**任务 1–7 的修复当时没有再做独立复审**（当时生效的是四行闭合标准；第五行"修复的复审"是任务 9 才加的，而台账里曾误记为前面都已做到）——2026-12-23 收尾时逐行核对台账发现，已补审：两路复审都没有发现行为缺陷，指出的是近三十处测试覆盖缺口和几句与代码不符的注释，已全部修掉（`83dd57597`、`e6fd78952`、`12f680171`）并经范围化确认（Approved, nothing false）。交付 9 个规则类（`AdminNodeTypes`、`AdminNodeTypeDescriptions`、`AdminIdScheme`、`AdminReferenceSyntax`、`AdminOutputDeclarations`、`AdminBranchHandles`、`AdminNodeChecks`、`AdminNormalizers`、`AdminNodeSnippets`）；13 份完整样例的每个节点都通过发布校验镜像、三个共享修复在它们上面是空操作；18 类 Planner 词表节点都有速查片段。模块 **2586/0/0**。审查发现并修掉的主要问题：两句与 admin 源码相反的规则（ParameterExtractor 并没有 `ext` 输出键；VariableHandle 的 firstNotNull 在分组内逐个变量取）、引擎静默丢弃超额条数的上限没写进规则、发布校验镜像放行了三种 admin 发布时会空指针的节点、MCP 允许键表漏了两个运行时真实生效的键。边界与留给消费者的事项共 13 条，见计划文档「已知边界与留给消费者的契约」；第 12 条（数组里的非对象元素与类型写错的容器由谁校验）已由用户在 4a 开工前定：放进结构校验、集中一处，设计见计划 4a 文首。**2026-12-23 用户已汇报并指示开始计划 4a；只提交、不推送。** |
| 4a | `2026-12-21-plan-4a-graph-algorithms.md` | Dify 通用图算法逐函数移植 + `WorkflowEngine` / `AdminEngine`；用 Dify 语义的测试引擎原样移植上游直调测试，admin 侧用 13 份数据库样例做往返黄金测试（8 个任务） | **已完成**（2026-12-24）。8/8 全部五行闭合；共修掉 9 个变异存活缺口、5 处计划自身错误期望值与若干代码真缺陷（列表别名、Dify 去重键、键序、`null` 元素、默认分支键等）；13 份样例往返黄金测试通过，模块 2767/0/0。台账 `.superpowers/sdd/2026-12-21-plan-4a-graph-algorithms/progress.md` |
| 4b | `2026-12-21-plan-4b-pipeline.md` | 工具目录、提示词模板、admin 提示词、Planner/Builder 阶段、装配、工具水合、主流程；上游端到端测试原样移植（7 个任务） | **已完成**（2026-12-25/26）。7/7 全部五行闭合（任务 7 两轮审查：17 变异 9 存活 → 修复 → 复审 25 变异 22 杀 → PASS）；任务 7 发现并修 5 处真问题（终止节点类型、引用大括号、工具目录闸门与选中身份段、`ToolHydrator` 引擎类型表、`AdminEngine` 选定模型）；全模块 3031/0/0（任务 7 收尾时读数），计划 5 完成后 3059（含 1 条实况用例默认跳过）。台账 `.superpowers/sdd/2026-12-21-plan-4b-pipeline/progress.md` |
| 5 | `2026-12-21-plan-5-cli-and-smoke.md` | 资源目录、Dify Builder 重试循环、命令行测试用例、实况冒烟（3 个任务） | **已完成**（2026-12-26）。3/3 全部五行闭合；任务 1/2/3 各走完审查与修复复审（补 5+6+2 个变异钉子、`BuilderLoop` 边界终态、CLI 前置守卫生效）。**实况冒烟 6/6 全成**（Dify 推荐两条指令各 3 次，`errors` 全空；两次 attempt=2/3 由重试循环真实救回；因本机 settings 的令牌是 DeepSeek，用 `SAAGEN_LIVE_BASE_URL=https://api.deepseek.com/v1` + `SAAGEN_LIVE_GENERATOR_MODEL=deepseek-flash` 覆盖端点，选定模型三元组保持 GLM-5.3-Flash/9ec8c04a）。全模块 `Tests run: 3059, Failures: 0, Errors: 0, Skipped: 1`。台账 `.superpowers/sdd/2026-12-21-plan-5-cli-and-smoke/progress.md` |
| 6 | `2026-12-28-ai-to-graph-web.md` | 控制台「AI to Graph」：选已注册模型 + 自然语言 → 生成 → 建草稿应用 → 直达拖拽画布（5 个任务） | **代码已完成（2026-12-28），浏览器验收待补**。5 个任务全部交付：T1 接口骨架（`136ecda84`）、T2 装配层（`ba2a1bc99`→`4a9933695`，2 轮修复：单次尝试、注入修复+上下文测试、非 llm 模型拒绝、大小写无关的类型比较）、T3 前端接线（`70e0a9207`：服务函数 900s、路由/菜单/标题/三语 locale、`application-local.yml` 配目录路径）、T4 页面（`37bc0a08d`，评审 clean）、T5 本文档。验证读数：admin 全量 **3145 tests / 0 failures / 0 errors / 6 skipped**（含新增 17 个 ai2graph 测试与模块唯一一个 Spring 上下文测试）；**真启动通过**（8081 实例 11.4s、无 BeanCreationException、`POST /console/v1/ai-to-graph/generate` 无 token 401）；`npm run build` 绿（`dist/p__AiToGraph__index.async.js` 29.7KB）。**未完成的一步**：真生成这次被供应商配额挡住（GLM-5.3-Flash 返回 HTTP 429「已达每周/每月使用上限，2026-12-30 23:57:39 重置」），接口链路已验证通（鉴权→取凭据→建客户端→打到供应商→结构化错误进信封，3 秒内返回），但「生成出节点并打开画布」这一条要等配额恢复或换一个可用的 provider 凭据，才能补上浏览器验收。备注：用户 8080 上那个旧实例因 jar 被覆盖而整体 500（`NoClassDefFoundError`），需重启后才可用 |

## 迁移状态（2026-12-21）：**迁移已完成**

旧工程 `/Users/chenyaobang/Documents/11_DynamicWorkflow/saa-workflow-generator` 的内容已全部迁入 fork，旧工程留作历史，不再往里写代码。工作位置：

- 仓库：`/Users/chenyaobang/Documents/11_DynamicWorkflow/graph/spring-ai-alibaba`，分支 `feat/admin-workflow-generator`（未推送）。
- 模块：`spring-ai-alibaba-admin/spring-ai-alibaba-admin-generator/`
  - `generator-core/`——纯 Java（只依赖 Jackson、JUnit）。json-repair 移植（任务 1–2 的成果）、测试、2023 条黄金语料、工具脚本、MIT 许可文本。包 `com.alibaba.cloud.ai.studio.generator.*`。`GeneratorLayeringTest` 机械检查 core 不得 import admin 与 Spring（已做负向验证：清空允许清单后它确实失败）。
  - `docs/`——设计、计划、分析、参考资料、数据库导出样例、资源目录。
  - `.superpowers/sdd/…`——台账（未纳入版本控制，**今后以这里的为准**）。
  - `generator-integration/`——**尚未创建**，由计划 V 建立（依赖 admin core，放真实引擎校验）。
- 在 admin 的 `pom.xml` 的 `<modules>` 里加了一行；没有把本模块加为 server-start 的依赖。
- 构建命令一律在 fork 的 `spring-ai-alibaba-admin/` 目录下执行：`mvn -o -pl :spring-ai-alibaba-admin-generator-core test`。**Maven 参数直接写在命令里，不经 shell 变量、不套函数**（zsh 不会按空格拆分变量，今天因此三次得到"退出码 0 但测试没跑"的假成功）。
- 迁移验收（提交 18f7cb4c4）：jsonrepair 单测 50 个 0 失败 3 跳过；黄金语料子集 330/330、26/26；全量 51 个，0 失败，3 个预期跳过。用户工作区里未提交的 15 处改动在迁移前后完全一致。
- **许可（用户决定 2026-12-21）**：这是内部验证，暂不处理开源许可协议的问题。不修改 fork 的许可检查配置；移植文件保留 MIT 声明。以后如果要开源，再回头处理 Apache 2.0 与 MIT 的文件头并存问题。
- 提交：`bb4a0ef05`（文档）、`22867b64e`（路线图）、`18f7cb4c4`（模块骨架 + 源码）。

## 已定的裁决（跨计划有效）

- 用户在头脑风暴里定了全部开放问题后说"开始干吧"：设计文档与计划的审批环节不再停下来等确认，文档路径已告知，可随时打断。
- **2026-12-21 用户决定（取代原先"默认不允许"）**：
  1. 生成的 JSON 必须在真实 admin 引擎上验证，三层验证必做，并提前到生成流水线之前。允许在本机 admin 创建测试应用（名字带 `saagen-test-` 前缀，只按 id 删除，不动已有应用）。设计见计划 V。
  2. 工程放进用户的 admin fork（`graph/spring-ai-alibaba`，远端 seekerjakeem/spring-ai-alibaba），作为 `spring-ai-alibaba-admin/` 下的一个新模块，内部分两层：`generator-core`（纯 Java，禁止 import admin 与 Spring）与 `generator-integration`（依赖 admin core）。在 fork 里另开分支 `feat/admin-workflow-generator`，不直接提交 `main`；用户工作区里未提交的改动不提交、不改动。
  3. 新的执行顺序：计划 1 → 计划 V → 2 → 3 → 4a → 4b → 5。
- 选定模型默认同时驱动生成；可用 `--generator-model` 指定另一个模型驱动 Planner/Builder（Dify Builder 的 cognition model 做法）。
- `GLM-5.3-Flash` 是推理模型：`max_tokens` 过小时正文为空。Builder 调用不主动设小的 `max_tokens`；正文为空按 `INVALID_JSON` 走既有的纠正重试。
- 工具目录条目缺 `parameters` 字段 = 参数未知，水合不过滤入参；`parameters: []` = 无入参，水合过滤为空。
- JGraphT 的 DAG **允许**同一对节点间多条边，所以没有 `DUPLICATE_EDGE` 校验。
- 节点 id 合法形式 `{Type}_[A-Za-z0-9]{4}`（接受大小写混合），生成器产出的后缀一律小写：`CRC32(旧id)` 的 36 进制补齐 7 位取前 4 位，冲突时对 `旧id#序号` 重哈希。
- Jackson 的严格解析比 Python `json.loads` 多接受 `+Infinity`，`JsonRepair.parseStrict` 必须拒绝它。
- **LLM 错误分类贴 Dify 的供应商插件规则（2026-12-22 用户裁决"改，就按 Dify 的规则"）**：Dify 核心只重试三个异常类（`InvokeConnectionError`/`InvokeServerUnavailableError`/`InvokeRateLimitError`，`runner.py:266-269`），状态码到异常类的映射由插件决定；本模块采用 **GLM 插件**的映射（`models/zhipuai/models/_common.py:49-81`）：连接失败/超时、429、≥500 为瞬态，其余（含 408/409/425）为永久；200 但响应体为空或非 JSON 对象按基类 `InvokeError` 处理，不重试。证据留档 `docs/reference/dify-plugins/`。

- **json-repair 用自己移植的，不采用现成 Java 库**（2026-12-21 实测后用户定调"以严谨、质量更高为准"）：拿原版 0.60.1 对 1978 条输入的实跑结果逐条对账，`du00cs/json-repairj`（较早 Python 版本的移植）一致 85.3%（截断的 JSON 只有 77%，12 条输入崩溃），`HAibiiin/json-repair`（ANTLR，独立实现）一致 26%、68% 的输入抛异常；`io.cequence:json-repair` 是 Scala 库且不是移植。自己的移植以全部黄金用例通过为验收（语料 2026-12-21 扩充为 2023 条，末尾 45 条是含非 BMP 字符的用例）。
- **2026-12-23 用户决定**：数组里的非对象元素（`["abc"]`、`[null]`）与类型写错的容器，计划 3 的规则类会放行而 admin 必败——不在计划 3 顺手改，**留到计划 4a 设计时统一决定，4a 开工先处理**（原话「我也是这么认为的，但是你的记住」）。详见计划 3「已知边界与留给消费者的契约」第 12 条与计划 4a 文首。
- **2026-12-23 用户要求模型用自动**：派子代理不传 `model`（不指定实测可用）；两处配置里固定成 GLM 的映射已删，备份在 `~/.claude/settings.json.bak-20261223-212411` 与 `~/.claude/backups/spring-ai-alibaba-settings.local.json.bak-20261223-212411`。网关有并发限制（同时 6 个请求有 1 个 429），同时派发的子代理不超过 3 个。这个凭据下 **Artifact 工具不可用**，进度看板只更新本地两份 HTML。
- **2026-12-23 用户指令**：计划 3 弄完了先停下汇报，不自动进计划 4a。

## 已核实的环境事实

- Maven 3.9.12 / JDK 17.0.18；工程离线可构建（`mvn -o -pl :spring-ai-alibaba-admin-generator-core -q compile`）。
- 本机代理（127.0.0.1:7897）下 PyPI、GitHub、jsDelivr、Maven Central 不通；`--noproxy '*'` 直连 `codeload.github.com`、pypi.org 可达，清华 PyPI 镜像可达。
- GLM 密钥（Claude Code 的 `~/.claude/settings.json` → `env.ANTHROPIC_AUTH_TOKEN`）在 `https://open.bigmodel.cn/api/paas/v4/chat/completions` 上对 `GLM-5.3-Flash`、`GLM-5.4` 可用（2026-12-19 实测）。**2026-12-26 该设置已换成 DeepSeek 令牌**（`ANTHROPIC_BASE_URL=https://api.deepseek.com/anthropic`，模型 `deepseek-flash`）；同日实况冒烟用 `SAAGEN_LIVE_BASE_URL=https://api.deepseek.com/v1` + `SAAGEN_LIVE_GENERATOR_MODEL=deepseek-flash` 覆盖端点跑通 6/6。
- admin：前端 8000 在跑；中间件容器在跑（mysql、admin-redis、nacos、rmq_*）；后端 8080 未启动（端口被 Docker 占用并返回 404；从 fork 的 `server-start` 目录启动，见备忘 saa-admin-deployment）；知识库 `Regulations`（`2133384050470051841`）有 5 篇已索引文档。

## 执行方式备忘（给压缩后的自己）

- 每个任务：`bash <superpowers>/skills/subagent-driven-development/scripts/task-brief PLAN N` 取简报 → 派实现者（`Agent`，**不传 `model`**——用户 2026-12-23 要求模型用自动，两处配置里固定成 GLM 的映射已删，不指定实测可用；网关有并发限制，同时派发不超过 3 个）→ `review-package PLAN BASE HEAD` → 派审查者（`Agent`，同样不传 `model`）→ 需要修复时派**全新**实现者做修复轮（用户拒绝过一次 `SendMessage` 恢复子代理，此后一律用 `Agent` 派新的）→ 范围化复审。
- 实现者会因 API 超时/断连而中断：用 `Agent` 重新派发同一个任务，并在派单里说明"之前的运行中断、仓库里没有/有哪些产物"。
- 计划里凡是我凭记忆写的期望值都可能错：派单前用原版（Python / Dify 源码 / admin 源码）实跑核对。已因此更正过计划 1 的 7 处、计划 3 的 7 处、修复说明 2 处，以及控制者自己写的 1 条测试（2026-12-21，提交前被"先跑原版"的规矩拦下）。**这条规矩对控制者自己同样适用。**
- 字符过滤式圈的是"字符"，不是"解析路径"：给某个任务挑黄金子集前，先用原版插桩核对这些输入会走到哪些解析器（任务 3 曾因此定了一个不可能达成的验收）。
- 真实引擎事实见 `docs/admin-engine-validation-facts.md`：发布校验是 `WorkflowExecuteManager#checkWorkflowConfig`，**只在发布时**调用，调试运行不校验；它能在 Spring 容器外运行（22 个处理器用 null 协作对象构造）；残缺配置会让它空指针崩溃，所以调用前必须做结构预检。
