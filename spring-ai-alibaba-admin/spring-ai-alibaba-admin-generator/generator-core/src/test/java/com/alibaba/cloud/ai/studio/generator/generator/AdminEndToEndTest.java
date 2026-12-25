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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.alibaba.cloud.ai.studio.generator.admin.AdminEngine;
import com.alibaba.cloud.ai.studio.generator.admin.AdminPromptTemplates;
import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogueEntry;
import com.alibaba.cloud.ai.studio.generator.llm.LlmClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * admin 引擎 + admin 提示词的端到端管线测试：Planner → 并行 Builder → 装配 → 水合 → 后处理 → 校验。
 * 断言来自任务 7 简报（控制者 2026-12-25 逐字给定期望值）。
 */
class AdminEndToEndTest {

	private static final String PLAN = "{\"title\":\"City Guide\",\"description\":\"Recommend attractions for a city.\",\"app_name\":\"City Guide\",\"icon\":\"📍\","
			+ "\"start_inputs\":[{\"variable\":\"city\",\"label\":\"City\",\"type\":\"String\"}],"
			+ "\"nodes\":[{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"Start\",\"purpose\":\"Collect the city.\"},"
			+ "{\"id\":\"node2\",\"label\":\"Recommend\",\"node_type\":\"LLM\",\"purpose\":\"Recommend three attractions.\"},"
			+ "{\"id\":\"node3\",\"label\":\"End\",\"node_type\":\"End\",\"purpose\":\"Return the recommendations.\"}],"
			+ "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"},{\"source\":\"node2\",\"target\":\"node3\"}]}";

	private static final Map<String, String> CONFIGS = Map.of(
			"node1", "{\"input_params\":[],\"output_params\":[{\"key\":\"city\",\"type\":\"String\",\"desc\":\"City\"}],\"node_param\":{}}",
			"node2", "{\"input_params\":[],\"output_params\":[],\"node_param\":{\"sys_prompt_content\":\"You are a travel guide.\",\"prompt_content\":\"推荐 ${node1.city} 的三个景点。\","
					+ "\"model_config\":{\"model_id\":\"whatever\",\"provider\":\"x\",\"mode\":\"chat\"}}}",
			"node3", "{\"input_params\":[],\"output_params\":[],\"node_param\":{\"output_type\":\"text\",\"text_template\":\"${node2.output}\",\"json_params\":[]}}");

	@Test
	void happyPathProducesTheAdminConfig() {
		GenerateResult result = WorkflowGenerator.generateResult(request(new ScriptedModel(PLAN, CONFIGS), List.of()));
		assertEquals("", result.error());
		assertEquals(List.of(), result.errors());
		assertEquals("City Guide", result.appName());
		assertEquals("📍", result.icon());
		assertEquals("Recommend attractions for a city.", result.message());
		assertEquals(Json.readMap("{\"nodes\":["
				+ "{\"id\":\"Start_115t\",\"name\":\"Start\",\"desc\":\"Collect the city.\",\"config\":{\"input_params\":[],\"output_params\":[{\"key\":\"city\",\"type\":\"String\",\"desc\":\"City\"}],\"node_param\":{}},\"position\":{\"x\":12,\"y\":12},\"width\":320,\"type\":\"Start\"},"
				+ "{\"id\":\"LLM_080o\",\"name\":\"Recommend\",\"desc\":\"Recommend three attractions.\",\"config\":{\"input_params\":[],\"output_params\":[],\"node_param\":{\"sys_prompt_content\":\"You are a travel guide.\","
				+ "\"prompt_content\":\"推荐 ${Start_115t.city} 的三个景点。\",\"model_config\":{\"model_id\":\"GLM-5.3-Flash\",\"provider\":\"9ec8c04a\",\"mode\":\"chat\",\"params\":[],\"vision_config\":{\"enable\":false,\"params\":[]}}}},\"position\":{\"x\":482,\"y\":12},\"width\":320,\"type\":\"LLM\"},"
				+ "{\"id\":\"End_0txk\",\"name\":\"End\",\"desc\":\"Return the recommendations.\",\"config\":{\"input_params\":[],\"output_params\":[],\"node_param\":{\"output_type\":\"text\",\"text_template\":\"${LLM_080o.output}\",\"json_params\":[]}},\"position\":{\"x\":952,\"y\":12},\"width\":320,\"type\":\"End\"}],"
				+ "\"edges\":[{\"id\":\"Start_115t-Start_115t-LLM_080o-LLM_080o\",\"source\":\"Start_115t\",\"target\":\"LLM_080o\",\"source_handle\":\"Start_115t\",\"target_handle\":\"LLM_080o\"},"
				+ "{\"id\":\"LLM_080o-LLM_080o-End_0txk-End_0txk\",\"source\":\"LLM_080o\",\"target\":\"End_0txk\",\"source_handle\":\"LLM_080o\",\"target_handle\":\"End_0txk\"}],"
				+ "\"global_config\":{\"history_config\":{\"history_switch\":false,\"history_max_round\":5},\"variable_config\":{\"conversation_params\":[]}}}"), result.config());
	}

	@Test
	void eventsArePlanThenResult() {
		List<GenerationEvent> events = new ArrayList<>();
		WorkflowGenerator.generate(request(new ScriptedModel(PLAN, CONFIGS), List.of())).forEachRemaining(events::add);
		assertEquals(2, events.size());
		assertEquals("City Guide", ((GenerationEvent.Plan) events.get(0)).event().title());
		assertEquals("", ((GenerationEvent.Result) events.get(1)).result().error());
	}

	@Test
	void boundaryGuardRejectsBeforeAnyModelCall() {
		ScriptedModel model = new ScriptedModel(PLAN, CONFIGS);
		GenerateResult blank = WorkflowGenerator.generateResult(request(model, List.of(), "   "));
		assertEquals(List.of(ErrorCode.EMPTY_INSTRUCTION), codes(blank.errors()));
		assertEquals("Instruction is required", blank.error());
		assertEquals(GenerateResult.emptyConfig(), blank.config());
		GenerateResult tooLong = WorkflowGenerator.generateResult(request(model, List.of(), "x".repeat(10_001)));
		assertEquals(List.of(ErrorCode.INSTRUCTION_TOO_LONG), codes(tooLong.errors()));
		assertEquals(0, model.plannerCalls);
	}

	@Test
	void emptyPlanAndPlannerGarbageProduceTheDifyEnvelopes() {
		GenerateResult empty = WorkflowGenerator
			.generateResult(request(new ScriptedModel("{\"title\":\"t\",\"nodes\":[],\"edges\":[]}", Map.of()), List.of()));
		assertEquals(List.of(ErrorCode.EMPTY_PLAN), codes(empty.errors()));
		assertEquals("Planner returned no nodes", empty.errors().get(0).detail());
		assertEquals(GenerateResult.emptyConfig(), empty.config());
		ScriptedModel garbage = new ScriptedModel(PLAN, CONFIGS);
		garbage.plannerResponses = List.of("not json at all", "still not json");
		GenerateResult bad = WorkflowGenerator.generateResult(request(garbage, List.of()));
		assertEquals(List.of(ErrorCode.INVALID_JSON), codes(bad.errors()));
		assertEquals(2, garbage.plannerCalls);
		assertEquals(0, garbage.builderCalls);
	}

	@Test
	void knowledgeBasesAndModelReachThePrompts() {
		ScriptedModel model = new ScriptedModel(PLAN, CONFIGS);
		WorkflowGenerator.generateResult(
				request(model, List.of(Map.of("kb_id", "2133384050470051841", "name", "Regulations", "description", "公司规章制度"))));
		assertEquals(true, model.plannerMessages.get(1).content().contains("2133384050470051841"));
		assertEquals(true, model.messagesByNode.get("node2").get(0).get(1).content().contains("GLM-5.3-Flash"));
		assertEquals(4, model.calls); // Planner + 3 个 Builder
	}

	/**
	 * admin 的工具节点（MCP）走完整条流水线：Builder 的提示词拿到选中工具的精确身份段（admin 的
	 * {@code node_param} 键，不是 Dify 的 {@code provider_id}），装配后的节点被水合成可信元数据。这条端到端
	 * 用例同时钉住流水线把引擎的工具类型表传给水合（传错集合时权威选择在 {@code plannedToolSelectorErrors}
	 * 里命中不了，后面的水合与提示词都会静默退化）。
	 */
	@Test
	void anMcpNodeGetsTheSelectedToolIdentityAndIsHydrated() {
		String plan = "{\"title\":\"Weather\",\"description\":\"Report the weather.\",\"nodes\":["
				+ "{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"Start\",\"purpose\":\"Collect the city.\"},"
				+ "{\"id\":\"node2\",\"label\":\"Forecast\",\"node_type\":\"MCP\","
				+ "\"purpose\":\"Use weather_server/forecast to look the city up.\"},"
				+ "{\"id\":\"node3\",\"label\":\"End\",\"node_type\":\"End\",\"purpose\":\"Return the forecast.\"}],"
				+ "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"},{\"source\":\"node2\",\"target\":\"node3\"}]}";
		Map<String, String> configs = Map.of(
				"node1", "{\"input_params\":[],\"output_params\":[{\"key\":\"city\",\"type\":\"String\",\"desc\":\"City\"}],\"node_param\":{}}",
				"node2", "{\"input_params\":[{\"key\":\"city\",\"value\":\"${Start_115t.city}\",\"value_from\":\"refer\","
						+ "\"type\":\"String\",\"desc\":\"\"}],\"output_params\":[],\"node_param\":{}}",
				"node3", "{\"input_params\":[],\"output_params\":[],\"node_param\":{\"output_type\":\"text\","
						+ "\"text_template\":\"${MCP_080o.output}\",\"json_params\":[]}}");
		ToolCatalogueEntry entry = new ToolCatalogueEntry("weather_server", "mcp", "forecast", "Forecast",
				"Look up the forecast.", List.of(Map.of("key", "city", "type", "String", "desc", "Target city")),
				List.of(Map.of("key", "output", "type", "String", "desc", "")), Map.of("server_name", "weather"));
		ScriptedModel model = new ScriptedModel(plan, configs);

		GenerateResult result = request(model, List.of(), List.of(entry));

		assertEquals("", result.error());
		String mcpPrompt = userPrompt(model, "node2");
		assertTrue(mcpPrompt.contains("# Selected installed tool"), mcpPrompt);
		assertTrue(mcpPrompt.contains("\"server_code\":\"weather_server\""), mcpPrompt);
		assertFalse(mcpPrompt.contains("provider_id"), mcpPrompt);
		// 非工具节点没有目录段
		assertFalse(userPrompt(model, "node3").contains("# Selected installed tool"));

		Map<String, Object> mcp = ((List<?>) result.config().get("nodes")).stream()
			.map(AdminEndToEndTest::castMap)
			.filter(node -> "MCP".equals(node.get("type")))
			.findFirst()
			.orElseThrow();
		Map<String, Object> nodeParam = castMap(castMap(mcp.get("config")).get("node_param"));
		assertEquals("weather_server", nodeParam.get("server_code"));
		assertEquals("weather", nodeParam.get("server_name"));
		assertEquals("forecast", nodeParam.get("tool_name"));
	}

	private static String userPrompt(ScriptedModel model, String nodeId) {
		List<LlmClient.Message> messages = model.messagesByNode.get(nodeId).get(0);
		return messages.get(messages.size() - 1).content();
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> castMap(Object value) {
		return (Map<String, Object>) value;
	}

	private static GenerationRequest request(LlmClient model, List<Map<String, Object>> knowledgeBases) {
		return request(model, knowledgeBases, "Recommend attractions for a city.");
	}

	private static GenerationRequest request(LlmClient model, List<Map<String, Object>> knowledgeBases,
			String instruction) {
		return request(model, knowledgeBases, instruction, List.of());
	}

	private static GenerateResult request(LlmClient model, List<Map<String, Object>> knowledgeBases,
			List<ToolCatalogueEntry> catalogue) {
		return WorkflowGenerator.generateResult(
				request(model, knowledgeBases, "Recommend attractions for a city.", catalogue));
	}

	private static GenerationRequest request(LlmClient model, List<Map<String, Object>> knowledgeBases,
			String instruction, List<ToolCatalogueEntry> catalogue) {
		ModelSelection selection = new ModelSelection("9ec8c04a", "GLM-5.3-Flash", "chat");
		return new GenerationRequest(instruction, "", model, Map.of(), null, selection, new AdminEngine(selection),
				new AdminPromptTemplates(), knowledgeBases, catalogue, null, 4, null, null);
	}

	private static List<ErrorCode> codes(List<GenerateError> errors) {
		return errors.stream().map(GenerateError::code).toList();
	}

}
