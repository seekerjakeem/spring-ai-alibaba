# Spring AI Alibaba Admin Workflow Generator

Natural language → admin workflow JSON. This module contains the pure-Java generator core
(`generator-core`, no Spring/admin dependencies) and a command-line entry point that turns an
instruction plus a selected admin model into files you can import into Spring AI Alibaba Admin.

> 中文版「怎么跑」说明（含 DeepSeek 端点覆盖、导入 admin 调试运行）：[`docs/cli-usage.md`](docs/cli-usage.md)

## Prerequisites

- JDK 17+
- Maven (offline builds work with `-o` once dependencies are in `~/.m2`)
- An API key for an OpenAI-compatible chat completion endpoint. Key resolution order:
  1. environment variable `SAAGEN_LLM_API_KEY`
  2. `env.ANTHROPIC_AUTH_TOKEN` in `~/.claude/settings.json` (Claude Code login)
  3. the file passed with `--api-key-file`

  The key is never printed, logged, or written to output files.

## Run the CLI

`exec:java` runs in-process, so relative paths (such as `docs/workspace-resources.json` and the
default `generated` output directory) resolve against the directory `mvn` was started from.
Run it from **this module directory** (`spring-ai-alibaba-admin/spring-ai-alibaba-admin-generator/`):

```shell
cd spring-ai-alibaba-admin/spring-ai-alibaba-admin-generator

mvn -o -pl :spring-ai-alibaba-admin-generator-core exec:java \
  -Dexec.args="--instruction '查询知识库，然后以 Markdown 格式输出答案' \
    --model GLM-5.3-Flash --provider 9ec8c04a \
    --base-url https://open.bigmodel.cn/api/paas/v4 \
    --resources docs/workspace-resources.json --out generated"
```

Show usage and exit 0:

```shell
mvn -o -pl :spring-ai-alibaba-admin-generator-core exec:java -Dexec.args="--help"
```

### Options

| Option | Required | Default | Meaning |
|---|---|---|---|
| `--instruction <text>` | yes | — | Natural-language workflow instruction (max 10,000 chars) |
| `--model <model-id>` | yes | — | Selected admin model id, stamped into generated model nodes |
| `--provider <provider-id>` | yes | — | Selected admin model provider id |
| `--base-url <url>` | no | `https://open.bigmodel.cn/api/paas/v4` | OpenAI-compatible endpoint |
| `--generator-model <id>` | no | `--model` value | Model that drives generation (can differ from the selected model) |
| `--ideal-output <text>` | no | empty | Description of the ideal output |
| `--resources <path>` | no | none | Workspace resources JSON export (models, knowledge bases, tools) |
| `--out <dir>` | no | `generated` | Root directory for generated output folders |
| `--reply-language <bcp47>` | no | `zh-CN` | Language for generated labels / purposes |
| `--api-key-file <path>` | no | none | File containing the API key (trimmed) |
| `--param <key>=<json>` | no | none | Extra model parameter, repeatable (e.g. `--param temperature=0.3`, `--param 'thinking={"type":"disabled"}'`) |
| `--max-attempts <1-3>` | no | `3` | Maximum generation attempts (the retry loop feeds structured errors back) |
| `--help` | no | — | Print usage and exit 0 |

### Output

On success the exit code is `0` and the CLI writes to
`<out>/<yyyyMMdd-HHmmss>-<instruction prefix>/`:

- `config.json` — the admin workflow configuration (`nodes`, `edges`, `global_config`), pretty-printed
- `result.json` — the full generator envelope (`config`, `app_name`, `icon`, `message`, `error`, `errors`)
- `IMPORT.md` — import instructions and an `INSERT INTO application_version` SQL template

On failure (boundary rejection, or all attempts rejected) the exit code is `1` and the structured
errors (`code`, `detail`, optionally `node_id`) are printed. Model responses are never printed.

## Import into admin

1. Back up the `application_version` table (or at least the target draft row).
2. Review `config.json` — it is the value for the `config` column.
3. Insert a new draft row using the template in `IMPORT.md`, replacing the `app_id`,
   `workspace_id`, and `creator` placeholders. Pass the `config.json` content as a **bound
   parameter** (or build it with `JSON_OBJECT(...)`); never concatenate it into SQL text.
4. Open the app in the admin UI, inspect the workflow, and debug-run it.

## Tests

```shell
# from spring-ai-alibaba-admin/
mvn -o -pl :spring-ai-alibaba-admin-generator-core clean test
```

Unit tests use scripted fake models and never touch the network.

### Live smoke tests

The live smoke test calls a real model and is skipped unless `SAAGEN_LIVE=1` is set. Enable it
explicitly when you have a valid API key and want to verify end-to-end generation:

```shell
cd spring-ai-alibaba-admin
SAAGEN_LIVE=1 mvn -o -pl :spring-ai-alibaba-admin-generator-core test
```

The same key resolution order applies (`SAAGEN_LLM_API_KEY`, Claude Code settings, or
`--api-key-file` is CLI-only; tests read the environment/settings).
