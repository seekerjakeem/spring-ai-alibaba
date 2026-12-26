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
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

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
 *
 * <p>
 * 期望值的出处（如实说明）：{@code happyPathProducesTheAdminConfig} 的整份配置按<b>实测输出</b>写——任务 7 简报里
 * 手写的那份字面量本身不是合法 JSON，且把 {@code End} 的 x 写成 942（实际是 12 + 2×470 = 952，步长见
 * {@code AdminEngine.layoutXStep()}）、把 {@code type} 键写在前面（实际在末尾，见
 * {@code AdminNodeShape.node()} 对 13 份完整样例的实测）。其余用例的行为对照 Dify {@code runner.py}
 * 732-942 与 {@code generator.py:558-583}，是任务 7 审查（17 个变异里 9 个存活）之后补的钉子。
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
		// 信封的 error 与结构化的 detail 是两句不同的话（generator.py:566-582：控制器在这里直接拼响应）
		assertEquals("Instruction is too long", tooLong.error());
		assertEquals("Instruction and ideal output must each be at most 10000 characters",
				tooLong.errors().get(0).detail());
		assertEquals(GenerateResult.emptyConfig(), tooLong.config());
		// 元数据全空（审查 N28）
		assertEquals("", tooLong.appName());
		assertEquals("", tooLong.icon());
		assertEquals("", tooLong.message());
		assertEquals(0, model.calls);
	}

	/** 理想输出单独超限也要被拒——上游 {@code or len(args.ideal_output) > …} 的那半边（generator.py:573）。 */
	@Test
	void idealOutputOverTheCapIsRejectedBeforeAnyModelCall() {
		ScriptedModel model = new ScriptedModel(PLAN, CONFIGS);
		GenerateResult result = WorkflowGenerator.generateResult(request(model, "ok", "y".repeat(10_001)));
		assertEquals(List.of(ErrorCode.INSTRUCTION_TOO_LONG), codes(result));
		assertEquals("Instruction is too long", result.error());
		assertEquals(0, model.calls);
	}

	/** 恰好 10000 放行（严格大于才拒）；指令与理想输出各自计。 */
	@Test
	void exactlyAtTheCapPassesTheGuard() {
		ScriptedModel model = new ScriptedModel(PLAN, CONFIGS);
		GenerateResult result = WorkflowGenerator
			.generateResult(request(model, "x".repeat(10_000), "y".repeat(10_000)));
		assertEquals("", result.error());
		assertEquals(4, model.calls);
	}

	/**
	 * 长度按<b>码点</b>计（Python 的 {@code len()}），不是 UTF-16 码元：10000 个 emoji 是 20000 个码元但只有
	 * 10000 个码点，要放行；10001 个才拒。模块其余长度判定（{@code ToolCatalogue}、{@code OutputContracts}）同此。
	 */
	@Test
	void guardLengthIsCountedInCodePoints() {
		ScriptedModel atCap = new ScriptedModel(PLAN, CONFIGS);
		GenerateResult passes = WorkflowGenerator
			.generateResult(request(atCap, "😀".repeat(10_000), "😀".repeat(10_000)));
		assertEquals("", passes.error());
		assertEquals(4, atCap.calls);

		ScriptedModel overCap = new ScriptedModel(PLAN, CONFIGS);
		GenerateResult rejected = WorkflowGenerator.generateResult(request(overCap, "😀".repeat(10_001), ""));
		assertEquals(List.of(ErrorCode.INSTRUCTION_TOO_LONG), codes(rejected.errors()));
		assertEquals(0, overCap.calls);
	}

	/** Plan 事件在任何 Builder 模型调用之前就能被消费（{@code WorkflowGenerator.generate} 的 Javadoc 承诺）。 */
	@Test
	void planEventIsDeliveredBeforeAnyBuilderCall() {
		ScriptedModel model = new ScriptedModel(PLAN, CONFIGS);
		Iterator<GenerationEvent> events = WorkflowGenerator.generate(request(model, List.of()));
		assertTrue(events.hasNext());
		GenerationEvent first = events.next();
		assertTrue(first instanceof GenerationEvent.Plan, "first event: " + first);
		assertEquals(1, model.plannerCalls, "only the planner has talked to the model so far");
		assertEquals(0, model.builderCalls);
		assertTrue(model.messagesByNode.isEmpty());
		GenerationEvent second = events.next();
		assertTrue(second instanceof GenerationEvent.Result);
		assertFalse(events.hasNext());
		assertEquals("", ((GenerationEvent.Result) second).result().error());
		assertEquals(4, model.calls);
	}

	/**
	 * {@code MODEL_ERROR} 的 detail 带 {@code _run_stage} 的阶段前缀（runner.py:941）；Planner 失败时不发
	 * Plan 事件、Builder 失败时先发 Plan。
	 */
	@Test
	void modelErrorDetailCarriesTheStagePrefix() {
		GenerateResult planner = WorkflowGenerator.generateResult(request(failing("planner exploded"), "x", ""));
		assertEquals(List.of(ErrorCode.MODEL_ERROR), codes(planner));
		assertEquals("Failed to plan workflow: planner exploded", planner.errors().get(0).detail());
		assertEquals(List.of(), planner.config().get("nodes"));

		ScriptedModel base = new ScriptedModel(PLAN, CONFIGS);
		LlmClient builderBoom = builderBoomModel(base);
		List<GenerationEvent> events = new ArrayList<>();
		WorkflowGenerator.generate(request(builderBoom, "x", "")).forEachRemaining(events::add);
		assertEquals(2, events.size(), "Plan is still delivered before the builder failure");
		GenerateResult built = ((GenerationEvent.Result) events.get(1)).result();
		assertEquals(List.of(ErrorCode.MODEL_ERROR), codes(built));
		assertEquals("Failed to build workflow graph: provider exploded", built.errors().get(0).detail());
		assertEquals(List.of(), built.config().get("nodes"));
	}

	/**
	 * 计划里带 {@code provider_type} 却解析不了的工具选择器 → 在 Plan 事件之前就只发一个 {@code UNKNOWN_TOOL}
	 * 的 Result（runner.py:795-803 的 selection_errors 分支；authoritative = 带类型，或目录里多类型同名）。
	 */
	@Test
	void unresolvedToolSelectorFailsBeforeThePlanEvent() {
		String plan = "{\"title\":\"Weather\",\"description\":\"Report the weather.\",\"nodes\":["
				+ "{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"Start\",\"purpose\":\"Collect the city.\"},"
				+ "{\"id\":\"node2\",\"label\":\"Forecast\",\"node_type\":\"MCP\",\"purpose\":\"Look the city up.\","
				+ "\"tool\":{\"provider_id\":\"ghost_server\",\"tool_name\":\"nope\",\"provider_type\":\"mcp\"}},"
				+ "{\"id\":\"node3\",\"label\":\"End\",\"node_type\":\"End\",\"purpose\":\"Return the forecast.\"}],"
				+ "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"},{\"source\":\"node2\",\"target\":\"node3\"}]}";
		ScriptedModel model = new ScriptedModel(plan, Map.of("node1", "{}", "node2", "{}", "node3", "{}"));
		ToolCatalogueEntry entry = new ToolCatalogueEntry("weather_server", "mcp", "forecast", "Forecast", null, null,
				null, Map.of());
		List<GenerationEvent> events = new ArrayList<>();
		WorkflowGenerator.generate(request(model, List.of(), List.of(entry))).forEachRemaining(events::add);
		assertEquals(1, events.size());
		GenerateResult result = ((GenerationEvent.Result) events.get(0)).result();
		assertEquals(List.of(ErrorCode.UNKNOWN_TOOL), codes(result));
		assertEquals("Planned Tool identity is unavailable or ambiguous; select an exact installed provider type.",
				result.errors().get(0).detail());
		assertEquals(List.of(), result.config().get("nodes"));
		assertEquals(1, model.plannerCalls);
		assertEquals(0, model.builderCalls);
	}

	/**
	 * 校验上下文带着选定模型的键（{@code provider/model_id}）：用模型的节点若没被盖成选定模型（这里的引擎是
	 * 不带选定模型构造的），模型键不在集合里就报 {@code UNKNOWN_RESOURCE}。这也钉住一条使用约定——
	 * {@code AdminEngine} 要用与请求相同的选定模型构造，修复阶段才会盖模型。
	 */
	@Test
	void validationCarriesTheSelectedModelKey() {
		ScriptedModel model = new ScriptedModel(PLAN, CONFIGS);
		GenerateResult result = WorkflowGenerator.generateResult(request(model, List.of(), new AdminEngine()));
		assertEquals(List.of(ErrorCode.UNKNOWN_RESOURCE), codes(result));
		assertEquals("x/whatever is not in the resource catalogue", result.errors().get(0).detail());
		assertEquals("LLM_080o", result.errors().get(0).nodeId());
		// 对照：引擎带同一个选定模型时，节点被盖成它，校验通过
		assertEquals("", WorkflowGenerator
			.generateResult(request(new ScriptedModel(PLAN, CONFIGS), List.of(), new AdminEngine(SELECTION)))
			.error());
	}

	/**
	 * 校验上下文带着请求里的知识库 id：Retrieval 节点引用了清单外的知识库就报 {@code UNKNOWN_RESOURCE}；
	 * 请求不带知识库清单（{@code null}）时不查这一项。
	 */
	@Test
	void validationCarriesTheKnowledgeBaseIds() {
		String plan = "{\"title\":\"FAQ\",\"description\":\"Answer from the handbook.\",\"nodes\":["
				+ "{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"Start\",\"purpose\":\"Collect the question.\"},"
				+ "{\"id\":\"node2\",\"label\":\"Lookup\",\"node_type\":\"Retrieval\",\"purpose\":\"Search the handbook.\"},"
				+ "{\"id\":\"node3\",\"label\":\"End\",\"node_type\":\"End\",\"purpose\":\"Return the answer.\"}],"
				+ "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"},{\"source\":\"node2\",\"target\":\"node3\"}]}";
		Map<String, String> configs = new java.util.LinkedHashMap<>(Map.of(
				"node1", "{\"input_params\":[],\"output_params\":[{\"key\":\"question\",\"type\":\"String\",\"desc\":\"\"}],\"node_param\":{}}",
				"node2", retrievalConfig("[\"ghost_kb\"]"),
				"node3", "{\"input_params\":[],\"output_params\":[],\"node_param\":{\"output_type\":\"text\","
						+ "\"text_template\":\"answered\",\"json_params\":[]}}"));
		List<Map<String, Object>> handbook = List
			.of(Map.of("kb_id", "2133384050470051841", "name", "Handbook", "description", "员工手册"));

		GenerateResult ghost = WorkflowGenerator.generateResult(request(new ScriptedModel(plan, configs), handbook));
		assertEquals(List.of(ErrorCode.UNKNOWN_RESOURCE), codes(ghost), ghost.errors().toString());
		assertEquals("ghost_kb is not in the resource catalogue", ghost.errors().get(0).detail());
		// 错误落到具体节点上：计划里的 node2 被消毒成「类型码 + 后缀」的 admin id（实测）
		assertEquals("Retrieval_080o", ghost.errors().get(0).nodeId());

		configs.put("node2", retrievalConfig("[\"2133384050470051841\"]"));
		GenerateResult known = WorkflowGenerator.generateResult(request(new ScriptedModel(plan, configs), handbook));
		assertEquals(List.of(), codes(known), known.errors().toString());

		// 请求不带知识库清单（null）= 不查这一项
		configs.put("node2", retrievalConfig("[\"ghost_kb\"]"));
		GenerateResult noCatalogue = WorkflowGenerator
			.generateResult(request(new ScriptedModel(plan, configs), null));
		assertEquals(List.of(), codes(noCatalogue), noCatalogue.errors().toString());
	}

	/**
	 * 流水线的四条日志与上游逐条对应（runner.py:872 构建器完成 INFO、911 结构校验失败 WARNING、936 阶段错误
	 * WARNING、941 其它异常带栈 SEVERE）。阶段错误的日志只带异常自己的消息，不带栈——阶段异常的消息里本来
	 * 就不含模型响应原文。
	 */
	@Test
	void pipelineLogsMirrorTheUpstreamOnes() {
		List<LogRecord> records = new ArrayList<>();
		Handler handler = new Handler() {
			@Override
			public void publish(LogRecord record) {
				records.add(record);
			}

			@Override
			public void flush() {
			}

			@Override
			public void close() {
			}
		};
		Logger logger = Logger.getLogger(WorkflowGenerator.class.getName());
		logger.addHandler(handler);
		try {
			// ① 模型自己炸了 → MODEL_ERROR，带栈的 SEVERE（Planner 与 Builder 各一次——审查 N09）
			WorkflowGenerator.generateResult(request(failing("planner exploded"), "x", ""));
			WorkflowGenerator.generate(request(builderBoomModel(new ScriptedModel(PLAN, CONFIGS)), "x", ""))
				.forEachRemaining(event -> { });
			// ② 阶段 JSON 错误 → INVALID_JSON，只记消息的 WARNING
			ScriptedModel garbage = new ScriptedModel(PLAN, CONFIGS);
			garbage.plannerResponses = List.of("not json at all", "still not json");
			WorkflowGenerator.generateResult(request(garbage, List.of()));
			// ③ 缺 End 节点 → 结构校验失败：构建器完成的 INFO + 校验失败的 WARNING
			String noEnd = "{\"title\":\"No end\",\"description\":\"x\",\"nodes\":["
					+ "{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"Start\",\"purpose\":\"x\"},"
					+ "{\"id\":\"node2\",\"label\":\"Answer\",\"node_type\":\"LLM\",\"purpose\":\"x\"}],"
					+ "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"}]}";
			GenerateResult invalid = WorkflowGenerator.generateResult(request(new ScriptedModel(noEnd, Map.of(
					"node1", "{\"input_params\":[],\"output_params\":[],\"node_param\":{}}",
					"node2", "{\"input_params\":[],\"output_params\":[],\"node_param\":{\"sys_prompt_content\":\"a\","
							+ "\"prompt_content\":\"b\",\"model_config\":{\"model_id\":\"whatever\",\"provider\":\"x\"}}}")),
					List.of()));
			assertEquals(List.of(ErrorCode.MISSING_TERMINAL, ErrorCode.MISSING_SUCCESSOR), codes(invalid));
		}
		finally {
			logger.removeHandler(handler);
		}

		List<LogRecord> severe = records.stream().filter(r -> r.getLevel() == Level.SEVERE).toList();
		assertEquals(2, severe.size(), () -> "severe: " + describe(records));
		// Planner 先炸（阶段名小写进日志，runner.py:941 的 stage.lower()）
		assertEquals("Workflow generator: planner step failed", severe.get(0).getMessage());
		assertTrue(severe.get(0).getThrown() instanceof RuntimeException runtimeException
				&& "planner exploded".equals(runtimeException.getMessage()), "stack of the model failure");
		// Builder 阶段的异常也记同一句（阶段名不同——审查 N09）
		assertEquals("Workflow generator: builder step failed", severe.get(1).getMessage());
		assertTrue(severe.get(1).getThrown() instanceof RuntimeException runtimeException
				&& "provider exploded".equals(runtimeException.getMessage()), "stack of the builder failure");

		List<String> warnings = records.stream().filter(r -> r.getLevel() == Level.WARNING)
			.map(LogRecord::getMessage).toList();
		assertTrue(warnings.stream().anyMatch(m -> m.startsWith("Workflow generator: Planner JSON invalid: ")),
				() -> "stage warning: " + warnings);
		// 整句按上游 repr 钉死：code 是 StrEnum 成员（<EnumName.VALUE: 'VALUE'>），键序 code、detail、node_id
		assertTrue(warnings.stream().anyMatch(m -> m.equals("Workflow generator: structural validation failed: "
				+ "[{'code': <WorkflowGenerateErrorCode.MISSING_TERMINAL: 'MISSING_TERMINAL'>, 'detail': "
				+ "\"Workflow must end with at least one 'End' node\"}, "
				+ "{'code': <WorkflowGenerateErrorCode.MISSING_SUCCESSOR: 'MISSING_SUCCESSOR'>, 'detail': "
				+ "\"Node 'LLM_080o' has no successor node\", 'node_id': 'LLM_080o'}]")),
				() -> "structural warning: " + warnings);
		assertTrue(records.stream().filter(r -> r.getLevel() == Level.WARNING).noneMatch(r -> r.getThrown() != null),
				"stage / structural warnings carry no stack");

		assertTrue(records.stream().anyMatch(r -> r.getLevel() == Level.INFO && r.getMessage()
			.matches("Workflow generator: node builders completed nodes=2 elapsed_ms=[0-9]+\\.[0-9]")),
				() -> "builders completed info: " + describe(records));
	}

	private static String describe(List<LogRecord> records) {
		return records.stream().map(r -> r.getLevel() + " " + r.getMessage()).toList().toString();
	}

	/** admin Retrieval 节点的最小 config（形状同 {@code AdminNodeSnippets} 的示例），知识库 id 由参数给。 */
	private static String retrievalConfig(String knowledgeBaseIds) {
		return "{\"input_params\":[{\"key\":\"input\",\"value_from\":\"refer\",\"value\":\"${sys.query}\",\"type\":\"String\"}],"
				+ "\"output_params\":[{\"key\":\"chunk_list\",\"type\":\"Array<Object>\",\"desc\":\"\","
				+ "\"properties\":[{\"key\":\"text\",\"type\":\"String\"}]}],"
				+ "\"node_param\":{\"knowledge_base_ids\":" + knowledgeBaseIds
				+ ",\"prompt_strategy\":\"\",\"top_k\":10,\"similarity_threshold\":0.8}}";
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

		GenerateResult result = WorkflowGenerator.generateResult(request(model, List.of(), List.of(entry)));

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

	/** Planner 正常、Builder 每次调用都抛的模型（阶段失败的日志与信封用例共用）。 */
	private static LlmClient builderBoomModel(ScriptedModel base) {
		return new LlmClient() {
			@Override
			public String model() {
				return "builder-boom";
			}

			@Override
			public LlmResponse chat(List<Message> messages, Map<String, Object> params) {
				if (messages.get(0).content().toLowerCase(Locale.ROOT).contains("workflow planner")) {
					return base.chat(messages, params);
				}
				throw new RuntimeException("provider exploded");
			}
		};
	}

	private static String userPrompt(ScriptedModel model, String nodeId) {
		List<LlmClient.Message> messages = model.messagesByNode.get(nodeId).get(0);
		return messages.get(messages.size() - 1).content();
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> castMap(Object value) {
		return (Map<String, Object>) value;
	}

	/** 选定模型：引擎与请求要用同一个（见 {@link #validationCarriesTheSelectedModelKey}）。 */
	private static final ModelSelection SELECTION = new ModelSelection("9ec8c04a", "GLM-5.3-Flash", "chat");

	private static final String INSTRUCTION = "Recommend attractions for a city.";

	private static GenerationRequest request(LlmClient model, List<Map<String, Object>> knowledgeBases) {
		return request(model, INSTRUCTION, "", knowledgeBases, List.of(), new AdminEngine(SELECTION));
	}

	private static GenerationRequest request(LlmClient model, List<Map<String, Object>> knowledgeBases,
			String instruction) {
		return request(model, instruction, "", knowledgeBases, List.of(), new AdminEngine(SELECTION));
	}

	/** 自定义指令与理想输出（边界守卫、阶段失败用）；无知识库、无目录。 */
	private static GenerationRequest request(LlmClient model, String instruction, String idealOutput) {
		return request(model, instruction, idealOutput, List.of(), List.of(), new AdminEngine(SELECTION));
	}

	private static GenerationRequest request(LlmClient model, List<Map<String, Object>> knowledgeBases,
			List<ToolCatalogueEntry> catalogue) {
		return request(model, INSTRUCTION, "", knowledgeBases, catalogue, new AdminEngine(SELECTION));
	}

	/** 自定义引擎（选定模型的盖写是否发生由引擎决定）。 */
	private static GenerationRequest request(LlmClient model, List<Map<String, Object>> knowledgeBases,
			AdminEngine engine) {
		return request(model, INSTRUCTION, "", knowledgeBases, List.of(), engine);
	}

	private static GenerationRequest request(LlmClient model, String instruction, String idealOutput,
			List<Map<String, Object>> knowledgeBases, List<ToolCatalogueEntry> catalogue, AdminEngine engine) {
		return new GenerationRequest(instruction, idealOutput, model, Map.of(), null, SELECTION, engine,
				new AdminPromptTemplates(), knowledgeBases, catalogue, null, 4, null, null);
	}

	/** 每次调用都抛的模型（{@code MODEL_ERROR} 路径）。 */
	private static LlmClient failing(String message) {
		return new LlmClient() {
			@Override
			public String model() {
				return "always-fails";
			}

			@Override
			public LlmResponse chat(List<Message> messages, Map<String, Object> params) {
				throw new RuntimeException(message);
			}
		};
	}

	private static List<ErrorCode> codes(List<GenerateError> errors) {
		return errors.stream().map(GenerateError::code).toList();
	}

	private static List<ErrorCode> codes(GenerateResult result) {
		return codes(result.errors());
	}

}
