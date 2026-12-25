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
package com.alibaba.cloud.ai.studio.generator.generator;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.alibaba.cloud.ai.studio.generator.llm.LlmClient;

/**
 * 带工具路由响应的脚本化假模型——上游 {@code _RoutingGraphFixtureModel}
 * （test_runner.py:116-139）的路由部分：system 提示词含小写 {@code route workflow requirements}（Tool Router 的
 * 提示词标记）时回指定的 {@code routerResponse} 并把调用记录进 {@link #routerCalls}，其余调用按
 * {@link ScriptedModel} 的规则处理。任务 7 的 {@code TestDynamicToolRouting} 移植用。
 */
public class RoutingScriptedModel extends ScriptedModel {

	/** 每次路由调用的记录：键 {@code prompt_messages} 与 {@code model_parameters}（上游同款键名）。 */
	public final List<Map<String, Object>> routerCalls = new java.util.ArrayList<>();

	private final String routerResponse;

	/** 常规构造：无栅栏（上游的图夹具模型没有栅栏机制）、无逐节点响应。 */
	public RoutingScriptedModel(String plannerJson, Map<String, String> configsByNode, String routerResponse) {
		super(plannerJson, configsByNode, null, 0);
		this.routerResponse = routerResponse;
	}

	@Override
	public LlmResponse chat(List<Message> messages, Map<String, Object> params) {
		if (messages.get(0).content().toLowerCase(Locale.ROOT).contains("route workflow requirements")) {
			Map<String, Object> call = new LinkedHashMap<>();
			call.put("prompt_messages", List.copyOf(messages));
			call.put("model_parameters", params == null ? Map.of() : new LinkedHashMap<>(params));
			routerCalls.add(call);
			return new LlmResponse(routerResponse, 0, 0);
		}
		return super.chat(messages, params);
	}

}
