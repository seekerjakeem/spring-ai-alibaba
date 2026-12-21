# 实施路线图（自然语言生成 admin 工作流）

> **构建约定（2026-12-21 迁入 fork 后）**：本模块是 spring-ai-alibaba-admin 的子模块。文中所有 `mvn` 命令都在 fork 的 `spring-ai-alibaba-admin/` 目录下执行，并带 `-pl :spring-ai-alibaba-admin-generator-core`；源码路径 `generator-core/src/…` 相对该目录下的 `spring-ai-alibaba-admin-generator/`。本文件与设计稿位于 `spring-ai-alibaba-admin-generator/docs/superpowers/`。

> 控制者台账的磁盘副本。上下文被压缩后先读这里，再读各计划自己的 `.superpowers/sdd/<plan>/progress.md`。
> 设计依据：`docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md`。
> 执行方式：superpowers 的 subagent-driven-development，每个任务一个实现者 + 一个独立审查者。

| # | 计划 | 内容 | 状态 |
|---|---|---|---|
| V | `docs/superpowers/specs/2026-12-21-real-engine-verification-design.md` | 真实引擎验证：迁入 fork + 三层自动验证（进程内发布校验、本地 admin 真实执行、端到端） | 设计**用户已同意**（2026-12-21）；文档已迁入 fork（`bb4a0ef05`），实施计划待写 |
| 1 | `2026-12-19-plan-1-json-repair-port.md` | json-repair 0.60.1 移植（2023 条黄金语料；6 个任务） | 执行中：任务 1、2 完成（各自通过独立审查与修复轮复审），任务 3 待派发（2026-12-21） |
| 2 | `2026-12-20-plan-2-llm-invoke.md` | 结果类型、LLM 客户端、响应解析、调用重试与参数钳制（4 个任务） | 已写，待执行 |
| 3 | `2026-12-20-plan-3-admin-rules.md` | admin 引擎规则：词表、id 方案、`${}` 引用语法、输出声明、分支 handle、发布校验镜像、修复集、速查片段（10 个任务） | 已写，待执行 |
| 4a | `2026-12-21-plan-4a-graph-algorithms.md` | Dify 通用图算法逐函数移植 + `WorkflowEngine` / `AdminEngine`；用 Dify 语义的测试引擎原样移植上游直调测试，admin 侧用 13 份数据库样例做往返黄金测试（8 个任务） | 已写，待执行 |
| 4b | `2026-12-21-plan-4b-pipeline.md` | 工具目录、提示词模板、admin 提示词、Planner/Builder 阶段、装配、工具水合、主流程；上游端到端测试原样移植（7 个任务） | 已写，待执行 |
| 5 | `2026-12-21-plan-5-cli-and-smoke.md` | 资源目录、Dify Builder 重试循环、命令行测试用例、实况冒烟（3 个任务） | 已写，待执行 |

## 迁移状态（2026-12-21）

- **已迁入 fork**：全部文档（设计、计划、分析、参考资料、数据库导出样例）→ `spring-ai-alibaba-admin/spring-ai-alibaba-admin-generator/docs/`，提交 `bb4a0ef05`，分支 `feat/admin-workflow-generator`。文档里的包名、路径、Maven 命令、提交 scope 已改到新位置；六份计划和本路线图开头有"构建约定"。
- **尚未迁入（由计划 V 第 1 步随模块骨架一起迁）**：
  - 源码与测试：`src/main/java/com/example/saagen/**`、`src/test/java/**`、`src/test/resources/jsonrepair/golden.json` → `generator-core/`，包名改为 `com.alibaba.cloud.ai.studio.generator.*`。旧工程 HEAD 的任务 1、2 代码是迁移基准。
  - 工具脚本 `tools/*.py`、`LICENSES/json-repair-0.60.1.txt` → `generator-core/` 下；文档里对 `tools/…`、`LICENSES/…`、`docs/workspace-resources.json` 的相对路径届时一并改定。
  - 旧工程里尚未迁的 `docs/workspace-resources.json`（资源目录导出）→ 模块 `docs/`。
