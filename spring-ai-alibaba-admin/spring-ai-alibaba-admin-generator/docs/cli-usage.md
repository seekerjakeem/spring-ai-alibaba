# CLI 怎么跑：自然语言 → admin 工作流 JSON

入口是 `com.alibaba.cloud.ai.studio.generator.cli.GenerateWorkflowCli`（`generator-core` 模块）。
英文版参数表见 `../README.md`；本文是照着跑的中文说明，命令都是本仓库实测过的。

## 1. 前置

- JDK 17+、Maven（离线可用：`-o`；依赖已在 `~/.m2`）。
- 一个 **OpenAI 兼容** chat completions 端点的 API key。解析顺序（只看第一个非空）：

  1. 环境变量 `SAAGEN_LLM_API_KEY`
  2. `~/.claude/settings.json` 的 `env.ANTHROPIC_AUTH_TOKEN`（Claude Code 登录）
  3. `--api-key-file <path>` 指向的文件（去首尾空白）

  密钥不会出现在任何日志、输出文件或异常消息里。
- **工作目录必须在模块根** `spring-ai-alibaba-admin/spring-ai-alibaba-admin-generator/`：`exec:java` 是
  in-process 跑，`--resources docs/workspace-resources.json` 以及默认输出目录 `generated` 都按 mvn 的启动目录解析。
- Maven 参数写成字面量，别塞进 shell 变量（zsh 不会按空格拆变量）。

## 2. 最小可跑命令

```shell
cd spring-ai-alibaba-admin/spring-ai-alibaba-admin-generator

mvn -o -pl :spring-ai-alibaba-admin-generator-core exec:java \
  -Dexec.args="--instruction '查询知识库，然后以 Markdown 格式输出答案' \
    --model GLM-5.3-Flash --provider 9ec8c04a \
    --resources docs/workspace-resources.json --out generated"
```

- `--model` / `--provider` 是**选定模型**三元组（写进生成节点 `model_config` 的 `model_id` / `provider`，必须是
  `docs/workspace-resources.json` 里的合法值：`GLM-5.3-Flash` / `9ec8c04a`）。
- 驱动生成的模型默认就是 `--model`；用 `--generator-model` 可换成另一个模型（`--base-url` 指向它所在的端点）。
- 没有 `--resources` 也能跑：工具目录为空、目录类校验全关。

看用法：`mvn -o -pl :spring-ai-alibaba-admin-generator-core exec:java -Dexec.args="--help"`

## 3. 用别的端点（例如 DeepSeek 令牌）

本机 `~/.claude/settings.json` 的 `ANTHROPIC_AUTH_TOKEN` 可能是 DeepSeek 的令牌（base URL 是
`api.deepseek.com`）。这时**选定模型仍按 admin 资源填 GLM**，只把「驱动生成的模型与端点」指过去：

```shell
mvn -o -pl :spring-ai-alibaba-admin-generator-core exec:java \
  -Dexec.args="--instruction '把文本翻译成多种语言' \
    --model GLM-5.3-Flash --provider 9ec8c04a \
    --base-url https://api.deepseek.com/v1 --generator-model deepseek-flash \
    --resources docs/workspace-resources.json --out generated"
```

或用环境变量显式给 key（优先级最高）：`SAAGEN_LLM_API_KEY=... mvn ... exec:java ...`。

## 4. 参数表

| 参数 | 必填 | 默认 | 含义 |
|---|---|---|---|
| `--instruction <text>` | 是 | — | 自然语言指令（≤10000 码点；空白/超长直接退出 1，不调模型） |
| `--model <model-id>` | 是 | — | 选定模型 id（写进生成节点 `model_config`） |
| `--provider <provider-id>` | 是 | — | 选定模型 provider id |
| `--base-url <url>` | 否 | `https://open.bigmodel.cn/api/paas/v4` | OpenAI 兼容端点（客户端会拼 `/chat/completions`） |
| `--generator-model <id>` | 否 | `--model` 的值 | 驱动生成（Planner/Builder）的模型 |
| `--ideal-output <text>` | 否 | 空 | 理想输出说明 |
| `--resources <path>` | 否 | 无 | 工作区资源导出（`docs/workspace-resources.json`：模型、知识库、工具） |
| `--out <dir>` | 否 | `generated` | 输出根目录 |
| `--reply-language <bcp47>` | 否 | `zh-CN` | 生成标签/目的的语言 |
| `--api-key-file <path>` | 否 | 无 | 存放 key 的文件（去首尾空白） |
| `--param <key>=<json>` | 否 | 无 | 额外模型参数，可重复：`--param temperature=0.3`、`--param 'thinking={"type":"disabled"}'` |
| `--max-attempts <1-3>` | 否 | `3` | 外层重试循环上限（把上次全部结构化错误喂回模型） |
| `--help` | 否 | — | 打印用法并退出 0 |

