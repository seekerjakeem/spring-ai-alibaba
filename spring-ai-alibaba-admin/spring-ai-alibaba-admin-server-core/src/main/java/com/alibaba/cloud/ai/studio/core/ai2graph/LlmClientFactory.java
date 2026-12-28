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

package com.alibaba.cloud.ai.studio.core.ai2graph;

import com.alibaba.cloud.ai.studio.generator.llm.LlmClient;
import com.alibaba.cloud.ai.studio.generator.llm.OpenAiCompatClient;

/**
 * How the AI-to-Graph assembly layer builds the generator's model client.
 *
 * <p>
 * A seam for tests and for a future non-OpenAI protocol: the production
 * implementation is {@link OpenAiCompatClient}, unit tests inject a scripted
 * client instead of talking to a provider.
 *
 * @since 1.0.0.3
 */

@FunctionalInterface
public interface LlmClientFactory {

	/**
	 * Builds the client that drives the generation.
	 * @param baseUrl provider endpoint, passed through verbatim
	 * @param apiKey decrypted provider credential
	 * @param modelId registered model identifier
	 * @return the client to drive the generator with
	 */
	LlmClient create(String baseUrl, String apiKey, String modelId);

	/**
	 * The default factory: the OpenAI-compatible client, which appends
	 * {@code /chat/completions} itself.
	 * @return factory building {@link OpenAiCompatClient} instances
	 */
	static LlmClientFactory openAiCompat() {
		return OpenAiCompatClient::new;
	}

}
