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
package com.alibaba.cloud.ai.studio.generator.generator;

import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.studio.generator.admin.AdminEngine;
import com.alibaba.cloud.ai.studio.generator.admin.AdminPromptTemplates;
import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogueEntry;
import com.alibaba.cloud.ai.studio.generator.llm.LlmClient;

/**
 * admin 端到端共享夹具：Start → LLM → End 的三节点计划与其构建器配置（AdminIdScheme 把 node2 清洗成
 * {@code LLM_080o}），加 {@link GenerationRequest} 的组装捷径。原先散在
 * {@code AdminEndToEndTest} 里，计划 5 的 BuilderLoop / CLI 测试共用，抽到这里。
 *
 * <p>
 * 约定：{@link GenerationRequest#engine()} 由调用方按 {@code selectedModel} 构造（这里是
 * {@code new AdminEngine(selection)}），{@code WorkflowGenerator} / {@code BuilderLoop} 只透传。
 */
public final class AdminFixtures {

	/** 选定模型（写进节点的模型三元组）：provider 是 admin 库里的 provider id。 */
	public static final ModelSelection SELECTION = new ModelSelection("9ec8c04a", "GLM-5.3-Flash", "chat");

	/** 缺省指令（配 {@link #request(LlmClient, List)} 的两参捷径）。 */
	public static final String INSTRUCTION = "Recommend attractions for a city.";

	/** 三节点计划：node1 = Start（带入口变量 city）、node2 = LLM、node3 = End。 */
	public static final String PLAN = "{\"title\":\"City Guide\",\"description\":\"Recommend attractions for a city.\","
			+ "\"app_name\":\"City Guide\",\"icon\":\"📍\","
			+ "\"start_inputs\":[{\"variable\":\"city\",\"label\":\"City\",\"type\":\"String\"}],"
			+ "\"nodes\":[{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"Start\",\"purpose\":\"Collect the city.\"},"
			+ "{\"id\":\"node2\",\"label\":\"Recommend\",\"node_type\":\"LLM\",\"purpose\":\"Recommend three attractions.\"},"
			+ "{\"id\":\"node3\",\"label\":\"End\",\"node_type\":\"End\",\"purpose\":\"Return the recommendations.\"}],"
			+ "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"},{\"source\":\"node2\",\"target\":\"node3\"}]}";

	/** 逐节点的构建器配置（ScriptedModel 按 {@code id=<计划节点 id>, type=} 命中）。 */
	public static final Map<String, String> CONFIGS = Map.of(
			"node1", "{\"input_params\":[],\"output_params\":[{\"key\":\"city\",\"type\":\"String\",\"desc\":\"City\"}],\"node_param\":{}}",
			"node2", "{\"input_params\":[],\"output_params\":[],\"node_param\":{\"sys_prompt_content\":\"You are a travel guide.\",\"prompt_content\":\"推荐 ${node1.city} 的三个景点。\","
					+ "\"model_config\":{\"model_id\":\"whatever\",\"provider\":\"x\",\"mode\":\"chat\"}}}",
			"node3", "{\"input_params\":[],\"output_params\":[],\"node_param\":{\"output_type\":\"text\",\"text_template\":\"${node2.output}\",\"json_params\":[]}}");

	/**
	 * Script 生产者的三节点计划：Start → Script → End。重试用例用它复现 {@code UNRESOLVED_REFERENCE}——
	 * admin 对 LLM 恒定暴露 {@code output}（{@code AdminOutputDeclarations.soleDeclaredVariable}），其坏引用会被
	 * 变量调和修复成 {@code output}；admin 对 Script 不猜输出，坏引用才能活到结构校验。
	 */
	public static final String SCRIPT_PLAN = "{\"title\":\"Poem\",\"description\":\"Write a poem about a city.\","
			+ "\"nodes\":[{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"Start\",\"purpose\":\"Collect the city.\"},"
			+ "{\"id\":\"node2\",\"label\":\"Poem\",\"node_type\":\"Script\",\"purpose\":\"Generate a short poem.\"},"
			+ "{\"id\":\"node3\",\"label\":\"End\",\"node_type\":\"End\",\"purpose\":\"Return the poem.\"}],"
			+ "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"},{\"source\":\"node2\",\"target\":\"node3\"}]}";

	/**
	 * Script 夹具的逐节点配置：Script 声明唯一输出 {@code result}（node id 消毒后是 {@code Script_080o}），
	 * End 引用它。坏配置（{@code output_params} 为空）见 {@code BuilderLoopTest.SCRIPT_BAD_SCRIPT_CONFIG}。
	 */
	public static final Map<String, String> SCRIPT_CONFIGS = Map.of(
			"node1", "{\"input_params\":[],\"output_params\":[{\"key\":\"city\",\"type\":\"String\",\"desc\":\"City\"}],\"node_param\":{}}",
			"node2", "{\"input_params\":[{\"key\":\"text\",\"value_from\":\"refer\",\"value\":\"${Start_115t.city}\",\"type\":\"String\"}],"
					+ "\"output_params\":[{\"key\":\"result\",\"type\":\"String\",\"desc\":\"\"}],"
					+ "\"node_param\":{\"script_content\":\"return text;\"}}",
			"node3", "{\"input_params\":[],\"output_params\":[],\"node_param\":{\"output_type\":\"text\","
					+ "\"text_template\":\"${Script_080o.result}\",\"json_params\":[]}}");

	private AdminFixtures() {
	}

	/** 缺省指令与选定模型、无知识库、给定工具目录的请求。 */
	public static GenerationRequest request(LlmClient model, List<ToolCatalogueEntry> tools) {
		return request(model, tools, INSTRUCTION, SELECTION);
	}

	/** 自定义指令与选定模型：引擎要用同一个 selection 构造（选定模型的盖写才一致）。 */
	public static GenerationRequest request(LlmClient model, List<ToolCatalogueEntry> tools, String instruction,
			ModelSelection selection) {
		return new GenerationRequest(instruction, "", model, Map.of(), null, selection, new AdminEngine(selection),
				new AdminPromptTemplates(), List.of(), tools, null, 4, null, null);
	}

}