## 5. 输出与退出码

成功退出码 `0`，写到 `<out>/<yyyyMMdd-HHmmss>-<指令 slug>/`（slug：只留字母/数字/汉字/下划线，其它压成 `_`，
截 21 字符）：

- `config.json` — admin 工作流配置（`nodes`、`edges`、`global_config`），美化缩进，就是导入用的那份
- `result.json` — 完整信封（`config`、`app_name`、`icon`、`message`、`error`、`errors`）
- `IMPORT.md` — 导入说明 + `INSERT INTO application_version` 的 SQL 模板

失败退出码 `1`：边界拒绝（空指令/超长）、或所有尝试都被拒（打印每次 `Attempt N/M` 的错误码、detail、node id）。

## 6. 实况冒烟测试

`LiveSmokeTest` 只在 `SAAGEN_LIVE=1` 时跑（默认构建里 `Skipped: 1`）：Dify 推荐两条指令各跑 3 次，断言
退出码 0 且 `errors` 为空（输出在 `generator-core/target/live-smoke/`）。

```shell
cd spring-ai-alibaba-admin

# 默认端点（bigmodel）
SAAGEN_LIVE=1 mvn -o -pl :spring-ai-alibaba-admin-generator-core test \
  -Dtest='LiveSmokeTest' -Dsurefire.failIfNoSpecifiedTests=false

# 换端点（如 DeepSeek 令牌）：可选覆盖，默认值不变
SAAGEN_LIVE=1 SAAGEN_LIVE_BASE_URL=https://api.deepseek.com/v1 \
  SAAGEN_LIVE_GENERATOR_MODEL=deepseek-flash \
  mvn -o -pl :spring-ai-alibaba-admin-generator-core test \
  -Dtest='LiveSmokeTest' -Dsurefire.failIfNoSpecifiedTests=false
```

## 7. 把产物导入 admin 调试运行

### 7.1 手工（SQL）

按 `IMPORT.md` 的模板往 `application_version` 插一条草稿行（`app_id`/`workspace_id`/`creator` 换真实值，
`config` 用 **绑定参数** 或 `JSON_OBJECT(...)`，别拼字符串），然后在 admin UI 打开调试运行。

### 7.2 走 admin 管理接口（本仓库实测过的路径）

先起本地 admin（MySQL/Redis/Nacos/RocketMQ 在 docker；`admin-redis` 若没起：`docker start admin-redis`）：

```shell
cd spring-ai-alibaba-admin
SPRING_PROFILES_ACTIVE=local mvn -o -pl :spring-ai-alibaba-admin-server-start -am spring-boot:run \
  -Dspring-boot.run.arguments=--server.port=8080
```

（必须在 admin reactor 根目录带 `-pl … -am` 跑；单独在 `server-start` 里跑会撞 `.m2` 里字面 `${revision}` 的坑。）

接口顺序（`AdminClient` 同款，`curl --noproxy '*'` 或 python 直连 127.0.0.1:8080）：

1. 登录：`POST /console/v1/auth/login` `{username, password}` → `data.access_token`
2. 建应用：`POST /console/v1/apps`（带 `Authorization: Bearer <token>`）`{"name":"saagen-test-<hex>","type":"workflow","config": <config.json 解析成对象>}` → `data` 是 appId
3. 调试运行：`POST /console/v1/apps/workflow/debug/run-task` `{"app_id": "...", "inputs": [...]}` → `data.task_id`
   - `inputs` 每项 `{"key","source","value"}`：`source: "sys"` 进 **sys 变量**（对应 `${sys.query}`）；
     其它（如 `"user"`）进 **Start 节点的变量**（对应 `${Start_x.var}`）。
   - 数组类型加 `"type":"Array<String>"`，`value` 传 JSON 数组字符串（如 `"[\"English\",\"日本語\"]"`）。
4. 轮询：`POST /console/v1/apps/workflow/debug/get-task-process` `{"task_id": "..."}` → 看 `data.task_status`
   （`executing` 之外即结束）、`data.node_results[]` 各节点状态、`data.task_results[0].node_content` 输出
5. 用完删除：`DELETE /console/v1/apps/<app_id>`（测试应用命名带 `saagen-test-` 前缀；`DELETE` 是软删，行留在库里 `status=0`）

## 8. 单元测试

```shell
cd spring-ai-alibaba-admin
mvn -o -pl :spring-ai-alibaba-admin-generator-core clean test
```

默认不联网（假模型）。要看某一类：

```shell
mvn -o -pl :spring-ai-alibaba-admin-generator-core test \
  -Dtest='CliOptionsTest,ApiKeyResolverTest,GeneratedWorkflowFilesTest,GenerateWorkflowCliTest' \
  -Dsurefire.failIfNoSpecifiedTests=false
```
