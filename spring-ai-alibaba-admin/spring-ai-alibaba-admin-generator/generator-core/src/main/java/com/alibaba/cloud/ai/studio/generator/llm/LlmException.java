/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.alibaba.cloud.ai.studio.generator.llm;

/**
 * LLM 调用的错误基类（未受检）。
 *
 * <p>
 * 对应 Dify 插件 SDK 的 {@code InvokeError} 家族：Dify 核心只区分"要不要重试"，依据是异常在不在
 * {@code _TRANSIENT_INVOKE_ERRORS} 里（{@code api/services/workflow_generation/runner.py:266-269}：
 * {@code InvokeConnectionError}、{@code InvokeServerUnavailableError}、{@code InvokeRateLimitError} 重试）。
 * 本模块把这条分界线落成两个子类：{@link TransientLlmException} 可重试，{@link PermanentLlmException} 不重试。
 *
 * <p>
 * 保密要求：异常消息里不得出现 API 密钥。{@link OpenAiCompatClient} 在拼接错误文案时会先把密钥替换掉，
 * 也从不把 {@code baseUrl}、{@code apiKey} 或 {@code Authorization} 的值写进消息。
 *
 * @see <a href="https://github.com/langgenius/dify/blob/main/api/services/workflow_generation/runner.py">runner.py</a>
 * 的 {@code _TRANSIENT_INVOKE_ERRORS}
 * @see docs/reference/dify-plugins/README.md 供应商插件的状态码映射证据
 */
public class LlmException extends RuntimeException {

	/**
	 * 构造异常。
	 * @param message 诊断说明；不得含密钥
	 */
	public LlmException(String message) {
		super(message);
	}

	/**
	 * 构造异常，保留根因。
	 * @param message 诊断说明；不得含密钥
	 * @param cause 根因
	 */
	public LlmException(String message, Throwable cause) {
		super(message, cause);
	}

}
