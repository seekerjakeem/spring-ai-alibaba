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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.alibaba.cloud.ai.studio.generator.generator.catalog.CatalogueRouting;
import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogue;
import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogueEntry;
import com.alibaba.cloud.ai.studio.generator.generator.engine.DifyTestEngine;
import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.LlmInvoker;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.Sleeper;
import com.alibaba.cloud.ai.studio.generator.generator.prompts.DifyPromptTemplates;
import com.alibaba.cloud.ai.studio.generator.llm.LlmClient;
import com.alibaba.cloud.ai.studio.generator.llm.PermanentLlmException;
import com.alibaba.cloud.ai.studio.generator.llm.TransientLlmException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 经完整流水线（{@code WorkflowGenerator.generateResult} / {@code generate}）的上游端到端用例合并——
 * 计划 4b 任务 7。断言逐条对照上游 {@code test_runner.py}（类名与行号写在每个用例的 Javadoc 里）；
 * 上游的 {@code _GraphFixtureModel} / {@code _ParallelBuilderModel} / 路由与推理夹具由
 * {@link ScriptedModel} / {@link RoutingScriptedModel} 加本类的几个包装模型承担。
 *
 * <h3>未移植清单（整类依赖未移植能力）</h3>
 * <ul>
 * <li>{@code TestAutoModeResolution}、{@code TestWorkflowGeneratorAdvancedChatMode}、
 * {@code TestWorkflowGeneratorRefine}、{@code TestWorkflowGeneratorFileVariables}、
 * {@code TestPostprocessGraphNormalizers}、{@code TestValidateStructureBranchHandlesAndHttpBodies}、
 * {@code TestNativeHttp*}、{@code TestKnownCodeToolOutputContract}、
 * {@code TestNativeConstantAndMutableProducerMessages}、{@code TestNativeEndPublicOutputMessages}
 * ——依赖 advanced-chat 模式、refine、文件变量与 native HTTP 合同等未移植能力。</li>
 * <li>{@code TestDynamicToolRouting::test_router_needs_no_tools_but_keeps_existing_refine_tool}（216）——
 * 依赖 refine 的既有图。</li>
 * <li>{@code TestWorkflowGeneratorFailurePaths::test_missing_result_event_falls_back_to_stamped_empty_envelope}
 * （2152）——需要 monkeypatch 事件迭代器，Java 没有 patch 缝。</li>
 * <li>{@code TestWorkflowGeneratorEdgeCases::test_structured_tool_selection_hydrates_trusted_installed_metadata}
 * （2524）与 {@code test_tool_hydration_skips_unrelated_nodes_and_can_resolve_from_graph_data}（2646）——
 * 断言的是 {@code provider_id} / {@code paramSchemas} / {@code tool_parameters} / {@code tool_configurations} /
 * {@code params} / {@code output_schema} 六个 admin 没有的键（任务 6 已把其行为按 admin 键映射移植进
 * {@code ToolHydratorTest}，见其类 Javadoc 的"补充说明 F"跳过清单）。2524 的<b>端到端形状</b>——工具节点的
 * Builder 拿到选中条目的身份段、装配后的节点被水合——由 admin 侧的
 * {@code AdminEndToEndTest::anMcpNodeGetsTheSelectedToolIdentityAndIsHydrated} 覆盖。</li>
 * <li>{@code TestWorkflowGeneratorVariableReferences::test_sys_query_is_resolved_in_advanced_chat_mode}（3409）——
 * advanced-chat 模式下 {@code sys.query} 的解析，依赖未移植的 advanced-chat 模式。</li>
 * <li>{@code TestSoleDeclaredVariable::test_existing_llm_context_placeholder_is_left_untouched}（2143）——断言
 * {@code _ensure_llm_context_placeholder}，它只被 {@code _insert_multi_retrieval_context_templates}（runner.py:2867，
 * Dify 专有的 template-transform 合并节点 + {@code {{#context#}}} 占位）使用，全模块未移植。该类其余 4 条
 * （2116 / 2125 / 2134 / 2138）是引擎直调用例，已在计划 4a 的 {@code DifyEngineTest} 移植，所以不在本类。</li>
 * <li>{@code TestWorkflowGeneratorStream::test_blocking_result_includes_resolved_mode}（5498）——
 * 单模式移植的信封不带 {@code mode} 键（事件里同样不带，见 stream 用例内的注释）。</li>
 * <li>{@code TestWorkflowGeneratorStream::test_stream_and_blocking_results_match} 与
 * {@code test_stream_emits_plan_then_result} 里对 {@code result["mode"]} / {@code plan["mode"]} 的两个子断言
 * ——同上，信封无 {@code mode}。</li>
 * </ul>
 */
class WorkflowGeneratorTest {

	// —— 通用夹具 ——

	/** Dify 侧的固定选定模型（上游用例的 provider="openai", model_name="gpt-4o", model_mode="chat"）。 */
	private static final ModelSelection OPENAI = new ModelSelection("openai", "gpt-4o", "chat");

	/** 瞬态重试的退避不真睡（上游 monkeypatch time.sleep 的对应物）。 */
	private static final Sleeper NO_BACKOFF = millis -> {
	};

	private static ToolCatalogueEntry toolEntry(String provider, String tool, String label, String description) {
		return new ToolCatalogueEntry(provider, "builtin", tool, label, description, List.of(), List.of(), null);
	}

	private static ToolCatalogueEntry toolEntry(String provider, String tool) {
		return toolEntry(provider, tool, "", "");
	}

	/** 全参请求（测试只挑关心的旋钮）。 */
	private static GenerationRequest request(LlmClient model, int workers, List<ToolCatalogueEntry> catalogue,
			Map<String, Object> modelParameters, String instruction, String idealOutput, Sleeper sleeper) {
		return new GenerationRequest(instruction, idealOutput, model, modelParameters, null, OPENAI,
				difyEngine(), DifyPromptTemplates.INSTANCE,
				null, catalogue, null, workers, null, sleeper);
	}

	private static WorkflowEngine difyEngine() {
		return new DifyTestEngine();
	}	private static GenerateResult generate(LlmClient model, String instruction) {
		return WorkflowGenerator.generateResult(request(model, 4, null, Map.of(), instruction, "", null));
	}

	private static GenerateResult generate(LlmClient model) {
		return generate(model, "Summarize a URL");
	}

	private static List<ErrorCode> codes(GenerateResult result) {
		return result.errors().stream().map(GenerateError::code).toList();
	}

	private static String userPrompt(ScriptedModel model, String nodeId) {
		List<LlmClient.Message> messages = model.messagesByNode.get(nodeId).get(0);
		return messages.get(messages.size() - 1).content();
	}

	/**
	 * 上游 {@code _GraphFixtureModel}（test_runner.py:47-113）的移植：把整图 builder 夹具拆成逐节点 config
	 * （去掉 type/title/desc/selected 四个共享键），并把图里的 id 与边回填进 planner 夹具。
	 */
	@SuppressWarnings("unchecked")
	private static ScriptedModel graphModel(String plannerJson, String builderGraphJson) {
		Map<String, Object> planner = Json.readMap(plannerJson);
		Map<String, Object> graph = Json.readMap(builderGraphJson);
		List<Map<String, Object>> graphNodes = new ArrayList<>();
		for (Object node : (List<Object>) graph.getOrDefault("nodes", List.of())) {
			if (node instanceof Map<?, ?> map) {
				graphNodes.add((Map<String, Object>) map);
			}
		}
		Set<Integer> usedIndexes = new java.util.HashSet<>();
		Map<String, Map<String, Object>> graphNodeByPlanId = new LinkedHashMap<>();
		List<?> rawPlannerNodes = (List<Object>) planner.getOrDefault("nodes", List.of());
		for (Object raw : rawPlannerNodes) {
			Map<String, Object> planNode = (Map<String, Object>) raw;
			String planType = planNode.get("node_type") instanceof String text ? text : "";
			String planLabel = planNode.get("label") instanceof String text ? text : "";
			int matchIndex = -1;
			for (int attempt = 0; attempt < 2 && matchIndex < 0; attempt++) {
				for (int index = 0; index < graphNodes.size(); index++) {
					if (usedIndexes.contains(index) || !(graphNodes.get(index).get("data") instanceof Map<?, ?> data)) {
						continue;
					}
					boolean typeMatches = planType.equals(data.get("type"));
					boolean titleMatches = attempt == 0 ? planLabel.equals(data.get("title")) : true;
					if (typeMatches && titleMatches) {
						matchIndex = index;
						break;
					}
				}
			}
			if (matchIndex < 0) {
				continue;
			}
			usedIndexes.add(matchIndex);
			Map<String, Object> graphNode = graphNodes.get(matchIndex);
			String nodeId = graphNode.get("id") instanceof String text ? text : String.valueOf(graphNode.get("id"));
			planNode.put("id", nodeId);
			if (truthy(graphNode.get("parentId"))) {
				planNode.put("parent", String.valueOf(graphNode.get("parentId")));
			}
			graphNodeByPlanId.put(nodeId, graphNode);
		}
		Set<String> planIds = new java.util.HashSet<>();
		for (Object raw : rawPlannerNodes) {
			planIds.add(String.valueOf(((Map<String, Object>) raw).get("id")));
		}
		List<Map<String, Object>> edges = new ArrayList<>();
		for (Object raw : (List<Object>) graph.getOrDefault("edges", List.of())) {
			if (raw instanceof Map<?, ?> edge && planIds.contains(edge.get("source"))
					&& planIds.contains(edge.get("target"))) {
				Map<String, Object> projected = new LinkedHashMap<>();
				for (String key : List.of("source", "target", "sourceHandle", "targetHandle")) {
					if (((Map<String, Object>) edge).containsKey(key)) {
						projected.put(key, ((Map<String, Object>) edge).get(key));
					}
				}
				edges.add(projected);
			}
		}
		planner.put("edges", edges);
		Map<String, String> configsByNode = new LinkedHashMap<>();
		for (Map.Entry<String, Map<String, Object>> entry : graphNodeByPlanId.entrySet()) {
			Map<String, Object> data = entry.getValue().get("data") instanceof Map<?, ?> map
					? Json.copy(map) : new LinkedHashMap<>();
			for (String sharedKey : List.of("type", "title", "desc", "selected")) {
				data.remove(sharedKey);
			}
			configsByNode.put(entry.getKey(), Json.write(data));
		}
		return new ScriptedModel(Json.write(planner), configsByNode);
	}

	private static boolean truthy(Object value) {
		if (value instanceof String text) {
			return !text.isEmpty();
		}
		return value != null && (! (value instanceof Boolean flag) || flag);
	}

	/** 捕获 {@link CatalogueRouting} 的 JUL 日志（上游 caplog 的对应物）。 */
	private static final class LogCapture {

		private final List<String> messages = new ArrayList<>();

		private final Handler handler = new Handler() {

			@Override
			public void publish(LogRecord record) {
				messages.add(record.getMessage());
			}

			@Override
			public void flush() {
			}

			@Override
			public void close() {
			}
		};

		private final Logger logger = Logger.getLogger(CatalogueRouting.class.getName());

		void attach() {
			logger.addHandler(handler);
		}

		void detach() {
			logger.removeHandler(handler);
		}

		String text() {
			return String.join("\n", messages);
		}
	}

	// —— 嵌套模型夹具 ——

	/** 一次性失败注入：第一次调用抛指定异常，之后全部委托给 base。 */
	private static final class FirstCallFailsModel implements LlmClient {

		private final LlmClient base;

		private final Supplier<? extends RuntimeException> failure;

		private final Object lock = new Object();

		private boolean fired;

		private int calls;

		FirstCallFailsModel(LlmClient base, Supplier<? extends RuntimeException> failure) {
			this.base = base;
			this.failure = failure;
		}

		/** 调用次数。Builder 并发调用，读与自增都要过锁（锁只护计数，不包住 {@code base.chat}，否则并发夹具的栅栏会超时）。 */
		int calls() {
			synchronized (lock) {
				return calls;
			}
		}

		@Override
		public String model() {
			return base.model();
		}

		@Override
		public LlmResponse chat(List<Message> messages, Map<String, Object> params) {
			synchronized (lock) {
				calls++;
				if (!fired) {
					fired = true;
					throw failure.get();
				}
			}
			return base.chat(messages, params);
		}
	}

	/** 恒抛指定异常并计数的模型（瞬态/永久错误的重试预算用）。 */
	private static final class AlwaysFailsModel implements LlmClient {

		private final Supplier<? extends RuntimeException> failure;

		private int calls;

		AlwaysFailsModel(Supplier<? extends RuntimeException> failure) {
			this.failure = failure;
		}

		@Override
		public String model() {
			return "always-fails";
		}

		@Override
		public LlmResponse chat(List<Message> messages, Map<String, Object> params) {
			calls++;
			throw failure.get();
		}
	}

	/** node1 立刻失败、node2 阻塞 300ms、node3 排队的单 worker 模型（上游 _FailFastModel）。 */
	private static final class FailFastModel implements LlmClient {

		private static final String PLANNER = "{\"title\":\"x\",\"description\":\"x\",\"nodes\":["
				+ "{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
				+ "{\"id\":\"node2\",\"label\":\"Mid\",\"node_type\":\"llm\",\"purpose\":\"x\"},"
				+ "{\"id\":\"node3\",\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}],"
				+ "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"},{\"source\":\"node2\",\"target\":\"node3\"}]}";

		private final List<String> builderCalls = new ArrayList<>();

		@Override
		public String model() {
			return "fail-fast";
		}

		@Override
		public LlmResponse chat(List<Message> messages, Map<String, Object> params) {
			if (messages.get(0).content().toLowerCase(Locale.ROOT).contains("workflow planner")) {
				return new LlmResponse(PLANNER, 0, 0);
			}
			String prompt = messages.stream().map(Message::content).collect(Collectors.joining("\n"));
			for (String nodeId : List.of("node1", "node2", "node3")) {
				if (!prompt.contains("id=" + nodeId + ", type=")) {
					continue;
				}
				builderCalls.add(nodeId);
				if (nodeId.equals("node1")) {
					throw new RuntimeException("permanent provider failure");
				}
				try {
					Thread.sleep(300);
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new IllegalStateException(e);
				}
				return new LlmResponse("{\"config\":{}}", 0, 0);
			}
			throw new AssertionError("unexpected builder call");
		}
	}

	/** 把一个阶段的回复包进推理信封的模型（上游 _ReasoningEnvelopeModel，test_runner.py:1132-1164）。 */
	private static final class ReasoningEnvelopeModel implements LlmClient {

		private final ScriptedModel base;

		private final String stage;

		private final List<String> answers;

		private final String prefix;

		ReasoningEnvelopeModel(ScriptedModel base, String stage, List<String> answers, String prefix) {
			this.base = base;
			this.stage = stage;
			this.answers = answers;
			this.prefix = prefix;
		}

		@Override
		public String model() {
			return base.model();
		}

		@Override
		public LlmResponse chat(List<Message> messages, Map<String, Object> params) {
			LlmResponse result = base.chat(messages, params);
			boolean isPlanner = messages.get(0).content().toLowerCase(Locale.ROOT).contains("workflow planner");
			String prompt = messages.stream().map(Message::content).collect(Collectors.joining("\n"));
			// 上游：is_target = is_planner if self._stage == "Planner" else not is_planner and "id=end, type=end" in prompt
			boolean isTarget = stage.equals("Planner") ? isPlanner
					: !isPlanner && prompt.contains("id=end, type=end");
			if (!isTarget) {
				return result;
			}
			String answer = result.text();
			if (answers != null) {
				int attempt = isPlanner ? base.plannerCalls : base.callsFor("end");
				answer = answers.get(Math.min(attempt - 1, answers.size() - 1));
			}
			return new LlmResponse(prefix + answer, 0, 0);
		}
	}

	/** 校验纠正反馈后才改正的模型（上游 _FeedbackDrivenModel，test_runner.py:1062-1088）。 */
	private static final class FeedbackDrivenModel implements LlmClient {

		private final ScriptedModel base;

		private final String stage;

		private final String rejected;

		private final String shape;

		private final String code;

		private int attempts;

		FeedbackDrivenModel(ScriptedModel base, String stage, String rejected, String shape, String code) {
			this.base = base;
			this.stage = stage;
			this.rejected = rejected;
			this.shape = shape;
			this.code = code;
		}

		@Override
		public String model() {
			return base.model();
		}

		@Override
		public LlmResponse chat(List<Message> messages, Map<String, Object> params) {
			boolean isPlanner = messages.get(0).content().toLowerCase(Locale.ROOT).contains("workflow planner");
			String prompt = messages.stream().map(Message::content).collect(Collectors.joining("\n"));
			boolean isTarget = stage.equals("Planner") ? isPlanner : !isPlanner && prompt.contains("id=node2, type=");
			if (isTarget) {
				attempts++;
				if (attempts == 1) {
					return new LlmResponse(rejected, 0, 0);
				}
				Object feedback;
				try {
					feedback = Json.read(messages.get(messages.size() - 1).content());
				}
				catch (RuntimeException e) {
					return new LlmResponse(rejected, 0, 0);
				}
				if (!(feedback instanceof Map<?, ?> envelope) || !stage.equals(envelope.get("stage"))
						|| !code.equals(envelope.get("code"))) {
					return new LlmResponse(rejected, 0, 0);
				}
				Object detail = envelope.get("detail");
				String detailText = detail instanceof String text ? text : "";
				if (shape != null && !detailText.endsWith(shape)) {
					return new LlmResponse(rejected, 0, 0);
				}
				if (code.equals("INVALID_SCHEMA") && !detailText.contains("config")) {
					return new LlmResponse(rejected, 0, 0);
				}
				assertFalse(messages.get(messages.size() - 1).content().contains("private-rejected-value"));
			}
			return base.chat(messages, params);
		}
	}

	// —— 共享计划 / 配置夹具 ——

	private static final String SUMMARIZE_PLAN = "{\"title\":\"URL Summarizer\",\"description\":\"Summarize a URL.\","
			+ "\"nodes\":[{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"Receive URL.\"},"
			+ "{\"id\":\"node2\",\"label\":\"Summarize\",\"node_type\":\"llm\",\"purpose\":\"Summarize it.\"},"
			+ "{\"id\":\"node3\",\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"Return summary.\"}],"
			+ "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"},{\"source\":\"node2\",\"target\":\"node3\"}]}";

	private static final String CONFIG_START = "{\"variables\":[{\"variable\":\"url\",\"label\":\"URL\","
			+ "\"type\":\"text-input\",\"required\":true,\"max_length\":256,\"options\":[]}]}";

	private static final String CONFIG_LLM = "{\"model\":{\"provider\":\"openai\",\"name\":\"gpt-4o\",\"mode\":\"chat\","
			+ "\"completion_params\":{}},\"prompt_template\":[{\"role\":\"user\",\"text\":\"Summarize {{#node1.url#}}\"}],"
			+ "\"context\":{\"enabled\":false,\"variable_selector\":[]},\"vision\":{\"enabled\":false}}";

	private static final String CONFIG_END = "{\"outputs\":[{\"variable\":\"summary\",\"value_selector\":[\"node2\",\"text\"]}]}";

	private static ScriptedModel summarizeModel() {
		Map<String, String> configs = new LinkedHashMap<>();
		configs.put("node1", CONFIG_START);
		configs.put("node2", CONFIG_LLM);
		configs.put("node3", CONFIG_END);
		return new ScriptedModel(SUMMARIZE_PLAN, configs);
	}

	// ==================================================================
	// TestDynamicToolRouting（test_runner.py:154-463）
	// ==================================================================

	@Nested
	class TestDynamicToolRouting {

		private GenerationRequest catalogueRequest(LlmClient model, List<ToolCatalogueEntry> entries,
				String instruction, String idealOutput, Map<String, Object> modelParameters) {
			return request(model, 4, entries, modelParameters, instruction, idealOutput, null);
		}

		private String resolve(LlmClient model, List<ToolCatalogueEntry> entries, String instruction,
				String idealOutput, Map<String, Object> modelParameters) {
			return CatalogueRouting.resolvePromptToolCatalogue(
					catalogueRequest(model, entries, instruction, idealOutput, modelParameters));
		}

		/** test_runner.py:155 test_small_catalogue_is_injected_without_router_call。 */
		@Test
		void smallCatalogueIsInjectedWithoutRouterCall() {
			RoutingScriptedModel model = new RoutingScriptedModel("{}", Map.of(), "not a json object");
			List<ToolCatalogueEntry> entries = new ArrayList<>();
			for (int index = 0; index < 24; index++) {
				entries.add(toolEntry("provider", String.format("tool_%02d", index)));
			}

			String text = resolve(model, entries, "Do something", "", Map.of("temperature", 0.8));

			assertEquals(24, text.split("\n", -1).length);
			assertEquals(0, model.routerCalls.size());
		}

		/** test_runner.py:172 test_large_catalogue_routes_chinese_instruction_to_relevant_english_tool。 */
		@Test
		void largeCatalogueRoutesChineseInstructionToRelevantEnglishTool() {
			List<ToolCatalogueEntry> entries = new ArrayList<>();
			for (int index = 0; index < 499; index++) {
				entries.add(toolEntry("provider_" + index, "records", "", "Manage stored records."));
			}
			entries.add(toolEntry("langgenius/google/google", "search", "Google Search",
					"Search the current web and return internet results."));
			Map<String, Object> routerPayload = Map.of("needs_tools", true,
					"queries", List.of(Map.of("capability", "web search",
							"keywords", List.of("internet", "current", "results"))));
			RoutingScriptedModel model = new RoutingScriptedModel("{}", Map.of(), Json.write(routerPayload));

			String text = resolve(model, entries, "搜索今天的人工智能新闻", "包含来源链接",
					new LinkedHashMap<>(Map.of("temperature", 0.9, "max_tokens", 4096)));

			assertTrue(text.contains("langgenius/google/google/search"));
			assertFalse(text.contains("provider_0/records"));
			assertEquals(1, model.routerCalls.size());
			assertEquals(Map.of("temperature", 0.1, "max_tokens", 256), model.routerCalls.get(0).get("model_parameters"));
			@SuppressWarnings("unchecked")
			List<LlmClient.Message> messages = (List<LlmClient.Message>) model.routerCalls.get(0).get("prompt_messages");
			assertTrue(messages.get(1).content().contains("搜索今天的人工智能新闻"));
		}

		/** test_runner.py:249 test_invalid_router_response_falls_back_to_legacy_80_tool_prompt。 */
		@Test
		void invalidRouterResponseFallsBackToLegacy80ToolPrompt() {
			RoutingScriptedModel model = new RoutingScriptedModel("{}", Map.of(), "not a json object");
			List<ToolCatalogueEntry> entries = hundredEntries();

			String text = resolve(model, entries, "Use an external capability", "", Map.of());

			assertEquals(80, text.split("\n", -1).length);
			assertEquals(1, model.routerCalls.size());
		}

		/**
		 * test_runner.py:267 test_router_json_parser_exception_falls_back_to_legacy_prompt——上游 patch 掉
		 * JSON 加载器；Java 移植靠解析器对同一段文本自身的失败走同一条回退路径。
		 */
		@Test
		void routerJsonParserExceptionFallsBackToLegacyPrompt() {
			RoutingScriptedModel model = new RoutingScriptedModel("{}", Map.of(), "invalid");
			List<ToolCatalogueEntry> entries = hundredEntries();

			String text = resolve(model, entries, "Use an external capability", "", Map.of());

			assertEquals(80, text.split("\n", -1).length);
			assertEquals(1, model.routerCalls.size());
		}

		/** test_runner.py:286-294 + 295 test_invalid_router_query_schema_falls_back_to_legacy_prompt（参数化）。 */
		@ParameterizedTest
		@ValueSource(strings = { "{\"needs_tools\":\"yes\",\"queries\":[]}",
				"{\"needs_tools\":true,\"queries\":\"not-an-array\"}", "{\"needs_tools\":true,\"queries\":[null]}",
				"{\"needs_tools\":true,\"queries\":[{\"capability\":[\"not\",\"a\",\"string\"]}]}" })
		void invalidRouterQuerySchemaFallsBackToLegacyPrompt(String routerPayload) {
			RoutingScriptedModel model = new RoutingScriptedModel("{}", Map.of(), routerPayload);

			String text = resolve(model, hundredEntries(), "Use an external capability", "", Map.of());

			assertEquals(80, text.split("\n", -1).length);
			assertEquals(1, model.routerCalls.size());
		}

	/** test_runner.py:313 test_router_exception_falls_back_without_blocking_generation。 */
		@Test
		void routerExceptionFallsBackWithoutBlockingGeneration() {
			AlwaysFailsModel model = new AlwaysFailsModel(() -> new RuntimeException("router unavailable"));

			String text = resolve(model, hundredEntries(), "Use an external capability", "", Map.of());

			assertEquals(80, text.split("\n", -1).length);
			assertEquals(1, model.calls, "the router is attempted exactly once; its failure is not retried");
		}

		/**
		 * 路由结果最多取 5 条查询（runner.py:1086 {@code raw_queries[:5]}）。上游没有直接钉这两个上限的用例，
		 * 这两条是 Java 侧的钉子——任务 7 审查里"去掉上限"的变异在全套件下存活。
		 */
		@Test
		void routerKeepsAtMostFiveQueries() {
			List<Map<String, Object>> queries = new ArrayList<>();
			for (int index = 0; index < 7; index++) {
				queries.add(Map.of("capability", "capability " + index));
			}
			RoutingScriptedModel model = new RoutingScriptedModel("{}", Map.of(),
					Json.write(Map.of("needs_tools", true, "queries", queries)));

			CatalogueRouting.ToolRouterResult routed = CatalogueRouting.runToolRouter(
					catalogueRequest(model, hundredEntries(), "Use an external capability", "", Map.of()),
					"Use an external capability", "");

			assertTrue(routed.needsTools());
			assertEquals(List.of("capability 0", "capability 1", "capability 2", "capability 3", "capability 4"),
					routed.queries().stream().map(ToolCatalogue.ToolCapabilityQuery::capability).toList());
		}

		/**
		 * 每条查询的关键词：先截断到前 8 个、再滤掉非字符串与空白（runner.py:1089-1093 的
		 * {@code raw_keywords[:8]} 在前、过滤在后——空白项占名额，实测 {@code python3} 同序）。
		 */
		@Test
		void routerSlicesEightKeywordsBeforeDroppingBlanks() {
			List<String> keywords = new ArrayList<>();
			for (int index = 0; index < 12; index++) {
				keywords.add("keyword" + index);
			}
			keywords.add(3, "   ");
			Map<String, Object> routerPayload = Map.of("needs_tools", true,
					"queries", List.of(Map.of("capability", "quantum melody", "keywords", keywords)));
			RoutingScriptedModel model = new RoutingScriptedModel("{}", Map.of(), Json.write(routerPayload));

			CatalogueRouting.ToolRouterResult routed = CatalogueRouting.runToolRouter(
					catalogueRequest(model, hundredEntries(), "Use an external capability", "", Map.of()),
					"Use an external capability", "");

			assertEquals(1, routed.queries().size());
			// 前 8 项是 keyword0..2、空白、keyword3..6；空白被滤掉且不补位，所以只剩 7 个
			assertEquals(List.of("keyword0", "keyword1", "keyword2", "keyword3", "keyword4", "keyword5", "keyword6"),
					routed.queries().get(0).keywords());
		}

		/** test_runner.py:331 test_unmatched_router_query_falls_back_to_legacy_prompt（含 caplog 断言）。 */
		@Test
		void unmatchedRouterQueryFallsBackToLegacyPrompt() {
			Map<String, Object> routerPayload = Map.of("needs_tools", true, "queries",
					List.of(Map.of("capability", "quantum melody", "keywords", List.of("qubits", "music"))));
			RoutingScriptedModel model = new RoutingScriptedModel("{}", Map.of(), Json.write(routerPayload));
			List<ToolCatalogueEntry> entries = new ArrayList<>();
			for (int index = 0; index < 100; index++) {
				entries.add(toolEntry("provider", String.format("tool_%03d", index), "", "Manage records."));
			}

			LogCapture logs = new LogCapture();
			logs.attach();
			try {
				String text = resolve(model, entries, "Create something external", "", Map.of());
				assertEquals(80, text.split("\n", -1).length);
				assertTrue(logs.text().contains("reason=unmatched_query"));
				assertTrue(logs.text().contains("candidates=80"));
			}
			finally {
				logs.detach();
			}
		}

		/** test_runner.py:357 test_unmatched_router_query_logs_capped_omitted_tool_preview。 */
		@Test
		void unmatchedRouterQueryLogsCappedOmittedToolPreview() {
			Map<String, Object> routerPayload = Map.of("needs_tools", true, "queries",
					List.of(Map.of("capability", "quantum melody", "keywords", List.of("qubits", "music"))));
			RoutingScriptedModel model = new RoutingScriptedModel("{}", Map.of(), Json.write(routerPayload));
			List<ToolCatalogueEntry> entries = new ArrayList<>();
			for (int index = 0; index < 101; index++) {
				entries.add(toolEntry("provider", String.format("tool_%03d", index), "", "Manage records."));
			}

			LogCapture logs = new LogCapture();
			logs.attach();
			try {
				String text = resolve(model, entries, "Create something external", "", Map.of());
				assertEquals(80, text.split("\n", -1).length);
				assertTrue(logs.text().contains("reason=unmatched_query"));
				assertTrue(logs.text().contains("candidates=80"));
				assertTrue(logs.text().contains("omitted=21"));
				assertTrue(logs.text().contains("overflow=0"));
				assertTrue(logs.text().contains("omitted_tools=provider/tool_080"));
				assertTrue(logs.text().contains("provider/tool_099,...(+1)"));
			}
			finally {
				logs.detach();
			}
		}

		/** test_runner.py:387 test_router_exception_logs_pinned_fallback_tool。 */
		@Test
		void routerExceptionLogsPinnedFallbackTool() {
			LlmClient model = new AlwaysFailsModel(() -> new RuntimeException("router unavailable"));

			LogCapture logs = new LogCapture();
			logs.attach();
			try {
				String text = resolve(model, hundredEntries(), "Use provider/tool_099 exactly.", "", Map.of());
				assertEquals(80, text.split("\n", -1).length);
				// 上游断言 reason=RuntimeError（Python 内置异常名）；本移植的主代码照抄 type(e).__name__，即
				// Java 的 getClass().getSimpleName()，夹具抛的是 RuntimeException，所以记的是它的类名。
				assertTrue(logs.text().contains("reason=RuntimeException"));
				assertTrue(logs.text().contains("candidates=80"));
				assertTrue(logs.text().contains("omitted=20"));
				assertTrue(logs.text().contains("pinned=1"));
				assertTrue(logs.text().contains("overflow=0"));
			}
			finally {
				logs.detach();
			}
		}

		/** test_runner.py:409 test_router_failure_does_not_surface_as_model_error。 */
		@Test
		void routerFailureDoesNotSurfaceAsModelError() {
			String planner = "{\"title\":\"Summary\",\"description\":\"Summarize text.\","
					+ "\"nodes\":[{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"Receive text.\"},"
					+ "{\"id\":\"node2\",\"label\":\"Summarize\",\"node_type\":\"llm\",\"purpose\":\"Summarize text.\"},"
					+ "{\"id\":\"node3\",\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"Return summary.\"}],"
					+ "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"},{\"source\":\"node2\",\"target\":\"node3\"}]}";
			String builder = "{\"nodes\":["
					+ "{\"id\":\"node1\",\"type\":\"custom\",\"position\":{\"x\":0,\"y\":0},\"data\":{\"type\":\"start\",\"title\":\"Start\",\"variables\":[]}},"
					+ "{\"id\":\"node2\",\"type\":\"custom\",\"position\":{\"x\":0,\"y\":0},\"data\":{\"type\":\"llm\",\"title\":\"Summarize\","
					+ "\"model\":{\"provider\":\"openai\",\"name\":\"gpt-4o\",\"mode\":\"chat\"},\"prompt_template\":[]}},"
					+ "{\"id\":\"node3\",\"type\":\"custom\",\"position\":{\"x\":0,\"y\":0},\"data\":{\"type\":\"end\",\"title\":\"End\",\"outputs\":[]}}],"
					+ "\"edges\":[{\"id\":\"a\",\"source\":\"node1\",\"target\":\"node2\",\"type\":\"custom\"},"
					+ "{\"id\":\"b\",\"source\":\"node2\",\"target\":\"node3\",\"type\":\"custom\"}],"
					+ "\"viewport\":{\"x\":0,\"y\":0,\"zoom\":0.7}}";
			RoutingScriptedModel model = new RoutingScriptedModel(planner, configsFromGraph(builder),
					"not a json object");
			List<ToolCatalogueEntry> entries = hundredEntries();

			GenerateResult result = WorkflowGenerator.generateResult(request(model, 4, entries, Map.of(),
					"Summarize text", "", null));

			assertFalse(codes(result).contains(ErrorCode.MODEL_ERROR));
			assertEquals("", result.error());
		}

		private List<ToolCatalogueEntry> hundredEntries() {
			List<ToolCatalogueEntry> entries = new ArrayList<>();
			for (int index = 0; index < 100; index++) {
				entries.add(toolEntry("provider", String.format("tool_%03d", index)));
			}
			return entries;
		}

	}

	/** 上游整图夹具 → 逐节点 config 表（与 {@link WorkflowGeneratorTest#graphModel} 的拆解一致）。 */
	@SuppressWarnings("unchecked")
	private static Map<String, String> configsFromGraph(String builderGraphJson) {
		Map<String, Object> graph = Json.readMap(builderGraphJson);
		Map<String, String> configs = new LinkedHashMap<>();
		for (Object raw : (List<Object>) graph.get("nodes")) {
			Map<String, Object> node = (Map<String, Object>) raw;
			Map<String, Object> data = node.get("data") instanceof Map<?, ?> map ? Json.copy(map) : new LinkedHashMap<>();
			for (String sharedKey : List.of("type", "title", "desc", "selected")) {
				data.remove(sharedKey);
			}
			configs.put(String.valueOf(node.get("id")), Json.write(data));
		}
		return configs;
	}

	// ==================================================================
	// TestParallelNodeBuilder（test_runner.py:532-950）
	// ==================================================================

	@Nested
	class TestParallelNodeBuilder {

		/** test_runner.py:533 test_builder_concurrency_caps_at_configured_workers。 */
		@Test
		void builderConcurrencyCapsAtConfiguredWorkers() {
			ScriptedModel model = summarizeModel();

			GenerateResult result = WorkflowGenerator
				.generateResult(request(model, 2, null, Map.of(), "Summarize a URL", "", null));

			assertEquals("", result.error());
			assertEquals(3, model.builderCalls);
			assertEquals(2, model.maxActiveBuilders);
			assertEquals(List.of("start", "llm", "end"), nodeDataTypes(result));
			assertEquals(List.of("node1", "node2"), edgeSources(result));
		}

		/** test_runner.py:589 test_higher_worker_config_runs_all_builders_in_one_wave。 */
		@Test
		void higherWorkerConfigRunsAllBuildersInOneWave() {
			Map<String, String> configs = new LinkedHashMap<>();
			configs.put("node1", "{\"variables\":[]}");
			configs.put("node2", CONFIG_LLM);
			configs.put("node3", CONFIG_END);
			ScriptedModel model = new ScriptedModel(SUMMARIZE_PLAN, configs, 3);

			GenerateResult result = WorkflowGenerator
				.generateResult(request(model, 5, null, Map.of(), "Summarize a URL", "", null));

			assertEquals("", result.error());
			assertEquals(3, model.builderCalls);
			assertEquals(3, model.maxActiveBuilders);
		}

		/** test_runner.py:635 test_failed_builder_cancels_queued_builders。 */
		@Test
		void failedBuilderCancelsQueuedBuilders() {
			FailFastModel model = new FailFastModel();

			GenerateResult result = WorkflowGenerator
				.generateResult(request(model, 1, null, Map.of(), "x", "", null));

			assertEquals(ErrorCode.MODEL_ERROR, result.errors().get(0).code());
			assertFalse(model.builderCalls.contains("node3"));
		}

		/** test_runner.py:677 test_builder_response_without_config_object_fails_closed。 */
		@Test
		void builderResponseWithoutConfigObjectFailsClosed() {
			Map<String, String> configs = new LinkedHashMap<>();
			configs.put("node1", "{\"variables\":[]}");
			configs.put("node2", "not an object");
			ScriptedModel model = new ScriptedModel(
					"{\"title\":\"x\",\"description\":\"x\",\"nodes\":["
							+ "{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
							+ "{\"id\":\"node2\",\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}],"
							+ "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"}]}",
					configs);

			GenerateResult result = WorkflowGenerator.generateResult(request(model, 4, null, Map.of(), "x", "", null));

			assertTrue(result.error().contains("'config'"));
			assertEquals(List.of(ErrorCode.INVALID_SCHEMA), codes(result));
			assertEquals(List.of(), result.config().get("nodes"));
			assertEquals(2, model.callsFor("node2"));
		}

		/** test_runner.py:871 test_invalid_fragment_retries_once_then_fails_without_partial_graph。 */
		@Test
		void invalidFragmentRetriesOnceThenFailsWithoutPartialGraph() {
			Map<String, String> configs = new LinkedHashMap<>();
			configs.put("node1", "{\"variables\":[]}");
			configs.put("node2", "{\"outputs\":[]}");
			ScriptedModel model = new ScriptedModel(
					"{\"title\":\"Minimal Flow\",\"description\":\"Return a fixed value.\",\"nodes\":["
							+ "{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"Start.\"},"
							+ "{\"id\":\"node2\",\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"Return output.\"}],"
							+ "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"}]}",
					configs, "node2", null);

			GenerateResult result = WorkflowGenerator
				.generateResult(request(model, 4, null, Map.of(), "Return a fixed value", "", null));

			assertEquals(List.of(), result.config().get("nodes"));
			assertEquals(List.of(ErrorCode.INVALID_JSON), codes(result));
			assertEquals(2, model.callsFor("node2"));
		}

		/** test_runner.py:904 test_planner_schema_retries_once_then_uses_single_builder_contract。 */
		@Test
		void plannerSchemaRetriesOnceThenUsesSingleBuilderContract() {
			String invalidPlan = "{\"title\":\"Minimal Flow\",\"description\":\"Return a fixed value.\",\"nodes\":["
					+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"Start.\"},"
					+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"Return output.\"}]}";
			String validPlan = "{\"title\":\"Minimal Flow\",\"description\":\"Return a fixed value.\",\"nodes\":["
					+ "{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"Start.\"},"
					+ "{\"id\":\"node2\",\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"Return output.\"}],"
					+ "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"}]}";
			Map<String, String> configs = new LinkedHashMap<>();
			configs.put("node1", "{\"variables\":[]}");
			configs.put("node2", "{\"outputs\":[]}");
			ScriptedModel model = new ScriptedModel(validPlan, configs);
			model.plannerResponses = List.of(invalidPlan, validPlan);

			GenerateResult result = WorkflowGenerator
				.generateResult(request(model, 4, null, Map.of(), "Return a fixed value", "", null));

			assertEquals("", result.error());
			assertEquals(2, model.plannerCalls);
			String retryPrompt = model.plannerMessages.get(model.plannerMessages.size() - 1).content();
			assertTrue(retryPrompt.contains("required topology schema"));
		}

		private List<String> nodeDataTypes(GenerateResult result) {
			List<String> types = new ArrayList<>();
			for (Object node : (List<?>) result.config().get("nodes")) {
				types.add(String.valueOf(Graphs.data(castMap(node)).get("type")));
			}
			return types;
		}

		private List<String> edgeSources(GenerateResult result) {
			List<String> sources = new ArrayList<>();
			for (Object edge : (List<?>) result.config().get("edges")) {
				sources.add(String.valueOf(castMap(edge).get("source")));
			}
			return sources;
		}

	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> castMap(Object value) {
		return (Map<String, Object>) value;
	}

	// ==================================================================
	// TestBoundedFragmentRecovery（test_runner.py:952-1130）
	// ==================================================================

	@Nested
	class TestBoundedFragmentRecovery {

		private static final String PLAN = "{\"title\":\"Recovery flow\",\"description\":\"Return a summary.\","
				+ "\"nodes\":[{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"Start.\"},"
				+ "{\"id\":\"node2\",\"label\":\"Summary\",\"node_type\":\"llm\",\"purpose\":\"Summarize.\"},"
				+ "{\"id\":\"node3\",\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"Return summary.\"}],"
				+ "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"},{\"source\":\"node2\",\"target\":\"node3\"}]}";

		/** 上游 _CONFIGS 的 llm 节点（提示词是"Return a concise summary."，与 Summarize 夹具不同）。 */
		private static final String RECOVERY_LLM = "{\"model\":{\"provider\":\"openai\",\"name\":\"gpt-4o\","
				+ "\"mode\":\"chat\",\"completion_params\":{}},"
				+ "\"prompt_template\":[{\"role\":\"user\",\"text\":\"Return a concise summary.\"}],"
				+ "\"context\":{\"enabled\":false,\"variable_selector\":[]},\"vision\":{\"enabled\":false}}";

		private static ScriptedModel model(Map<String, List<String>> responsesByNode) {
			Map<String, String> configs = new LinkedHashMap<>();
			configs.put("node1", "{\"variables\":[]}");
			configs.put("node2", RECOVERY_LLM);
			configs.put("node3", CONFIG_END);
			ScriptedModel model = new ScriptedModel(PLAN, configs, null, 3);
			model.responsesByNode.putAll(responsesByNode);
			return model;
		}

		private GenerateResult generateWith(LlmClient model) {
			return WorkflowGenerator.generateResult(request(model, 4, null, Map.of(), "Summarize text", "", null));
		}

		/** test_runner.py:987-1009 test_invalid_config_corrects_only_the_rejected_node（参数化）。 */
		@ParameterizedTest
		@ValueSource(strings = { "{}", "{\"config\":[]}", "{\"config\":\"private-rejected-value\"}",
				"{\"config\":null}" })
		void invalidConfigCorrectsOnlyTheRejectedNode(String rejected) {
			ScriptedModel model = model(Map.of("node2",
					List.of(rejected, "{\"config\":" + RECOVERY_LLM + "}")));

			GenerateResult result = generateWith(model);

			assertEquals(List.of(), result.errors());
			assertEquals("", result.error());
			assertEquals(List.of("node1", "node2", "node3"), nodeIds(result));
			assertEquals(2, edgesOf(result).size());
			assertEquals(2, model.callsFor("node2"));
			assertEquals(1, model.callsFor("node1"));
			assertEquals(1, model.callsFor("node3"));
			Map<String, Object> node2 = nodeById(result, "node2");
			assertEquals(Json.readList("[{\"role\":\"user\",\"text\":\"Return a concise summary.\"}]"),
					node2.get("prompt_template"));
			Map<String, Object> node3 = nodeById(result, "node3");
			assertEquals(Json.readList("[{\"variable\":\"summary\",\"value_selector\":[\"node2\",\"text\"]}]"),
					node3.get("outputs"));
			String correction = model.messagesByNode.get("node2").get(1)
					.get(model.messagesByNode.get("node2").get(1).size() - 1).content();
			assertFalse(correction.contains("private-rejected-value"));
		}

		/** test_runner.py:1011-1028 test_invalid_config_exhaustion_returns_schema_error_and_empty_graph。 */
		@ParameterizedTest
		@ValueSource(strings = { "{}", "{\"config\":[]}", "{\"config\":\"private-rejected-value\"}" })
		void invalidConfigExhaustionReturnsSchemaErrorAndEmptyGraph(String rejected) {
			ScriptedModel model = model(Map.of("node2", List.of(rejected)));

			GenerateResult result = generateWith(model);

			assertEquals(List.of(), result.config().get("nodes"));
			assertEquals(List.of(), result.config().get("edges"));
			assertEquals(List.of(ErrorCode.INVALID_SCHEMA), codes(result));
			assertTrue(result.errors().get(0).detail().contains("Builder node2"));
			assertEquals(2, model.callsFor("node2"));
			assertEquals(1, model.callsFor("node1"));
			assertEquals(1, model.callsFor("node3"));
			assertFalse(result.error().contains("private-rejected-value"));
		}

		/** test_runner.py:1030-1044 test_json_and_config_failures_share_two_attempts。 */
		@ParameterizedTest(name = "{0}")
		@CsvSource({ "'[]','{}',INVALID_SCHEMA", "'{}','[]',INVALID_JSON", "'[]','[]',INVALID_JSON" })
		void jsonAndConfigFailuresShareTwoAttempts(String first, String second, ErrorCode expectedCode) {
			ScriptedModel model = model(Map.of("node2", List.of(first, second)));

			GenerateResult result = generateWith(model);

			assertEquals(List.of(), result.config().get("nodes"));
			assertEquals(List.of(), result.config().get("edges"));
			assertEquals(List.of(expectedCode), codes(result));
			assertEquals(2, model.callsFor("node2"));
			assertEquals(1, model.callsFor("node1"));
			assertEquals(1, model.callsFor("node3"));
		}

		/** test_runner.py:1046-1097 test_rejection_feedback_enables_correction_at_the_model_boundary。 */
		@ParameterizedTest(name = "{0}")
		@ValueSource(strings = { "Planner|[]|list|INVALID_JSON", "Planner|\"private-rejected-value\"|str|INVALID_JSON",
				"Builder node2|[]|list|INVALID_JSON", "Builder node2|\"private-rejected-value\"|str|INVALID_JSON",
				"Builder node2|{\"config\":[]}|list|INVALID_SCHEMA", "Builder node2|{}||INVALID_SCHEMA" })
		void rejectionFeedbackEnablesCorrectionAtTheModelBoundary(String combined) {
			String[] parts = combined.split("\\|", -1);
			String stage = parts[0];
			String rejected = parts[1];
			String shape = parts[2].isEmpty() ? null : parts[2];
			ErrorCode code = ErrorCode.valueOf(parts[3]);
			ScriptedModel base = model(Map.of());
			FeedbackDrivenModel model = new FeedbackDrivenModel(base, stage, rejected, shape, code.name());

			GenerateResult result = generateWith(model);

			assertEquals(List.of(), result.errors());
			assertEquals(3, nodeIds(result).size());
			assertEquals(2, edgesOf(result).size());
			assertEquals(2, model.attempts);
			assertEquals(1, base.callsFor("node1"));
			assertEquals(1, base.callsFor("node3"));
		}

		/**
		 * test_runner.py:1099-1129 test_parser_exception_response_text_is_not_echoed_or_logged——上游 patch
		 * 掉 JSON 加载器；Java 移植让解析器对同一段文本自然失败，断言同样是被拒文本不回显。
		 */
		@ParameterizedTest
		@ValueSource(booleans = { false, true })
		void parserExceptionResponseTextIsNotEchoedOrLogged(boolean recover) {
			List<String> responses = new ArrayList<>(List.of("parser-rejection-trigger"));
			if (recover) {
				responses.add("{\"config\":" + RECOVERY_LLM + "}");
			}
			ScriptedModel model = model(Map.of("node2", responses));

			GenerateResult result = generateWith(model);

			if (recover) {
				assertEquals(List.of(), result.errors());
				assertEquals(3, nodeIds(result).size());
			}
			else {
				assertEquals(List.of(ErrorCode.INVALID_JSON), codes(result));
				assertEquals(List.of(), result.config().get("nodes"));
				assertEquals(List.of(), result.config().get("edges"));
			}
			assertEquals(2, model.callsFor("node2"));
			String correction = model.messagesByNode.get("node2").get(1)
					.get(model.messagesByNode.get("node2").get(1).size() - 1).content();
			assertFalse((correction + result.error()).contains("parser-rejection-trigger"));
		}

	}

	private static List<String> nodeIds(GenerateResult result) {
		List<String> ids = new ArrayList<>();
		for (Object node : (List<?>) result.config().get("nodes")) {
			ids.add(String.valueOf(castMap(node).get("id")));
		}
		return ids;
	}

	private static List<Map<String, Object>> edgesOf(GenerateResult result) {
		List<Map<String, Object>> edges = new ArrayList<>();
		for (Object edge : (List<?>) result.config().get("edges")) {
			edges.add(castMap(edge));
		}
		return edges;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> nodeById(GenerateResult result, String nodeId) {
		for (Object node : (List<?>) result.config().get("nodes")) {
			if (nodeId.equals(castMap(node).get("id"))) {
				return Graphs.data(castMap(node));
			}
		}
		throw new AssertionError("no node " + nodeId);
	}

	// ==================================================================
	// TestReasoningEnvelopeParsing（test_runner.py:1167-1291）
	// ==================================================================

	@Nested
	class TestReasoningEnvelopeParsing {

		private static final String PLAN = "{\"title\":\"Team announcement\",\"description\":\"Return the announcement unchanged.\","
				+ "\"nodes\":[{\"id\":\"start\",\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"Receive announcement.\"},"
				+ "{\"id\":\"end\",\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"Return announcement as result.\"}],"
				+ "\"edges\":[{\"source\":\"start\",\"target\":\"end\"}],"
				+ "\"start_inputs\":[{\"variable\":\"announcement\",\"label\":\"Announcement\",\"type\":\"text-input\"}]}";

		private static ScriptedModel baseModel() {
			Map<String, String> configs = new LinkedHashMap<>();
			configs.put("start", "{\"variables\":[{\"variable\":\"announcement\",\"label\":\"Announcement\","
					+ "\"type\":\"text-input\",\"required\":true,\"max_length\":4096,\"options\":[]}]}");
			configs.put("end", "{\"outputs\":[{\"variable\":\"result\",\"value_selector\":[\"start\",\"announcement\"]}]}");
			return new ScriptedModel(PLAN, configs, null, 0);
		}

		private ReasoningEnvelopeModel model(String stage, List<String> answers, String prefix) {
			return new ReasoningEnvelopeModel(baseModel(), stage, answers, prefix);
		}

		private GenerateResult generateWith(ReasoningEnvelopeModel model) {
			return WorkflowGenerator.generateResult(
					request(model, 4, null, Map.of(),
							"Start accepts required text announcement; End returns it unchanged as result. Use only Start and End.",
							"", null));
		}

		private void assertAnnouncementGraph(GenerateResult result) {
			assertEquals("", result.error());
			assertEquals(List.of(), result.errors());
			Map<String, Object> start = nodeById(result, "start");
			Map<String, Object> end = nodeById(result, "end");
			assertEquals("start", start.get("type"));
			assertEquals(Json.readList("[{\"variable\":\"announcement\",\"label\":\"Announcement\","
					+ "\"type\":\"text-input\",\"required\":true,\"max_length\":4096,\"options\":[]}]"),
					start.get("variables"));
			assertEquals("end", end.get("type"));
			assertEquals(Json.readList("[{\"variable\":\"result\",\"value_selector\":[\"start\",\"announcement\"]}]"),
					end.get("outputs"));
			// 上游：{n["id"] for n in nodes} == {"start", "end"}
			assertEquals(Set.of("start", "end"), ((List<?>) result.config().get("nodes")).stream()
				.map(node -> String.valueOf(castMap(node).get("id")))
				.collect(Collectors.toSet()));
			// 上游断言 [(edge["source"], edge["target"]) …] == [("start","end")]；Java 侧把二元组渲染成
			// "source|target"，期望值也要按同一种渲染写。
			assertEquals(List.of("start|end"), edgesOf(result).stream()
					.map(edge -> edge.get("source") + "|" + edge.get("target")).toList());
		}

		/** test_runner.py:1229-1238 test_provider_reasoning_json_does_not_contaminate_valid_answer。 */
		@ParameterizedTest
		@ValueSource(strings = { "Planner", "Builder end" })
		void providerReasoningJsonDoesNotContaminateValidAnswer(String stage) {
			ReasoningEnvelopeModel model = model(stage, null,
					"<think><!--dify-deepseek-reasoning-->{\"config\": {}}</think>\n");

			GenerateResult result = generateWith(model);

			assertAnnouncementGraph(result);
			ScriptedModel base = model.base;
			assertEquals(1, base.plannerCalls);
			assertEquals(1, base.callsFor("start"));
			assertEquals(1, base.callsFor("end"));
		}

		/** test_runner.py:1240-1250 test_inline_reasoning_envelope_preserves_think_tags_in_answer_strings。 */
		@Test
		void inlineReasoningEnvelopePreservesThinkTagsInAnswerStrings() {
			String planner = PLAN.replace("\"label\":\"Start\"", "\"label\":\"<think>Announcement label</think>\"");
			Map<String, String> configs = new LinkedHashMap<>();
			configs.put("start", "{\"variables\":[]}");
			configs.put("end", "{\"outputs\":[]}");
			ScriptedModel base = new ScriptedModel(planner, configs, null, 0);
			ReasoningEnvelopeModel model = new ReasoningEnvelopeModel(base, "Planner", null,
					"<think><!--dify-deepseek-reasoning-->{\"config\": {}}</think>\n");

			GenerateResult result = WorkflowGenerator.generateResult(
					request(model, 4, null, Map.of(), "Return the announcement unchanged.", "", null));

			assertEquals("", result.error());
			Map<String, Object> start = nodeById(result, "start");
			assertEquals("<think>Announcement label</think>", start.get("title"));
			assertEquals(1, base.plannerCalls);
		}

		/** test_runner.py:1252-1270 test_unclosed_reasoning_envelope_does_not_extract_reasoning_json。 */
		@ParameterizedTest
		@ValueSource(strings = { "Planner", "Builder end" })
		void unclosedReasoningEnvelopeDoesNotExtractReasoningJson(String stage) {
			ReasoningEnvelopeModel model = model(stage, null, "<think><!--dify-deepseek-reasoning-->");

			GenerateResult result = generateWith(model);

			assertEquals(List.of(ErrorCode.INVALID_JSON), codes(result));
			assertTrue(result.errors().get(0).detail().contains(stage.equals("Planner") ? "Planner" : "Builder end"));
			assertEquals(List.of(), result.config().get("nodes"));
			assertEquals(List.of(), result.config().get("edges"));
			assertEquals(2, stage.equals("Planner") ? model.base.plannerCalls : model.base.callsFor("end"));
			if (stage.equals("Planner")) {
				assertEquals(0, model.base.builderCalls);
			}
		}

		/** test_runner.py:1272-1291 test_genuine_answer_array_keeps_two_attempt_correction_budget。 */
		@ParameterizedTest
		@CsvSource({ "Planner,false", "Planner,true", "Builder end,false", "Builder end,true" })
		void genuineAnswerArrayKeepsTwoAttemptCorrectionBudget(String stage, boolean recover) {
			// 上游：valid_answer = self._PLAN if Planner else {"config": self._CONFIGS["end"]}
			Object validAnswer = stage.equals("Planner") ? Json.read(PLAN)
					: Json.read("{\"config\":{\"outputs\":[{\"variable\":\"result\","
							+ "\"value_selector\":[\"start\",\"announcement\"]}]}}");
			List<String> answers = new ArrayList<>(List.of(Json.write(List.of(validAnswer))));
			if (recover) {
				answers.add(Json.write(validAnswer));
			}
			ReasoningEnvelopeModel model = model(stage, answers, "<think><!--dify-deepseek-reasoning-->{\"config\": {}}</think>\n");

			GenerateResult result = generateWith(model);

			if (recover) {
				assertAnnouncementGraph(result);
			}
			else {
				assertEquals(List.of(ErrorCode.INVALID_JSON), codes(result));
				assertTrue(result.errors().get(0).detail().contains(stage.equals("Planner") ? "Planner" : "Builder end"));
				assertEquals(List.of(), result.config().get("nodes"));
				assertEquals(List.of(), result.config().get("edges"));
			}
			assertEquals(2, stage.equals("Planner") ? model.base.plannerCalls : model.base.callsFor("end"));
			if (stage.equals("Planner") && !recover) {
				assertEquals(0, model.base.builderCalls);
			}
		}

	}

	// ==================================================================
	// TestPlanDeclaredNodeOutputs（test_runner.py:1294-1554）
	// ==================================================================

	@Nested
	class TestPlanDeclaredNodeOutputs {

		private static final String DECLARED = "{\"node2\":[\"slides_json\"],\"node3\":[\"headline\"]}";

		private static String planner(String nodeOutputs) {
			String base = "{\"title\":\"Deck Builder\",\"description\":\"Build a deck.\","
					+ "\"start_inputs\":[{\"variable\":\"topic\",\"label\":\"Topic\",\"type\":\"text-input\"}],"
					+ "\"nodes\":[{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"Take the topic.\"},"
					+ "{\"label\":\"Build Slides\",\"node_type\":\"code\",\"purpose\":\"Shape the deck JSON.\"},"
					+ "{\"label\":\"Write Headline\",\"node_type\":\"llm\",\"purpose\":\"Title the deck.\"},"
					+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"Return the deck.\"}]";
			if (nodeOutputs == null) {
				return base + "}";
			}
			return base + ",\"node_outputs\":" + nodeOutputs + "}";
		}

		private static final String GRAPH = """
				{"nodes":[
				  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start","variables":[
				    {"variable":"topic","label":"Topic","type":"text-input","required":true,"max_length":256,"options":[]}]}},
				  {"id":"node2","type":"custom","position":{"x":0,"y":0},"data":{"type":"code","title":"Build Slides",
				    "code_language":"python3","code":"def main(topic: str) -> dict:\\n    return {'slides_json': topic}",
				    "variables":[{"variable":"topic","value_selector":["node1","topic"]}],
				    "outputs":{"slides_json":{"type":"string","children":null}}}},
				  {"id":"node3","type":"custom","position":{"x":0,"y":0},"data":{"type":"llm","title":"Write Headline",
				    "model":{"provider":"openai","name":"gpt-4o","mode":"chat","completion_params":{}},
				    "prompt_template":[{"role":"user","text":"Title {{#node2.slides_json#}}"}],
				    "structured_output_enabled":true,
				    "structured_output":{"schema":{"properties":{"headline":{"type":"string"}}}},
				    "context":{"enabled":false,"variable_selector":[]},"vision":{"enabled":false}}},
				  {"id":"node4","type":"custom","position":{"x":0,"y":0},"data":{"type":"end","title":"End","outputs":[
				    {"variable":"deck","value_selector":["node2","slides_json"]},
				    {"variable":"headline","value_selector":["node3","text"]}]}}],
				 "edges":[
				  {"id":"e1","source":"node1","target":"node2","type":"custom"},
				  {"id":"e2","source":"node2","target":"node3","type":"custom"},
				  {"id":"e3","source":"node3","target":"node4","type":"custom"}],
				 "viewport":{"x":0,"y":0,"zoom":0.7}}
				""";

		private Map<String, String> prompts(ScriptedModel model) {
			Map<String, String> prompts = new LinkedHashMap<>();
			for (Map.Entry<String, List<List<LlmClient.Message>>> entry : model.messagesByNode.entrySet()) {
				List<LlmClient.Message> messages = entry.getValue().get(0);
				prompts.put(entry.getKey(), messages.get(messages.size() - 1).content());
			}
			return prompts;
		}

		private GenerateResult generateWith(String plannerJson) {
			return WorkflowGenerator.generateResult(
					request(graphModel(plannerJson, GRAPH), 4, null, Map.of(), "Build a deck from a topic", "", null));
		}

		/** test_runner.py:1487 test_declared_outputs_reach_the_producer_and_its_consumers。 */
		@Test
		void declaredOutputsReachTheProducerAndItsConsumers() {
			ScriptedModel model = graphModel(planner(DECLARED), GRAPH);
			GenerateResult result = WorkflowGenerator.generateResult(
					request(model, 4, null, Map.of(), "Build a deck from a topic", "", null));
			Map<String, String> prompts = prompts(model);

			assertEquals("", result.error());
			assertTrue(prompts.get("node2").contains("Declared outputs"));
			assertTrue(prompts.get("node2").contains("'slides_json'"));
			assertTrue(prompts.get("node4").contains("node2: 'slides_json'"));
			assertTrue(prompts.get("node4").contains("node3 (llm structured output): 'structured_output.headline'"));
			assertFalse(prompts.get("node4").contains("node3: 'headline'"));
			for (Map.Entry<String, String> entry : prompts.entrySet()) {
				assertFalse(entry.getValue().contains("node_outputs"));
				if (!entry.getKey().equals("node3")) {
					assertFalse(entry.getValue().replace("'structured_output.headline'", "").contains("'headline'"));
				}
			}
		}

		/** test_runner.py:1509 test_output_representations_reach_both_builders_without_changing_runtime_data。 */
		@Test
		void outputRepresentationsReachBothBuildersWithoutChangingRuntimeData() {
			String planWithContracts = planner(DECLARED).replace("{\"title\":\"Deck Builder\"",
					"{\"node_output_contracts\":{\"node2\":{\"slides_json\":{\"meaning\":\"Slides\","
							+ "\"representation\":\"JSON text containing an array\"}},"
							+ "\"node3\":{\"headline\":{\"meaning\":\"Heading\",\"representation\":\"Plain text\"}}},"
							+ "\"title\":\"Deck Builder\"");
			ScriptedModel model = graphModel(planWithContracts, GRAPH);
			GenerateResult result = WorkflowGenerator.generateResult(
					request(model, 4, null, Map.of(), "Build a deck from a topic", "", null));
			ScriptedModel baselineModel = graphModel(planner(DECLARED), GRAPH);
			GenerateResult baseline = WorkflowGenerator.generateResult(
					request(baselineModel, 4, null, Map.of(), "Build a deck from a topic", "", null));
			Map<String, String> prompts = prompts(model);
			Map<String, String> baselinePrompts = prompts(baselineModel);

			assertEquals(baseline, result);
			assertEquals(Set.of("node1", "node2", "node3", "node4"), prompts.keySet());
			assertEquals(Set.of("node1", "node2", "node3", "node4"), baselinePrompts.keySet());
			assertTrue(prompts.get("node2").contains("JSON text containing an array"));
			assertTrue(prompts.get("node4").contains("JSON text containing an array"));
			assertTrue(prompts.get("node4").contains("node3.structured_output.headline"));
			assertFalse(prompts.get("node4").contains("node3.headline"));
			assertFalse(prompts.get("node4").contains("node_output_contracts"));
		}

		/** test_runner.py:1526 test_representation_contracts_preserve_parallel_call_count_and_public_events。 */
		@Test
		void representationContractsPreserveParallelCallCountAndPublicEvents() {
			Map<String, Object> plan = Json.readMap(planner(DECLARED));
			Map<String, Object> graph = Json.readMap(GRAPH);
			List<?> planNodes = (List<?>) plan.get("nodes");
			List<?> graphNodes = (List<?>) graph.get("nodes");
			for (int i = 0; i < planNodes.size(); i++) {
				castMap(planNodes.get(i)).put("id", castMap(graphNodes.get(i)).get("id"));
			}
			List<Map<String, Object>> edges = new ArrayList<>();
			for (Object raw : (List<?>) graph.get("edges")) {
				edges.add(new LinkedHashMap<>(Map.of("source", castMap(raw).get("source"),
						"target", castMap(raw).get("target"))));
			}
			plan.put("edges", edges);
			plan.put("node_output_contracts",
					Json.readMap("{\"node2\":{\"slides_json\":{\"meaning\":\"Slides\","
							+ "\"representation\":\"JSON text containing an array\"}}}"));
			Map<String, String> configs = new LinkedHashMap<>();
			for (Object raw : graphNodes) {
				configs.put(String.valueOf(castMap(raw).get("id")), Json.write(castMap(raw).get("data")));
			}
			ScriptedModel model = new ScriptedModel(Json.write(plan), configs, null, 4);

			List<GenerationEvent> events = new ArrayList<>();
			WorkflowGenerator.generate(request(model, 4, null, Map.of(), "Build a deck from a topic", "", null))
				.forEachRemaining(events::add);

			assertEquals(1, model.plannerCalls);
			assertEquals(4, model.builderCalls);
			assertEquals(4, model.maxActiveBuilders);
			assertEquals(2, events.size());
			assertTrue(events.get(0) instanceof GenerationEvent.Plan);
			assertTrue(events.get(1) instanceof GenerationEvent.Result);
			assertEquals("", ((GenerationEvent.Result) events.get(1)).result().error());
			List<LlmClient.Message> node4Messages = model.messagesByNode.get("node4").get(0);
			assertTrue(node4Messages.get(node4Messages.size() - 1).content().contains("JSON text containing an array"));
			String eventsJson = Json.write(((GenerationEvent.Plan) events.get(0)).event().toMap())
					+ Json.write(((GenerationEvent.Result) events.get(1)).result().toMap());
			assertFalse(eventsJson.contains("node_output_contracts"));
			assertFalse(eventsJson.contains("JSON text containing an array"));
		}

	}

	// ==================================================================
	// TestWorkflowGeneratorWorkflowMode（test_runner.py:1557-1698）
	// ==================================================================

	@Nested
	class TestWorkflowGeneratorWorkflowMode {

		private static final String PLANNER = "{\"title\":\"URL Summarizer\",\"description\":\"Fetch a URL, summarize it, return the summary.\","
				+ "\"nodes\":[{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"User submits URL.\"},"
				+ "{\"label\":\"Summarize\",\"node_type\":\"llm\",\"purpose\":\"Summarize the page.\"},"
				+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"Return summary.\"}]}";

		private static final String BUILDER = """
				{"nodes":[
				  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start","desc":"","variables":[]}},
				  {"id":"node2","type":"custom","position":{"x":0,"y":0},"data":{"type":"llm","title":"Summarize","desc":"",
				    "model":{"provider":"openai","name":"gpt-4o","mode":"chat","completion_params":{}},
				    "prompt_template":[{"role":"system","text":"You summarize URLs."},
				                       {"role":"user","text":"{{#node1.url#}}"}]}},
				  {"id":"node3","type":"custom","position":{"x":0,"y":0},"data":{"type":"end","title":"End","desc":"",
				    "outputs":[{"variable":"summary","value_selector":["node2","text"]}]}}],
				 "edges":[
				  {"id":"x","source":"node1","target":"node2","type":"custom"},
				  {"id":"x","source":"node2","target":"node3","type":"custom"}],
				 "viewport":{"x":0,"y":0,"zoom":0.7}}
				""";

		/** test_runner.py:1625 test_happy_path_returns_valid_graph。 */
		@Test
		void happyPathReturnsValidGraph() {
			ScriptedModel model = graphModel(PLANNER, BUILDER);

			GenerateResult result = WorkflowGenerator.generateResult(
					request(model, 4, null, new LinkedHashMap<>(Map.of("temperature", 0.7)), "Summarize a URL", "", null));

			assertEquals("", result.error());
			Map<String, Object> graph = result.config();
			assertEquals(List.of("start", "llm", "end"), ((List<?>) graph.get("nodes")).stream()
				.map(node -> String.valueOf(Graphs.data(castMap(node)).get("type"))).toList());

			// 后处理必须从左到右布局
			List<Double> xs = ((List<?>) graph.get("nodes")).stream()
				.map(node -> castMap(node).get("position") instanceof Map<?, ?> position
						&& position.get("x") instanceof Number x ? x.doubleValue() : 0.0)
				.toList();
			assertEquals(xs.stream().sorted().toList(), xs);
			assertEquals(xs.size(), Set.copyOf(xs).size());

			// 边去重 + 稳定 id
			List<Map<String, Object>> edges = edgesOf(result);
			assertEquals(2, edges.size());
			assertEquals(2, edges.stream().map(edge -> edge.get("id")).collect(Collectors.toSet()).size());

			// 边的 data.sourceType / targetType 按节点查表填好
			Map<?, ?> firstEdgeData = (Map<?, ?>) edges.get(0).get("data");
			assertEquals("start", String.valueOf(firstEdgeData.get("sourceType")));
			assertEquals("llm", String.valueOf(firstEdgeData.get("targetType")));

			// viewport 的 zoom 是浮点
			assertTrue(graph.get("viewport") instanceof Map<?, ?> viewport
					&& viewport.get("zoom") instanceof Double);
		}

		/** test_runner.py:1661 test_missing_end_node_returns_error。 */
		@Test
		void missingEndNodeReturnsError() {
			String plannerWithoutEnd = Json.write(Json.copy(Json.readMap(PLANNER)));
			Map<String, Object> payload = Json.readMap(plannerWithoutEnd);
			List<?> nodes = (List<?>) payload.get("nodes");
			payload.put("nodes", nodes.subList(0, nodes.size() - 1));
			String builder = """
					{"nodes":[
					  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start"}},
					  {"id":"node2","type":"custom","position":{"x":0,"y":0},"data":{"type":"llm","title":"Summarize"}}],
					 "edges":[{"id":"x","source":"node1","target":"node2","type":"custom"}],
					 "viewport":{"x":0,"y":0,"zoom":0.7}}
					""";
			ScriptedModel model = graphModel(Json.write(payload), builder);

			GenerateResult result = WorkflowGenerator
				.generateResult(request(model, 4, null, Map.of(), "Summarize a URL", "", null));

			assertTrue(result.error().toLowerCase(Locale.ROOT).contains("end"));
		}

	}

	// ==================================================================
	// TestWorkflowGeneratorFailurePaths（test_runner.py:2149-2244）
	// ==================================================================

	@Nested
	class TestWorkflowGeneratorFailurePaths {

		/** test_runner.py:2171 test_planner_returns_invalid_json。 */
		@Test
		void plannerReturnsInvalidJson() {
			ScriptedModel model = new ScriptedModel("not json at all", Map.of());

			GenerateResult result = generate(model, "x");

			assertFalse(result.error().isEmpty());
			assertEquals(List.of(), result.config().get("nodes"));
		}

		/** test_runner.py:2188 test_builder_raises_invoke_error。 */
		@Test
		void builderRaisesInvokeError() {
			String planner = "{\"title\":\"x\",\"description\":\"x\",\"nodes\":["
					+ "{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
					+ "{\"id\":\"node2\",\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}],"
					+ "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"}]}";
			ScriptedModel base = new ScriptedModel(planner, Map.of("node1", "{}", "node2", "{}"));
			LlmClient model = new LlmClient() {

				@Override
				public String model() {
					return "exploding";
				}

				@Override
				public LlmResponse chat(List<Message> messages, Map<String, Object> params) {
					if (messages.get(0).content().toLowerCase(Locale.ROOT).contains("workflow planner")) {
						return base.chat(messages, params);
					}
					throw new RuntimeException("provider exploded");
				}
			};

			GenerateResult result = generate(model, "x");

			assertTrue(result.error().contains("provider exploded"));
		}

		/** test_runner.py:2219 test_edge_references_unknown_node。 */
		@Test
		void edgeReferencesUnknownNode() {
			String planner = "{\"title\":\"x\",\"description\":\"x\",\"nodes\":["
					+ "{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
					+ "{\"id\":\"node2\",\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}],"
					+ "\"edges\":[{\"source\":\"node1\",\"target\":\"ghost\"}]}";
			ScriptedModel model = new ScriptedModel(planner, Map.of());

			GenerateResult result = generate(model, "x");

			assertTrue(result.error().contains("ghost"));
		}

	}

	// ==================================================================
	// TestWorkflowGeneratorTransientRetry（test_runner.py:2247-2380）
	// ==================================================================

	@Nested
	class TestWorkflowGeneratorTransientRetry {

		private static final String PLANNER = "{\"title\":\"x\",\"description\":\"x\",\"nodes\":["
				+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
				+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}]}";

		private static final String BUILDER = """
				{"nodes":[
				  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start"}},
				  {"id":"node2","type":"custom","position":{"x":0,"y":0},"data":{"type":"end","title":"End"}}],
				 "edges":[{"id":"x","source":"node1","target":"node2","type":"custom"}],
				 "viewport":{"x":0,"y":0,"zoom":0.7}}
				""";

		/** test_runner.py:2292 test_retries_transient_invoke_error_then_succeeds。 */
		@Test
		void retriesTransientInvokeErrorThenSucceeds() {
			ScriptedModel base = graphModel(PLANNER, BUILDER);
			FirstCallFailsModel model = new FirstCallFailsModel(base,
					() -> new TransientLlmException("connection reset"));

			GenerateResult result = WorkflowGenerator.generateResult(
					request(model, 4, null, Map.of(), "x", "", NO_BACKOFF));

			assertEquals("", result.error());
			// Planner（失败一次 + 重试）+ 两个节点构建器。
			assertEquals(4, model.calls());
		}

		/** test_runner.py:2328 test_gives_up_after_exhausting_transient_retries。 */
		@Test
		void givesUpAfterExhaustingTransientRetries() {
			AlwaysFailsModel model = new AlwaysFailsModel(() -> new TransientLlmException("503 from upstream"));

			GenerateResult result = WorkflowGenerator
				.generateResult(request(model, 4, null, Map.of(), "x", "", NO_BACKOFF));

			assertFalse(result.error().isEmpty());
			assertEquals(LlmInvoker.INVOKE_MAX_ATTEMPTS, model.calls);
		}

		/** test_runner.py:2356 test_does_not_retry_permanent_invoke_error。 */
		@Test
		void doesNotRetryPermanentInvokeError() {
			AlwaysFailsModel model = new AlwaysFailsModel(() -> new PermanentLlmException("bad key"));

			GenerateResult result = WorkflowGenerator
				.generateResult(request(model, 4, null, Map.of(), "x", "", NO_BACKOFF));

			assertFalse(result.error().isEmpty());
			assertEquals(1, model.calls);
		}

	}

	// ==================================================================
	// TestWorkflowGeneratorEdgeCases（test_runner.py:2383-2821）
	// ==================================================================

	@Nested
	class TestWorkflowGeneratorEdgeCases {

		/** test_runner.py:2435 test_planner_no_nodes_surfaces_clear_error。 */
		@Test
		void plannerNoNodesSurfacesClearError() {
			ScriptedModel model = new ScriptedModel("{\"title\":\"x\",\"description\":\"x\",\"nodes\":[]}", Map.of());

			GenerateResult result = generate(model, "x");

			assertTrue(result.error().toLowerCase(Locale.ROOT).contains("no nodes"));
			assertEquals(1, model.calls);
		}

		/** test_runner.py:2456 test_tool_catalogue_reaches_planner_and_only_the_tool_builder。 */
		@Test
		void toolCatalogueReachesPlannerAndOnlyTheToolBuilder() {
			String planner = "{\"title\":\"x\",\"description\":\"x\",\"nodes\":["
					+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
					+ "{\"label\":\"Search\",\"node_type\":\"tool\",\"purpose\":\"Search with google/search.\"},"
					+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}]}";
			String builder = """
					{"nodes":[
					  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start"}},
					  {"id":"node2","type":"custom","position":{"x":0,"y":0},"data":{"type":"tool","title":"Search",
					    "provider_id":"google","provider_name":"google","tool_name":"search"}},
					  {"id":"node3","type":"custom","position":{"x":0,"y":0},"data":{"type":"end","title":"End"}}],
					 "edges":[
					  {"id":"x","source":"node1","target":"node2","type":"custom"},
					  {"id":"y","source":"node2","target":"node3","type":"custom"}],
					 "viewport":{"x":0,"y":0,"zoom":0.7}}
					""";
			ScriptedModel model = graphModel(planner, builder);

			WorkflowGenerator.generateResult(request(model, 4, List.of(toolEntry("google", "search", "", "Search.")),
					Map.of(), "x", "", null));

			StringBuilder joined = new StringBuilder();
			for (String nodeId : List.of("node1", "node2", "node3")) {
				joined.append(userPrompt(model, nodeId)).append("\n");
			}
			joined.append(model.plannerMessages.get(model.plannerMessages.size() - 1).content());
			// 上游夹具有一个本移植没有的旋钮 tool_catalogue_text（预格式化文本），所以那里数到 2 份同样的目录行；
			// 这里目录只能由条目渲染：Planner 拿整份目录，工具节点拿到的是选中条目的精确身份段
			// （runner.py:1513-1520 的 selected_tool 分支），其余节点的提示词里没有任何目录内容。
			assertEquals(1, joined.toString().split("- google/search", -1).length - 1);
			assertTrue(userPrompt(model, "node2").contains("# Selected installed tool"));
			assertTrue(userPrompt(model, "node2").contains("\"provider_id\":\"google\""));
			// 计划 JSON 会原样进每个构建器提示词（purpose 里就有 "google/search"），所以按目录段的标题断言
			assertFalse(userPrompt(model, "node1").contains("# Selected installed tool"));
			assertFalse(userPrompt(model, "node1").contains("# Available installed tools"));
			assertFalse(userPrompt(model, "node3").contains("# Selected installed tool"));
			assertFalse(userPrompt(model, "node3").contains("# Available installed tools"));
		}

		/**
		 * test_runner.py:2612 test_tool_selection_falls_back_to_exact_identifier_in_purpose——上游直调
		 * {@code _find_planned_tool_entry}；Java 对应物是 {@link ToolCatalogue#resolveToolEntry}。
		 */
		@Test
		void toolSelectionFallsBackToExactIdentifierInPurpose() {
			ToolCatalogueEntry entry = toolEntry("langgenius/google/google", "search", "Google Search", "Search the web.");
			Map<String, Object> planNode = Json.readMap(
					"{\"purpose\":\"Search using langgenius/google/google/search.\","
							+ "\"tool\":{\"provider_id\":\"wrong/provider\",\"tool_name\":\"search\"}}");

			ToolCatalogueEntry selected = ToolCatalogue.resolveToolEntry(List.of(entry), castMap(planNode.get("tool")),
					String.valueOf(planNode.get("purpose"))).orElse(null);

			assertEquals(entry, selected);
		}

		/** test_runner.py:2635 test_purpose_fallback_does_not_select_a_prefix_tool。 */
		@Test
		void purposeFallbackDoesNotSelectAPrefixTool() {
			ToolCatalogueEntry shortEntry = toolEntry("provider", "search");
			ToolCatalogueEntry exactEntry = toolEntry("provider", "search-web");

			ToolCatalogueEntry selected = ToolCatalogue
				.resolveToolEntry(List.of(shortEntry, exactEntry), null, "Search using provider/search-web.")
				.orElse(null);

			assertEquals(exactEntry, selected);
		}

		/** test_runner.py:2710 test_postprocess_lays_out_nodes_left_to_right_regardless_of_input。 */
		@Test
		void postprocessLaysOutNodesLeftToRightRegardlessOfInput() {
			String planner = "{\"title\":\"x\",\"description\":\"x\",\"nodes\":["
					+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
					+ "{\"label\":\"Middle\",\"node_type\":\"llm\",\"purpose\":\"x\"},"
					+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}]}";
			String builder = """
					{"nodes":[
					  {"id":"node1","type":"custom","position":{"x":999,"y":999},"data":{"type":"start","title":"Start"}},
					  {"id":"node2","type":"custom","position":{"x":999,"y":999},"data":{"type":"llm","title":"Middle"}},
					  {"id":"node3","type":"custom","position":{"x":999,"y":999},"data":{"type":"end","title":"End"}}],
					 "edges":[
					  {"id":"a","source":"node1","target":"node2","type":"custom"},
					  {"id":"b","source":"node2","target":"node3","type":"custom"}],
					 "viewport":{"x":0,"y":0,"zoom":0.7}}
					""";
			ScriptedModel model = graphModel(planner, builder);

			GenerateResult result = generate(model, "x");

			List<Double> positions = ((List<?>) result.config().get("nodes")).stream()
				.map(node -> (Number) ((Map<?, ?>) castMap(node).get("position")).get("x"))
				.map(Number::doubleValue)
				.toList();
			assertEquals(positions.stream().sorted().toList(), positions);
			assertEquals(1, ((List<?>) result.config().get("nodes")).stream()
				.map(node -> ((Map<?, ?>) castMap(node).get("position")).get("y"))
				.collect(Collectors.toSet()).size());
		}

		/** test_runner.py:2772 test_postprocess_dedupes_repeated_edges。 */
		@Test
		void postprocessDedupesRepeatedEdges() {
			String planner = "{\"title\":\"x\",\"description\":\"x\",\"nodes\":["
					+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
					+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}]}";
			String builder = """
					{"nodes":[
					  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start"}},
					  {"id":"node2","type":"custom","position":{"x":0,"y":0},"data":{"type":"end","title":"End"}}],
					 "edges":[
					  {"id":"a","source":"node1","target":"node2","type":"custom"},
					  {"id":"b","source":"node1","target":"node2","type":"custom"}],
					 "viewport":{"x":0,"y":0,"zoom":0.7}}
					""";
			ScriptedModel model = graphModel(planner, builder);

			GenerateResult result = generate(model, "x");

			assertEquals(1, ((List<?>) result.config().get("edges")).size());
		}

	}

	// ==================================================================
	// TestWorkflowGeneratorContainerNodes（test_runner.py:2825-2985）
	// ==================================================================

	@Nested
	class TestWorkflowGeneratorContainerNodes {

		private static final String PLANNER = "{\"title\":\"Per-Item Summarize\",\"description\":\"Iterate a list of URLs and summarize each one.\","
				+ "\"nodes\":[{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"Take a list of URLs.\"},"
				+ "{\"label\":\"Per URL\",\"node_type\":\"iteration\",\"purpose\":\"Loop over each URL.\"},"
				+ "{\"label\":\"Summarize\",\"node_type\":\"llm\",\"purpose\":\"Summarize one URL.\",\"parent\":\"Per URL\"},"
				+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"Return summaries.\"}]}";

		private static final String BUILDER = """
				{"nodes":[
				  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start"}},
				  {"id":"node2","type":"custom","position":{"x":0,"y":0},"data":{"type":"iteration","title":"Per URL",
				    "start_node_id":"node2start","iterator_selector":["node1","urls"],
				    "output_selector":["node3","text"]},"width":808,"height":204,"zIndex":1},
				  {"id":"node2start","type":"custom-iteration-start","parentId":"node2","extent":"parent",
				   "position":{"x":60,"y":78},"data":{"type":"iteration-start","title":"","isInIteration":true}},
				  {"id":"node3","type":"custom","parentId":"node2","extent":"parent","position":{"x":240,"y":60},
				   "data":{"type":"llm","title":"Summarize","isInIteration":true,"iteration_id":"node2"}},
				  {"id":"node4","type":"custom","position":{"x":0,"y":0},"data":{"type":"end","title":"End",
				    "outputs":[{"variable":"summaries","value_selector":["node2","output"]}]}}],
				 "edges":[
				  {"id":"e1","source":"node1","target":"node2","type":"custom"},
				  {"id":"e2","source":"node2start","target":"node3","type":"custom"},
				  {"id":"e3","source":"node2","target":"node4","type":"custom"}],
				 "viewport":{"x":0,"y":0,"zoom":0.7}}
				""";

		private GenerateResult generateContainer() {
			return generate(graphModel(PLANNER, BUILDER), "Summarize a list of URLs");
		}

		/** test_runner.py:2916 test_inner_node_positions_are_preserved。 */
		@Test
		void innerNodePositionsArePreserved() {
			GenerateResult result = generateContainer();

			Map<String, Object> inner = nodeById(result, "node3");
			Map<String, Object> wrapper = wrapperById(result, "node3");
			assertEquals(240.0, ((Number) ((Map<?, ?>) wrapper.get("position")).get("x")).doubleValue());
			assertEquals(60.0, ((Number) ((Map<?, ?>) wrapper.get("position")).get("y")).doubleValue());
			assertEquals(1002, wrapper.get("zIndex"));
			assertEquals("parent", wrapper.get("extent"));
			assertTrue(inner.containsKey("isInIteration"));
		}

		/** test_runner.py:2941 test_top_level_nodes_still_get_auto_layout。 */
		@Test
		void topLevelNodesStillGetAutoLayout() {
			GenerateResult result = generateContainer();

			List<Double> xs = new ArrayList<>();
			for (Object raw : (List<?>) result.config().get("nodes")) {
				Map<String, Object> node = castMap(raw);
				if (node.get("parentId") == null) {
					xs.add(((Number) ((Map<?, ?>) node.get("position")).get("x")).doubleValue());
				}
			}
			assertEquals(xs.stream().sorted().toList(), xs);
			assertEquals(3, Set.copyOf(xs).size());
		}

		/** test_runner.py:2961 test_sibling_edges_inside_container_are_flagged。 */
		@Test
		void siblingEdgesInsideContainerAreFlagged() {
			GenerateResult result = generateContainer();

			Map<String, Object> innerEdge = null;
			Map<String, Object> outsideEdge = null;
			for (Map<String, Object> edge : edgesOf(result)) {
				if ("node2start".equals(edge.get("source")) && "node3".equals(edge.get("target"))) {
					innerEdge = edge;
				}
				if ("node1".equals(edge.get("source")) && "node2".equals(edge.get("target"))) {
					outsideEdge = edge;
				}
			}
			Map<?, ?> innerData = (Map<?, ?>) innerEdge.get("data");
			assertEquals(Boolean.TRUE, innerData.get("isInIteration"));
			assertEquals("node2", innerData.get("iteration_id"));
			assertEquals(1002, innerEdge.get("zIndex"));
			Map<?, ?> outsideData = (Map<?, ?>) outsideEdge.get("data");
			assertEquals(Boolean.FALSE, outsideData.get("isInIteration"));
			assertEquals(Boolean.FALSE, outsideData.get("isInLoop"));
		}

		private Map<String, Object> wrapperById(GenerateResult result, String nodeId) {
			for (Object raw : (List<?>) result.config().get("nodes")) {
				if (nodeId.equals(castMap(raw).get("id"))) {
					return castMap(raw);
				}
			}
			throw new AssertionError("no node " + nodeId);
		}

	}

	// ==================================================================
	// TestWorkflowGeneratorAppMetadata（test_runner.py:2988-3113）
	// ==================================================================

	@Nested
	class TestWorkflowGeneratorAppMetadata {

		private static final String MINIMAL_BUILDER = """
				{"nodes":[
				  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start"}},
				  {"id":"node2","type":"custom","position":{"x":0,"y":0},"data":{"type":"end","title":"End"}}],
				 "edges":[{"id":"x","source":"node1","target":"node2","type":"custom"}],
				 "viewport":{"x":0,"y":0,"zoom":0.7}}
				""";

		/** test_runner.py:3045 test_surfaces_planner_app_name_and_icon。 */
		@Test
		void surfacesPlannerAppNameAndIcon() {
			String planner = "{\"title\":\"URL Summarizer\",\"description\":\"Fetch a URL and summarize it.\","
					+ "\"app_name\":\"URL Summarizer\",\"icon\":\"📰\",\"nodes\":["
					+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"Take URL.\"},"
					+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"Return summary.\"}]}";

			GenerateResult result = generate(graphModel(planner, MINIMAL_BUILDER), "Summarize a URL");

			assertEquals("", result.error());
			assertEquals("URL Summarizer", result.appName());
			assertEquals("📰", result.icon());
		}

		/** test_runner.py:3065 test_defaults_to_empty_strings_when_planner_omits_metadata。 */
		@Test
		void defaultsToEmptyStringsWhenPlannerOmitsMetadata() {
			String planner = "{\"title\":\"Untitled\",\"description\":\"...\",\"nodes\":["
					+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
					+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}]}";

			GenerateResult result = generate(graphModel(planner, MINIMAL_BUILDER), "x");

			assertEquals("", result.error());
			assertEquals("", result.appName());
			assertEquals("", result.icon());
		}

		/** test_runner.py:3085 test_metadata_is_stripped_of_surrounding_whitespace。 */
		@Test
		void metadataIsStrippedOfSurroundingWhitespace() {
			String planner = "{\"title\":\"x\",\"description\":\"x\",\"app_name\":\"   URL Summarizer   \","
					+ "\"icon\":\"  📰  \",\"nodes\":["
					+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
					+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}]}";

			GenerateResult result = generate(graphModel(planner, MINIMAL_BUILDER), "x");

			assertEquals("URL Summarizer", result.appName());
			assertEquals("📰", result.icon());
		}

	}

	// ==================================================================
	// TestWorkflowGeneratorVariableReferences（test_runner.py:3116-3746）
	// ==================================================================

	@Nested
	class TestWorkflowGeneratorVariableReferences {

		private static final String PLANNER_WITH_START_INPUTS = "{\"title\":\"URL Summarizer\",\"description\":\"Summarize a URL.\","
				+ "\"start_inputs\":[{\"variable\":\"url\",\"label\":\"URL\",\"type\":\"text-input\"}],"
				+ "\"nodes\":[{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"Take URL.\"},"
				+ "{\"label\":\"Summarize\",\"node_type\":\"llm\",\"purpose\":\"Summarize.\"},"
				+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"Return.\"}]}";

		private static final String PLANNER_WITHOUT_START_INPUTS = "{\"title\":\"x\",\"description\":\"x\",\"nodes\":["
				+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
				+ "{\"label\":\"Summarize\",\"node_type\":\"llm\",\"purpose\":\"x\"},"
				+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}]}";

		private static String builderReferencingMissingStartVar(String var) {
			return "{\"nodes\":["
					+ "{\"id\":\"node1\",\"type\":\"custom\",\"position\":{\"x\":0,\"y\":0},\"data\":{\"type\":\"start\",\"title\":\"Start\",\"variables\":[]}},"
					+ "{\"id\":\"node2\",\"type\":\"custom\",\"position\":{\"x\":0,\"y\":0},\"data\":{\"type\":\"llm\",\"title\":\"Summarize\","
					+ "\"prompt_template\":[{\"role\":\"system\",\"text\":\"You summarize URLs.\"},"
					+ "{\"role\":\"user\",\"text\":\"Summarize this: {{#node1." + var + "#}}\"}]}},"
					+ "{\"id\":\"node3\",\"type\":\"custom\",\"position\":{\"x\":0,\"y\":0},\"data\":{\"type\":\"end\",\"title\":\"End\","
					+ "\"outputs\":[{\"variable\":\"summary\",\"value_selector\":[\"node2\",\"text\"]}]}}],"
					+ "\"edges\":[{\"id\":\"e1\",\"source\":\"node1\",\"target\":\"node2\",\"type\":\"custom\"},"
					+ "{\"id\":\"e2\",\"source\":\"node2\",\"target\":\"node3\",\"type\":\"custom\"}],"
					+ "\"viewport\":{\"x\":0,\"y\":0,\"zoom\":0.7}}";
		}

		/** test_runner.py:3198 test_auto_injects_missing_start_variable。 */
		@Test
		void autoInjectsMissingStartVariable() {
			ScriptedModel model = graphModel(PLANNER_WITHOUT_START_INPUTS, builderReferencingMissingStartVar("url"));

			GenerateResult result = generate(model, "Summarize a URL");

			Map<String, Object> start = startNode(result);
			List<?> variables = (List<?>) start.get("variables");
			Map<?, ?> injected = null;
			for (Object raw : variables) {
				if ("url".equals(((Map<?, ?>) raw).get("variable"))) {
					injected = (Map<?, ?>) raw;
				}
			}
			assertEquals("Url", injected.get("label"));
			assertEquals("paragraph", injected.get("type"));
			assertEquals("", result.error());
		}

		/** test_runner.py:3270 test_does_not_re_inject_declared_start_variable。 */
		@Test
		void doesNotReInjectDeclaredStartVariable() {
			String builder = "{\"nodes\":["
					+ "{\"id\":\"node1\",\"type\":\"custom\",\"position\":{\"x\":0,\"y\":0},\"data\":{\"type\":\"start\",\"title\":\"Start\","
					+ "\"variables\":[{\"variable\":\"url\",\"label\":\"URL\",\"type\":\"text-input\",\"required\":true,\"max_length\":256,\"options\":[]}]}},"
					+ "{\"id\":\"node2\",\"type\":\"custom\",\"position\":{\"x\":0,\"y\":0},\"data\":{\"type\":\"llm\",\"title\":\"Summarize\","
					+ "\"prompt_template\":[{\"role\":\"user\",\"text\":\"Summarize {{#node1.url#}}\"}]}},"
					+ "{\"id\":\"node3\",\"type\":\"custom\",\"position\":{\"x\":0,\"y\":0},\"data\":{\"type\":\"end\",\"title\":\"End\","
					+ "\"outputs\":[{\"variable\":\"out\",\"value_selector\":[\"node2\",\"text\"]}]}}],"
					+ "\"edges\":[{\"id\":\"e1\",\"source\":\"node1\",\"target\":\"node2\",\"type\":\"custom\"},"
					+ "{\"id\":\"e2\",\"source\":\"node2\",\"target\":\"node3\",\"type\":\"custom\"}],"
					+ "\"viewport\":{\"x\":0,\"y\":0,\"zoom\":0.7}}";
			ScriptedModel model = graphModel(PLANNER_WITH_START_INPUTS, builder);

			GenerateResult result = generate(model, "Summarize a URL");

			Map<String, Object> start = startNode(result);
			List<Map<?, ?>> urls = new ArrayList<>();
			for (Object raw : (List<?>) start.get("variables")) {
				if ("url".equals(((Map<?, ?>) raw).get("variable"))) {
					urls.add((Map<?, ?>) raw);
				}
			}
			assertEquals(1, urls.size());
			assertEquals("text-input", urls.get(0).get("type"));
		}

		/** test_runner.py:3344 test_value_selector_references_are_walked。 */
		@Test
		void valueSelectorReferencesAreWalked() {
			String builder = "{\"nodes\":["
					+ "{\"id\":\"node1\",\"type\":\"custom\",\"position\":{\"x\":0,\"y\":0},\"data\":{\"type\":\"start\",\"title\":\"Start\",\"variables\":[]}},"
					+ "{\"id\":\"node2\",\"type\":\"custom\",\"position\":{\"x\":0,\"y\":0},\"data\":{\"type\":\"code\",\"title\":\"Process\","
					+ "\"code_language\":\"python3\",\"code\":\"def main(topic): return {'result': topic}\","
					+ "\"variables\":[{\"variable\":\"topic\",\"value_selector\":[\"node1\",\"topic\"]}],"
					+ "\"outputs\":{\"result\":{\"type\":\"string\",\"children\":null}}}},"
					+ "{\"id\":\"node3\",\"type\":\"custom\",\"position\":{\"x\":0,\"y\":0},\"data\":{\"type\":\"end\",\"title\":\"End\","
					+ "\"outputs\":[{\"variable\":\"out\",\"value_selector\":[\"node2\",\"result\"]}]}}],"
					+ "\"edges\":[{\"id\":\"e1\",\"source\":\"node1\",\"target\":\"node2\",\"type\":\"custom\"},"
					+ "{\"id\":\"e2\",\"source\":\"node2\",\"target\":\"node3\",\"type\":\"custom\"}],"
					+ "\"viewport\":{\"x\":0,\"y\":0,\"zoom\":0.7}}";
			Map<String, Object> plannerPayload = Json.readMap(PLANNER_WITHOUT_START_INPUTS);
			List<?> plannerNodes = (List<?>) plannerPayload.get("nodes");
			Map<String, Object> process = castMap(plannerNodes.get(1));
			process.put("label", "Process");
			process.put("node_type", "code");
			ScriptedModel model = graphModel(Json.write(plannerPayload), builder);

			GenerateResult result = generate(model, "x");

			Map<String, Object> start = startNode(result);
			Set<String> names = new java.util.HashSet<>();
			for (Object raw : (List<?>) start.get("variables")) {
				names.add(String.valueOf(((Map<?, ?>) raw).get("variable")));
			}
			assertTrue(names.contains("topic"));
		}

		/** test_runner.py:3695 test_start_inputs_flow_into_builder_user_prompt。 */
		@Test
		void startInputsFlowIntoBuilderUserPrompt() {
			ScriptedModel model = graphModel(PLANNER_WITH_START_INPUTS, builderReferencingMissingStartVar("url"));

			WorkflowGenerator.generateResult(request(model, 4, null, Map.of(), "Summarize a URL", "", null));

			String builderUserPrompt = userPrompt(model, "node1");
			assertTrue(builderUserPrompt.contains("Start inputs"));
			assertTrue(builderUserPrompt.contains("variable='url'"));
			assertTrue(builderUserPrompt.contains("type='text-input'"));
		}

		private Map<String, Object> startNode(GenerateResult result) {
			for (Object raw : (List<?>) result.config().get("nodes")) {
				if ("start".equals(Graphs.data(castMap(raw)).get("type"))) {
					return Graphs.data(castMap(raw));
				}
			}
			throw new AssertionError("no start node");
		}

	}

	// ==================================================================
	// TestWorkflowGeneratorNodeIdHyphens（test_runner.py:3749-3923）
	// ==================================================================

	@Nested
	class TestWorkflowGeneratorNodeIdHyphens {

		private static final String PLANNER = "{\"title\":\"Translator\",\"description\":\"Translate text.\","
				+ "\"start_inputs\":[{\"variable\":\"text\",\"label\":\"Text\",\"type\":\"paragraph\"}],"
				+ "\"nodes\":[{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
				+ "{\"label\":\"Translate\",\"node_type\":\"llm\",\"purpose\":\"x\"},"
				+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}]}";

		private static final String HYPHENATED_BUILDER = """
				{"nodes":[
				  {"id":"node-1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start","variables":[
				    {"variable":"text","label":"Text","type":"paragraph","required":true,"max_length":4096,"options":[]}]}},
				  {"id":"node-2","type":"custom","position":{"x":0,"y":0},"data":{"type":"llm","title":"Translate",
				    "prompt_template":[{"role":"user","text":"Translate {{#node-1.text#}} to en, es, fr, de."}]}},
				  {"id":"node-3","type":"custom","position":{"x":0,"y":0},"data":{"type":"end","title":"End",
				    "outputs":[{"variable":"result","value_selector":["node-2","text"]}]}}],
				 "edges":[
				  {"id":"e1","source":"node-1","target":"node-2","type":"custom"},
				  {"id":"e2","source":"node-2","target":"node-3","type":"custom"}],
				 "viewport":{"x":0,"y":0,"zoom":0.7}}
				""";

		/** test_runner.py:3834 test_strips_hyphens_from_every_node_id。 */
		@Test
		void stripsHyphensFromEveryNodeId() {
			ScriptedModel model = graphModel(PLANNER, HYPHENATED_BUILDER);

			GenerateResult result = generate(model, "Translate text");

			assertEquals(List.of("node1", "node2", "node3"), nodeIds(result));
			List<String> endpoints = edgesOf(result).stream()
				.map(edge -> edge.get("source") + "|" + edge.get("target"))
				.toList();
			assertTrue(endpoints.contains("node1|node2"));
			assertTrue(endpoints.contains("node2|node3"));
		}

		/** test_runner.py:3857 test_rewrites_placeholder_string_when_id_is_remapped。 */
		@Test
		void rewritesPlaceholderStringWhenIdIsRemapped() {
			ScriptedModel model = graphModel(PLANNER, HYPHENATED_BUILDER);

			GenerateResult result = generate(model, "Translate text");

			Map<String, Object> llm = nodeById(result, "node2");
			String userText = "";
			for (Object raw : (List<?>) llm.get("prompt_template")) {
				if ("user".equals(((Map<?, ?>) raw).get("role"))) {
					userText = String.valueOf(((Map<?, ?>) raw).get("text"));
				}
			}
			assertFalse(userText.contains("{{#node-1.text#}}"));
			assertTrue(userText.contains("{{#node1.text#}}"));
		}

		/** test_runner.py:3879 test_rewrites_value_selector_lists。 */
		@Test
		void rewritesValueSelectorLists() {
			ScriptedModel model = graphModel(PLANNER, HYPHENATED_BUILDER);

			GenerateResult result = generate(model, "Translate text");

			Map<String, Object> end = nodeById(result, "node3");
			assertEquals(Json.readList("[\"node2\",\"text\"]"),
					((Map<?, ?>) ((List<?>) end.get("outputs")).get(0)).get("value_selector"));
		}

		/** test_runner.py:3896 test_leaves_already_clean_ids_untouched。 */
		@Test
		void leavesAlreadyCleanIdsUntouched() {
			String cleanBuilder = HYPHENATED_BUILDER.replace("node-", "node");
			ScriptedModel model = graphModel(PLANNER, cleanBuilder);

			GenerateResult result = generate(model, "x");

			assertFalse(Json.write(result.config()).contains("node-"));
		}

	}

	// ==================================================================
	// TestWorkflowGeneratorStructuredErrors（test_runner.py:3926-4542）
	// ==================================================================

	@Nested
	class TestWorkflowGeneratorStructuredErrors {

	/** 夹具式入口：planner 与 builder 都是整图 JSON，经 graphModel 拆解后跑完整流水线。 */
		private GenerateResult generateFixture(String planner, String builder) {
			return WorkflowGenerator.generateResult(
					request(graphModel(planner, builder), 4, null, Map.of(), "x", "", null));
		}

		/** test_runner.py:3943 test_happy_path_returns_empty_errors_list。 */
		@Test
		void happyPathReturnsEmptyErrorsList() {
			String planner = "{\"title\":\"x\",\"description\":\"x\",\"nodes\":["
					+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
					+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}]}";
			String builder = """
					{"nodes":[
					  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start"}},
					  {"id":"node2","type":"custom","position":{"x":0,"y":0},"data":{"type":"end","title":"End"}}],
					 "edges":[{"id":"x","source":"node1","target":"node2","type":"custom"}],
					 "viewport":{"x":0,"y":0,"zoom":0.7}}
					""";

			GenerateResult result = generateFixture(planner, builder);

			assertEquals("", result.error());
			assertEquals(List.of(), result.errors());
		}

		/** test_runner.py:3983 test_validator_rejects_dangling_parent_id。 */
		@Test
		void validatorRejectsDanglingParentId() {
			String planner = "{\"title\":\"x\",\"description\":\"x\",\"nodes\":["
					+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
					+ "{\"label\":\"LLM\",\"node_type\":\"llm\",\"purpose\":\"x\"},"
					+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}]}";
			String builder = """
					{"nodes":[
					  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start"}},
					  {"id":"node2","type":"custom","position":{"x":0,"y":0},"data":{"type":"llm","title":"LLM","parentId":"ghostcontainer"}},
					  {"id":"node3","type":"custom","position":{"x":0,"y":0},"data":{"type":"end","title":"End"}}],
					 "edges":[
					  {"id":"a","source":"node1","target":"node2","type":"custom"},
					  {"id":"b","source":"node2","target":"node3","type":"custom"}],
					 "viewport":{"x":0,"y":0,"zoom":0.7}}
					""";

			GenerateResult result = generateFixture(planner, builder);

			assertTrue(codes(result).contains(ErrorCode.UNKNOWN_NODE_REFERENCE));
		}

		/** test_runner.py:4033 test_validator_rejects_container_without_children。 */
		@Test
		void validatorRejectsContainerWithoutChildren() {
			String planner = "{\"title\":\"x\",\"description\":\"x\",\"nodes\":["
					+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
					+ "{\"label\":\"Loop\",\"node_type\":\"iteration\",\"purpose\":\"x\"},"
					+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}]}";
			String builder = """
					{"nodes":[
					  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start"}},
					  {"id":"node2","type":"custom","position":{"x":0,"y":0},"data":{"type":"iteration","title":"Loop"}},
					  {"id":"node3","type":"custom","position":{"x":0,"y":0},"data":{"type":"end","title":"End"}}],
					 "edges":[
					  {"id":"a","source":"node1","target":"node2","type":"custom"},
					  {"id":"b","source":"node2","target":"node3","type":"custom"}],
					 "viewport":{"x":0,"y":0,"zoom":0.7}}
					""";

			GenerateResult result = generateFixture(planner, builder);

			assertTrue(codes(result).contains(ErrorCode.INVALID_CONTAINER));
		}

		/** test_runner.py:4084 test_validator_rejects_unknown_tool。 */
		@Test
		void validatorRejectsUnknownTool() {
			String planner = "{\"title\":\"x\",\"description\":\"x\",\"nodes\":["
					+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
					+ "{\"label\":\"Search\",\"node_type\":\"tool\",\"purpose\":\"Search with google/search.\"},"
					+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}]}";
			String builder = """
					{"nodes":[
					  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start"}},
					  {"id":"node2","type":"custom","position":{"x":0,"y":0},"data":{"type":"tool","title":"Search",
					    "provider_id":"google","provider_type":"builtin","provider_name":"google",
					    "tool_name":"fake_search","tool_label":"Fake","tool_node_version":"2"}},
					  {"id":"node3","type":"custom","position":{"x":0,"y":0},"data":{"type":"end","title":"End"}}],
					 "edges":[
					  {"id":"a","source":"node1","target":"node2","type":"custom"},
					  {"id":"b","source":"node2","target":"node3","type":"custom"}],
					 "viewport":{"x":0,"y":0,"zoom":0.7}}
					""";
			// 只有 real_search 装着；fake_search 是幻觉。上游的 installed_tools 集合在这里由目录导出。
			List<ToolCatalogueEntry> catalogue = List.of(toolEntry("google", "real_search"));
			ScriptedModel model = graphModel(planner, builder);

			GenerateResult result = WorkflowGenerator
				.generateResult(request(model, 4, catalogue, Map.of(), "x", "", null));

			assertTrue(codes(result).contains(ErrorCode.UNKNOWN_TOOL));
		}

		/** test_runner.py:4146 test_validator_skips_tool_check_when_catalogue_is_none。 */
		@Test
		void validatorSkipsToolCheckWhenCatalogueIsNone() {
			String planner = "{\"title\":\"x\",\"description\":\"x\",\"nodes\":["
					+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
					+ "{\"label\":\"Search\",\"node_type\":\"tool\",\"purpose\":\"Search with google/search.\"},"
					+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}]}";
			String builder = """
					{"nodes":[
					  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start"}},
					  {"id":"node2","type":"custom","position":{"x":0,"y":0},"data":{"type":"tool","title":"Search",
					    "provider_id":"google","provider_name":"google","tool_name":"any_tool"}},
					  {"id":"node3","type":"custom","position":{"x":0,"y":0},"data":{"type":"end","title":"End"}}],
					 "edges":[
					  {"id":"a","source":"node1","target":"node2","type":"custom"},
					  {"id":"b","source":"node2","target":"node3","type":"custom"}],
					 "viewport":{"x":0,"y":0,"zoom":0.7}}
					""";
			ScriptedModel model = graphModel(planner, builder);

			GenerateResult result = WorkflowGenerator
				.generateResult(request(model, 4, null, Map.of(), "x", "", null));

			assertFalse(codes(result).contains(ErrorCode.UNKNOWN_TOOL));
		}

		/** test_runner.py:4205 test_validator_emits_missing_terminal_code。 */
		@Test
		void validatorEmitsMissingTerminalCode() {
			String planner = "{\"title\":\"x\",\"description\":\"x\",\"nodes\":["
					+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
					+ "{\"label\":\"Process\",\"node_type\":\"llm\",\"purpose\":\"x\"}]}";
			String builder = """
					{"nodes":[
					  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start"}},
					  {"id":"node2","type":"custom","position":{"x":0,"y":0},"data":{"type":"llm","title":"Process"}}],
					 "edges":[{"source":"node1","target":"node2"}],
					 "viewport":{"x":0,"y":0,"zoom":0.7}}
					""";

			GenerateResult result = generateFixture(planner, builder);

			assertTrue(codes(result).contains(ErrorCode.MISSING_TERMINAL));
		}

		/** test_runner.py:4244 test_rejects_undeclared_code_reference_even_with_one_output。 */
		@Test
		void rejectsUndeclaredCodeReferenceEvenWithOneOutput() {
			String planner = "{\"title\":\"x\",\"description\":\"x\",\"nodes\":["
					+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
					+ "{\"label\":\"Code\",\"node_type\":\"code\",\"purpose\":\"x\"},"
					+ "{\"label\":\"LLM\",\"node_type\":\"llm\",\"purpose\":\"x\"},"
					+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}]}";
			String builder = """
					{"nodes":[
					  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start"}},
					  {"id":"node2","type":"custom","position":{"x":0,"y":0},"data":{"type":"code","title":"Code",
					    "outputs":{"summary":{"type":"string"}}}},
					  {"id":"node3","type":"custom","position":{"x":0,"y":0},"data":{"type":"llm","title":"LLM",
					    "prompt_template":[{"role":"user","text":"Look at {{#node2.mystery#}}."}]}},
					  {"id":"node4","type":"custom","position":{"x":0,"y":0},"data":{"type":"end","title":"End",
					    "outputs":[{"variable":"out","value_selector":["node2","mystery"]}]}}],
					 "edges":[
					  {"id":"a","source":"node1","target":"node2","type":"custom"},
					  {"id":"b","source":"node2","target":"node3","type":"custom"},
					  {"id":"c","source":"node3","target":"node4","type":"custom"}],
					 "viewport":{"x":0,"y":0,"zoom":0.7}}
					""";

			GenerateResult result = generateFixture(planner, builder);

			assertEquals(List.of(ErrorCode.UNRESOLVED_REFERENCE), codes(result));
			Map<String, Object> llm = nodeById(result, "node3");
			assertEquals("Look at {{#node2.mystery#}}.",
					((Map<?, ?>) ((List<?>) llm.get("prompt_template")).get(0)).get("text"));
			Map<String, Object> end = nodeById(result, "node4");
			assertEquals(Json.readList("[\"node2\",\"mystery\"]"),
					((Map<?, ?>) ((List<?>) end.get("outputs")).get(0)).get("value_selector"));
		}

		/**
		 * test_runner.py:4313 test_keeps_unresolved_reference_when_source_outputs_are_ambiguous——上游直调
		 * {@code _reconcile} + {@code _collect_unresolved_refs}；本移植经完整流水线断言同一个信封错误。
		 */
		@Test
		void keepsUnresolvedReferenceWhenSourceOutputsAreAmbiguous() {
			String planner = "{\"title\":\"x\",\"description\":\"x\",\"nodes\":["
					+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
					+ "{\"label\":\"Code\",\"node_type\":\"code\",\"purpose\":\"x\"},"
					+ "{\"label\":\"LLM\",\"node_type\":\"llm\",\"purpose\":\"x\"},"
					+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}]}";
			String builder = """
					{"nodes":[
					  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start","variables":[]}},
					  {"id":"node2","type":"custom","position":{"x":0,"y":0},"data":{"type":"code","title":"Code",
					    "outputs":{"summary":{"type":"string"},"details":{"type":"string"}}}},
					  {"id":"node3","type":"custom","position":{"x":0,"y":0},"data":{"type":"llm","title":"LLM",
					    "prompt_template":[{"role":"user","text":"Look at {{#node2.mystery#}}."}]}},
					  {"id":"node4","type":"custom","position":{"x":0,"y":0},"data":{"type":"end","title":"End",
					    "outputs":[{"variable":"out","value_selector":["node2","mystery"]}]}}],
					 "edges":[
					  {"id":"a","source":"node1","target":"node2","type":"custom"},
					  {"id":"b","source":"node2","target":"node3","type":"custom"},
					  {"id":"c","source":"node3","target":"node4","type":"custom"}],
					 "viewport":{"x":0,"y":0,"zoom":0.7}}
					""";

			GenerateResult result = generateFixture(planner, builder);

			assertEquals(List.of(ErrorCode.UNRESOLVED_REFERENCE), codes(result));
			GenerateError error = result.errors().get(0);
			assertEquals("Reference {#node2.mystery#} not declared on node 'node2'", error.detail());
			assertEquals("node2", error.nodeId());
		}

		/** test_runner.py:4430 test_planner_json_failure_retries_once_then_recovers。 */
		@Test
		void plannerJsonFailureRetriesOnceThenRecovers() {
			String planner = "{\"title\":\"x\",\"description\":\"x\",\"nodes\":["
					+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
					+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}]}";
			String builder = """
					{"nodes":[
					  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start"}},
					  {"id":"node2","type":"custom","position":{"x":0,"y":0},"data":{"type":"end","title":"End"}}],
					 "edges":[{"id":"x","source":"node1","target":"node2","type":"custom"}],
					 "viewport":{"x":0,"y":0,"zoom":0.7}}
					""";
			ScriptedModel base = graphModel(planner, builder);
			ScriptedModel model = new ScriptedModel(base.plannerResponses.get(0), configsOf(base));
			model.plannerResponses = List.of("[]", base.plannerResponses.get(0));

			GenerateResult result = generate(model, "x");

			assertEquals("", result.error());
			assertEquals(List.of(), result.errors());
			assertEquals(4, model.calls);
		}

		/** test_runner.py:4492 test_planner_json_failure_retries_only_once_then_gives_up。 */
		@Test
		void plannerJsonFailureRetriesOnlyOnceThenGivesUp() {
			ScriptedModel model = new ScriptedModel("[]", Map.of());

			GenerateResult result = generate(model, "x");

			assertTrue(codes(result).contains(ErrorCode.INVALID_JSON));
			assertEquals(2, model.calls);
		}

		/** test_runner.py:4514 test_planner_invalid_json_emits_invalid_json_code。 */
		@Test
		void plannerInvalidJsonEmitsInvalidJsonCode() {
			ScriptedModel model = new ScriptedModel("definitely not json", Map.of());

			GenerateResult result = generate(model, "x");

			Set<ErrorCode> allowed = Set.of(ErrorCode.INVALID_JSON, ErrorCode.INVALID_SCHEMA, ErrorCode.MODEL_ERROR);
			assertTrue(codes(result).stream().anyMatch(allowed::contains));
		}

		private Map<String, String> configsOf(ScriptedModel model) {
			Map<String, String> configs = new HashMap<>();
			for (String nodeId : List.of("node1", "node2")) {
				configs.put(nodeId, "{\"variables\":[],\"outputs\":[]}");
			}
			return configs;
		}

	}

	// ==================================================================
	// TestWorkflowGeneratorDuplicateNodeIds（test_runner.py:5305-5352）
	// ==================================================================

	@Nested
	class TestWorkflowGeneratorDuplicateNodeIds {

		/** test_runner.py:5308 test_duplicate_ids_surface_dedicated_code。 */
		@Test
		void duplicateIdsSurfaceDedicatedCode() {
			String planner = "{\"title\":\"t\",\"description\":\"d\",\"nodes\":["
					+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"x\"},"
					+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"x\"}]}";
			String builder = """
					{"nodes":[
					  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start","variables":[]}},
					  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"end","title":"End","outputs":[]}}],
					 "edges":[{"source":"node1","target":"node1"}],
					 "viewport":{"x":0,"y":0,"zoom":0.7}}
					""";
			ScriptedModel model = graphModel(planner, builder);

			GenerateResult result = generate(model, "x");

			Set<ErrorCode> unique = Set.copyOf(codes(result));
			assertEquals(Set.of(ErrorCode.INVALID_SCHEMA), unique);
		}

	}

	// ==================================================================
	// TestWorkflowGeneratorStream（test_runner.py:5413-5512）
	// ==================================================================

	@Nested
	class TestWorkflowGeneratorStream {

		private static final String PLANNER = "{\"title\":\"URL Summarizer\",\"description\":\"Fetch a URL, summarize it, return the summary.\","
				+ "\"app_name\":\"Summarizer\",\"icon\":\"🔗\",\"nodes\":["
				+ "{\"label\":\"Start\",\"node_type\":\"start\",\"purpose\":\"User submits URL.\"},"
				+ "{\"label\":\"Summarize\",\"node_type\":\"llm\",\"purpose\":\"Summarize the page.\"},"
				+ "{\"label\":\"End\",\"node_type\":\"end\",\"purpose\":\"Return summary.\"}]}";

		private static final String BUILDER = """
				{"nodes":[
				  {"id":"node1","type":"custom","position":{"x":0,"y":0},"data":{"type":"start","title":"Start","desc":"","variables":[]}},
				  {"id":"node2","type":"custom","position":{"x":0,"y":0},"data":{"type":"llm","title":"Summarize","desc":"",
				    "prompt_template":[{"role":"user","text":"{{#node1.url#}}"}]}},
				  {"id":"node3","type":"custom","position":{"x":0,"y":0},"data":{"type":"end","title":"End","desc":"",
				    "outputs":[{"variable":"summary","value_selector":["node2","text"]}]}}],
				 "edges":[
				  {"id":"x","source":"node1","target":"node2","type":"custom"},
				  {"id":"y","source":"node2","target":"node3","type":"custom"}],
				 "viewport":{"x":0,"y":0,"zoom":0.7}}
				""";

		/** test_runner.py:5416 test_stream_emits_plan_then_result（mode 子断言不移植：信封无 mode 键）。 */
		@Test
		void streamEmitsPlanThenResult() {
			ScriptedModel model = graphModel(PLANNER, BUILDER);

			List<GenerationEvent> events = new ArrayList<>();
			WorkflowGenerator.generate(request(model, 4, null, Map.of(), "Summarize a URL", "", null))
				.forEachRemaining(events::add);

			assertEquals(2, events.size());
			assertTrue(events.get(0) instanceof GenerationEvent.Plan);
			assertTrue(events.get(1) instanceof GenerationEvent.Result);

			PlanEvent plan = ((GenerationEvent.Plan) events.get(0)).event();
			assertEquals("URL Summarizer", plan.title());
			assertEquals("Summarizer", plan.appName());
			assertEquals(List.of("start", "llm", "end"), plan.nodes().stream()
				.map(node -> String.valueOf(node.get("node_type")))
				.toList());
			assertEquals("Start", plan.nodes().get(0).get("label"));
			assertEquals("User submits URL.", plan.nodes().get(0).get("purpose"));

			GenerateResult result = ((GenerationEvent.Result) events.get(1)).result();
			assertEquals("", result.error());
			assertEquals(List.of("start", "llm", "end"), nodeIds(result).stream()
				.map(id -> String.valueOf(Graphs.data(nodeByIdRaw(result, id)).get("type")))
				.toList());
		}

		/** test_runner.py:5446 test_stream_planner_failure_emits_only_result。 */
		@Test
		void streamPlannerFailureEmitsOnlyResult() {
			AlwaysFailsModel model = new AlwaysFailsModel(() -> new RuntimeException("planner exploded"));

			List<GenerationEvent> events = new ArrayList<>();
			WorkflowGenerator.generate(request(model, 4, null, Map.of(), "x", "", null))
				.forEachRemaining(events::add);

			assertEquals(1, events.size());
			assertTrue(events.get(0) instanceof GenerationEvent.Result);
			GenerateResult result = ((GenerationEvent.Result) events.get(0)).result();
			assertTrue(result.error().contains("planner exploded"));
			assertEquals(List.of(), result.config().get("nodes"));
		}

		/** test_runner.py:5474 test_stream_and_blocking_results_match（mode 子断言不移植）。 */
		@Test
		void streamAndBlockingResultsMatch() {
			ScriptedModel streamModel = graphModel(PLANNER, BUILDER);
			ScriptedModel blockingModel = graphModel(PLANNER, BUILDER);

			List<GenerationEvent> events = new ArrayList<>();
			WorkflowGenerator.generate(request(streamModel, 4, null, Map.of(), "Greet me", "", null))
				.forEachRemaining(events::add);
			GenerateResult streamResult = ((GenerationEvent.Result) events.get(events.size() - 1)).result();
			GenerateResult blockingResult = WorkflowGenerator
				.generateResult(request(blockingModel, 4, null, Map.of(), "Greet me", "", null));

			assertEquals(blockingResult, streamResult);
		}

		private Map<String, Object> nodeByIdRaw(GenerateResult result, String id) {
			for (Object raw : (List<?>) result.config().get("nodes")) {
				if (id.equals(castMap(raw).get("id"))) {
					return castMap(raw);
				}
			}
			throw new AssertionError("no node " + id);
		}

	}

}
