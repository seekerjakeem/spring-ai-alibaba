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
 * 瞬态错误：Dify 会退避重试的那几类，允许上层按预算重试。
 *
 * <p>
 * 对应 Dify 的 {@code InvokeConnectionError}、{@code InvokeServerUnavailableError}、{@code InvokeRateLimitError}
 * （{@code runner.py:266-269} 的 {@code _TRANSIENT_INVOKE_ERRORS}）。本模块按 GLM（智谱）插件的映射决定谁进这一类：
 * 连接失败与超时、HTTP 429、HTTP ≥ 500（{@code zhipuai/models/_common.py:49-81}，证据留档在
 * {@code docs/reference/dify-plugins/README.md}）。
 *
 * @see LlmException 基类与错误分类的说明
 */
public class TransientLlmException extends LlmException {

	/**
	 * 构造异常。
	 * @param message 诊断说明；不得含密钥
	 */
	public TransientLlmException(String message) {
		super(message);
	}

	/**
	 * 构造异常，保留根因。
	 * @param message 诊断说明；不得含密钥
	 * @param cause 根因，通常是 {@link java.io.IOException}
	 */
	public TransientLlmException(String message, Throwable cause) {
		super(message, cause);
	}

}
