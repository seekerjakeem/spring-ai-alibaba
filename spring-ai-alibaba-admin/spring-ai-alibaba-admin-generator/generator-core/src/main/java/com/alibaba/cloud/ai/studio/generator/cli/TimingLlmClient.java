/*
 * Copyright 2025-2026 the original author or authors.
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
package com.alibaba.cloud.ai.studio.generator.cli;

import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import com.alibaba.cloud.ai.studio.generator.llm.LlmClient;

/**
 * 给 {@link LlmClient} 包一层计时与 INFO 日志：模型名、消息数、耗时毫秒、响应字符数、结束原因。
 *
 * <p>
 * <b>不记消息内容、不记密钥、不记响应原文</b>——只记计数与模型名。调用失败时只记模型名、消息数、耗时与异常类名。
 */
public final class TimingLlmClient implements LlmClient {

	private static final Logger LOGGER = Logger.getLogger(TimingLlmClient.class.getName());

	private final LlmClient delegate;

	/**
	 * 包一层计时日志。
	 * @param delegate 真正的模型客户端
	 */
	public TimingLlmClient(LlmClient delegate) {
		this.delegate = delegate;
	}

	@Override
	public String model() {
		return delegate.model();
	}

	@Override
	public LlmResponse chat(List<Message> messages, Map<String, Object> params) {
		int messageCount = messages == null ? 0 : messages.size();
		long startNanos = System.nanoTime();
		try {
			LlmResponse response = delegate.chat(messages, params);
			long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000;
			int responseChars = response == null || response.text() == null ? 0 : response.text().length();
			String finishReason = response == null ? null : response.finishReason();
			LOGGER.info("LLM call: model=" + delegate.model() + ", messages=" + messageCount + ", durationMs="
					+ elapsedMs + ", responseChars=" + responseChars + ", finishReason=" + finishReason);
			return response;
		}
		catch (RuntimeException e) {
			long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000;
			LOGGER.warning("LLM call failed: model=" + delegate.model() + ", messages=" + messageCount
					+ ", durationMs=" + elapsedMs + ", error=" + e.getClass().getSimpleName());
			throw e;
		}
	}

}