- **计划 V 第 1 步必须解决的事项**：
  1. 许可：fork 要求所有源文件带 Apache 2.0 文件头（`tools/linter/license/.licenserc.yaml`，检查范围覆盖全仓库）；从 json-repair 移植的文件按 MIT 必须保留原版权声明。做法：移植文件保留 MIT 声明并在 `.licenserc.yaml` 的排除项里**显式列出**这些路径，提交说明里写明原因；其余文件用 Apache 2.0 头。
  2. 模块骨架：`spring-ai-alibaba-admin-generator/pom.xml`（packaging pom，父为 admin）+ `generator-core/pom.xml` + `generator-integration/pom.xml`；在 admin 的 `pom.xml` 的 `<modules>` 里加一行。**不**把本模块加为 server-start 的依赖。
  3. 分层约束要能机械检查：core 层不得 import `com.alibaba.cloud.ai.studio`（除本模块自己的包）与 `org.springframework`（Jackson、JUnit 不算）。
  4. 迁移后验收：旧工程 HEAD 上的全部测试（70 个）在新位置全过；黄金语料两个子集（330、26）全过；全量构建绿色。
  5. 提交只含新模块目录和 admin `pom.xml` 的一行改动；用户工作区里未提交的 15 处改动不提交、不改动（建分支前后的状态快照已核对一致）。
- 旧工程 `/Users/chenyaobang/Documents/11_DynamicWorkflow/saa-workflow-generator` 留作历史，不再往里写产品代码。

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

- **json-repair 用自己移植的，不采用现成 Java 库**（2026-12-21 实测后用户定调"以严谨、质量更高为准"）：拿原版 0.60.1 对 1978 条输入的实跑结果逐条对账，`du00cs/json-repairj`（较早 Python 版本的移植）一致 85.3%（截断的 JSON 只有 77%，12 条输入崩溃），`HAibiiin/json-repair`（ANTLR，独立实现）一致 26%、68% 的输入抛异常；`io.cequence:json-repair` 是 Scala 库且不是移植。自己的移植以全部黄金用例通过为验收（语料 2026-12-21 扩充为 2023 条，末尾 45 条是含非 BMP 字符的用例）。

## 已核实的环境事实

- Maven 3.9.12 / JDK 17.0.18；工程离线可构建（`mvn -o -pl :spring-ai-alibaba-admin-generator-core -q compile`）。
- 本机代理（127.0.0.1:7897）下 PyPI、GitHub、jsDelivr、Maven Central 不通；`--noproxy '*'` 直连 `codeload.github.com`、pypi.org 可达，清华 PyPI 镜像可达。
- GLM 密钥（Claude Code 的 `~/.claude/settings.json` → `env.ANTHROPIC_AUTH_TOKEN`）在 `https://open.bigmodel.cn/api/paas/v4/chat/completions` 上对 `GLM-5.3-Flash`、`GLM-5.4` 可用（2026-12-19 实测）。
- admin：前端 8000 在跑；中间件容器在跑（mysql、admin-redis、nacos、rmq_*）；后端 8080 未启动（端口被 Docker 占用并返回 404；从 fork 的 `server-start` 目录启动，见备忘 saa-admin-deployment）；知识库 `Regulations`（`2133384050470051841`）有 5 篇已索引文档。

## 执行方式备忘（给压缩后的自己）

- 每个任务：`bash <superpowers>/skills/subagent-driven-development/scripts/task-brief PLAN N` 取简报 → 派实现者（`Agent`，模型 `sonnet`）→ `review-package PLAN BASE HEAD` → 派审查者（`Agent`，`sonnet`）→ 需要修复时派**全新**实现者做修复轮（用户拒绝过一次 `SendMessage` 恢复子代理，此后一律用 `Agent` 派新的）→ 范围化复审。
- 实现者会因 API 超时/断连而中断：用 `Agent` 重新派发同一个任务，并在派单里说明"之前的运行中断、仓库里没有/有哪些产物"。
- 计划里凡是我凭记忆写的期望值都可能错：派单前用原版（Python / Dify 源码 / admin 源码）实跑核对。已因此更正过计划 1 的 7 处、计划 3 的 7 处、修复说明 2 处，以及控制者自己写的 1 条测试（2026-12-21，提交前被"先跑原版"的规矩拦下）。**这条规矩对控制者自己同样适用。**
- 字符过滤式圈的是"字符"，不是"解析路径"：给某个任务挑黄金子集前，先用原版插桩核对这些输入会走到哪些解析器（任务 3 曾因此定了一个不可能达成的验收）。
- 真实引擎事实见 `docs/admin-engine-validation-facts.md`：发布校验是 `WorkflowExecuteManager#checkWorkflowConfig`，**只在发布时**调用，调试运行不校验；它能在 Spring 容器外运行（22 个处理器用 null 协作对象构造）；残缺配置会让它空指针崩溃，所以调用前必须做结构预检。
