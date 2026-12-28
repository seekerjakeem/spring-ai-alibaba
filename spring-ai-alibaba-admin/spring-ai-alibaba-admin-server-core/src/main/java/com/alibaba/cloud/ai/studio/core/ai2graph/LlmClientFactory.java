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
 * 装配层怎么造生成器要用的模型客户端。
 *
 * <p>
 * 为什么做成接口：给测试一个替换模型的接缝（单元测试注入脚本化假模型，而不是真去打供应商），将来要接非
 * OpenAI 兼容协议时也从这里换。生产实现就是 {@link OpenAiCompatClient}。
 *
 * @since 1.0.0.3
 */

@FunctionalInterface
public interface LlmClientFactory {

	/**
	 * 造一个驱动生成的客户端。
	 * @param baseUrl 供应商端点，原样使用（不做路径改写，见 {@code AiToGraphService} 第 3 步的注释）
	 * @param apiKey 解密后的供应商凭据
	 * @param modelId 注册的模型标识
	 * @return 驱动生成用的客户端
	 */
	LlmClient create(String baseUrl, String apiKey, String modelId);

	/**
	 * 默认工厂：OpenAI 兼容客户端——它自己会把 {@code /chat/completions} 拼到 baseUrl 后面，所以这里的
	 * baseUrl 必须原样传，不能被"补版本段"。
	 * @return 产出 {@link OpenAiCompatClient} 的工厂
	 */
	static LlmClientFactory openAiCompat() {
		return OpenAiCompatClient::new;
	}

}
