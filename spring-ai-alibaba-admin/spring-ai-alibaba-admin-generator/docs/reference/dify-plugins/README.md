# Dify 供应商插件的错误分类参考（只读留档）

计划 2 的任务 2 要把"HTTP 错误怎么分成瞬态/永久"这件事贴在 Dify 的真实规则上。Dify 核心只认三个异常类
（`api/services/workflow_generation/runner.py:266-269`：`InvokeConnectionError`、`InvokeServerUnavailableError`、
`InvokeRateLimitError`），核心侧的再抛出在 `api/core/plugin/impl/base.py:453-462`；
**状态码到异常类的映射在供应商插件里**，不同插件不一样，所以这里留档两边的证据。

| 插件 | 429 | 5xx | 其它 4xx | 连接失败/超时 |
| --- | --- | --- | --- | --- |
| GLM（智谱）`zhipuai/models/_common.py:49-81` | 重试 | 重试 | 不重试 | 重试 |
| 通用 OpenAI 兼容 SDK `openai_compatible/llm.py:723-729` | 不重试 | 不重试 | 不重试 | 重试 |

本模块采用 **GLM 插件**的规则（见设计文档 §8）：连接失败/超时、HTTP 429、HTTP ≥ 500 为瞬态；其余状态码为永久。

留档文件（2026-12-22 抓取，仅阅读，未执行）：

| 文件 | 行数 | sha256 | 来源 |
| --- | --- | --- | --- |
| `zhipuai-common.py` | 82 | `6aaf473667b315448c28c97614d842841925a771ecb89612acb3bd4c002224f9` | https://raw.githubusercontent.com/langgenius/dify-official-plugins/main/models/zhipuai/models/_common.py |
| `zhipuai-llm.py` | 562 | `6929e9403190d6cff70ab22412d7fa8ba8b2361262ed6df0801a0468cd979f1d` | https://raw.githubusercontent.com/langgenius/dify-official-plugins/main/models/zhipuai/models/llm/llm.py |
| `openai-api-compatible-llm.py` | 1737 | `ecf6ae1625087724ae2dfc83594538d96478dad5213450a70b8d8c8dcc2361ae` | https://raw.githubusercontent.com/langgenius/dify-official-plugins/main/models/openai_api_compatible/models/llm/llm.py |
| `plugin-sdk-openai-compatible-common.py` | 51 | `de1174f4c6be4e38871b74b66707cb197f533a35d4dd6f56f0bff745a460476d` | dify_plugin 0.11.2 wheel (PyPI), dify_plugin/interfaces/model/openai_compatible/common.py |
| `plugin-sdk-ai-model.py` | 409 | `baab7101fb6f0a840e050aa4f200fb81f346eb95003287bf6ac22d2322a21952` | dify_plugin 0.11.2 wheel (PyPI), dify_plugin/interfaces/model/ai_model.py |

`dify-official-plugins` 与 `dify-plugin-sdks` 均为 Apache-2.0 许可，抓取时未做任何修改。
插件仓库的默认分支为 `main`，本文件记录的是 2026-12-22 的 `main`；SDK 的版本号取自 wheel 的 `METADATA`（0.11.2）。
