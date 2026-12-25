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
package com.alibaba.cloud.ai.studio.generator.generator.builder;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.alibaba.cloud.ai.studio.generator.admin.AdminEngine;
import com.alibaba.cloud.ai.studio.generator.admin.AdminPromptTemplates;
import com.alibaba.cloud.ai.studio.generator.generator.Json;
import com.alibaba.cloud.ai.studio.generator.generator.ScriptedModel;
import com.alibaba.cloud.ai.studio.generator.generator.engine.DifyTestEngine;
import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.StageJsonException;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.StageSchemaException;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.Sleeper;
import com.alibaba.cloud.ai.studio.generator.generator.planner.PlanParsing;
import com.alibaba.cloud.ai.studio.generator.generator.prompts.DifyPromptTemplates;
import com.alibaba.cloud.ai.studio.generator.llm.LlmClient;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link NodeBuilderStage} 的测试。两个嵌套类：
 * <ul>
 * <li>{@code Upstream}——上游端到端测试中<b>只关于 Builder 阶段</b>的断言（调用次数、纠正消息、不泄漏响应原文、
 * 并发上限、fail-fast）的直调移植（{@code DifyTestEngine} + {@code DifyPromptTemplates} + {@link ScriptedModel}），
 * 方法名带 {@code Direct} 后缀；这些测试在任务 7 再以端到端形式整条移植，出处逐条写在各自的 Javadoc 里：
 * {@code TestParallelNodeBuilder}（:533、:589、:635、:677）、{@code TestBoundedFragmentRecovery}
 * （:988、:1012、:1034、:1057、:1100）、{@code TestReasoningEnvelopeParsing} 的 Builder 端（:1253、:1274）。</li>
 * <li>{@code Admin}——admin 引擎下的钉子：提示词只圈定目标节点、config 契约拒绝包装键与未知键（计划的 Step 1 原文）。</li>
 * </ul>
 *
 * <p>
 * 说明两处与计划文本的出入：Admin 断言里的结尾行写成 ASCII 的 {@code {"config": {...}}}（计划里的 {@code …}
 * 是文档简写——任务 3 已落地的 admin 头段同样写三个点；Dify 模板原文也是三个点）；
 * {@code builderInput(plan(), null)} 用本类的本地夹具（计划 4 的共享 {@code AdminFixtures} 推迟到
 * {@code BuilderInput} 落地后建立，本任务与它同期，先按任务 4 的先例放本地版）。
 */
class NodeBuilderStageTest {

	/** {@code TestBoundedFragmentRecovery._PLAN}（test_runner.py:956-971）：start → llm → end 三节点。 */
	private static final String RECOVERY_PLAN = """
			{"title": "Recovery flow", "description": "Return a summary.",
			 "nodes": [
			   {"id": "node1", "label": "Start", "node_type": "start", "purpose": "Start."},
			   {"id": "node2", "label": "Summary", "node_type": "llm", "purpose": "Summarize."},
			   {"id": "node3", "label": "End", "node_type": "end", "purpose": "Return summary."}],
			 "edges": [{"source": "node1", "target": "node2"}, {"source": "node2", "target": "node3"}]}
			""";

	/** {@code TestBoundedFragmentRecovery._CONFIGS}（test_runner.py:972-973 + 夹具内展开）。 */
	private static final Map<String, String> RECOVERY_CONFIGS = Map.of("node1", "{\"variables\": []}",
			"node2",
			"{\"model\": {\"provider\": \"openai\", \"name\": \"gpt-4o\", \"mode\": \"chat\", \"completion_params\": {}},"
					+ " \"prompt_template\": [{\"role\": \"user\", \"text\": \"Return a concise summary.\"}],"
					+ " \"context\": {\"enabled\": false, \"variable_selector\": []}, \"vision\": {\"enabled\": false}}",
			"node3", "{\"outputs\": [{\"variable\": \"summary\", \"value_selector\": [\"node2\", \"text\"]}]}");

	/** {@code TestParallelNodeBuilder.test_builder_response_without_config_object_fails_closed} 的两节点计划。 */
	private static final String TWO_NODE_PLAN = """
			{"title": "x", "description": "x",
			 "nodes": [
			   {"id": "node1", "label": "Start", "node_type": "start", "purpose": "x"},
			   {"id": "node2", "label": "End", "node_type": "end", "purpose": "x"}],
			 "edges": [{"source": "node1", "target": "node2"}]}
			""";

	/** {@code TestReasoningEnvelopeParsing._PLAN}（test_runner.py:1177-1193）：start → end，带入口输入。 */
	private static final String ENVELOPE_PLAN = """
			{"title": "Team announcement", "description": "Return the announcement unchanged.",
			 "nodes": [
			   {"id": "start", "label": "Start", "node_type": "start", "purpose": "Receive announcement."},
			   {"id": "end", "label": "End", "node_type": "end", "purpose": "Return announcement as result."}],
			 "edges": [{"source": "start", "target": "end"}],
			 "start_inputs": [{"variable": "announcement", "label": "Announcement", "type": "text-input"}]}
			""";

	/** {@code TestReasoningEnvelopeParsing._CONFIGS}（test_runner.py:1194-1195 + 夹具内展开）。 */
	private static final Map<String, String> ENVELOPE_CONFIGS = Map.of("start",
			"{\"variables\": [{\"variable\": \"announcement\", \"label\": \"Announcement\", \"type\": \"text-input\","
					+ " \"required\": true, \"max_length\": 4096, \"options\": []}]}",
			"end", "{\"outputs\": [{\"variable\": \"result\", \"value_selector\": [\"start\", \"announcement\"]}]}");

	/** {@code _ReasoningEnvelopeModel} 的默认前缀（test_runner.py:1136）：信封里塞了一个合成 config。 */
	private static final String ENVELOPE_PREFIX = "<think><!--dify-deepseek-reasoning-->{\"config\": {}}</think>\n";

	/** 计划 4 夹具的 {@code PLAN}（AdminFixtures 规格原文）。 */
	private static final String ADMIN_PLAN = """
			{"title":"City Guide","description":"Recommend attractions for a city.","app_name":"City Guide","icon":"📍",
			 "start_inputs":[{"variable":"city","label":"City","type":"String"}],
			 "nodes":[
			   {"id":"node1","label":"Start","node_type":"Start","purpose":"Collect the city."},
			   {"id":"node2","label":"Recommend","node_type":"LLM","purpose":"Recommend three attractions."},
			   {"id":"node3","label":"End","node_type":"End","purpose":"Return the recommendations."}],
			 "edges":[{"source":"node1","target":"node2"},{"source":"node2","target":"node3"}]}
			""";

	private static final WorkflowEngine ADMIN = new AdminEngine();

	private static Map<String, Object> recoveryPlan() {
		return Json.readMap(RECOVERY_PLAN);
	}

	private static Map<String, Object> envelopePlan() {
		return Json.readMap(ENVELOPE_PLAN);
	}

	/** 上游直调用例的 {@link NodeBuilderStage.BuilderInput}：workflow 模式夹具（provider/model 与上游一致）。 */
	private static NodeBuilderStage.BuilderInput difyInput(LlmClient model, Map<String, Object> plan, int maxWorkers) {
		return new NodeBuilderStage.BuilderInput(model, Map.of(), "openai", "gpt-4o", "chat", "Summarize text", "",
				PlanParsing.planNodes(plan), PlanParsing.planEdges(plan), "", List.of(), List.of(), List.of(), null, null, null,
				new DifyTestEngine(), DifyPromptTemplates.INSTANCE, Sleeper.DEFAULT, null, maxWorkers);
	}

	/** 逐节点消息列表里某次调用的最后一条消息正文（纠正消息在第 2 次调用的末尾）。 */
	private static String lastMessageContent(ScriptedModel model, String nodeId, int callIndex) {
		List<LlmClient.Message> messages = model.messagesByNode.get(nodeId).get(callIndex);
		return messages.get(messages.size() - 1).content();
	}

	/**
	 * {@code AdminFixtures.builderInput(plan, configs, nodeOutputs)} 的本任务本地版（与任务 4 的
	 * {@code input(...)} 本地版同一先例）：只拼提示词的用例不需要模型，{@code llm} 为 {@code null}；
	 * {@code configs} 仅占位（拼提示词用不到配置）。
	 */
	private static NodeBuilderStage.BuilderInput builderInput(Map<String, Object> plan,
			Map<String, Map<String, Object>> configs) {
		return new NodeBuilderStage.BuilderInput(null, Map.of(), "9ec8c04a", "GLM-5.3-Flash", "chat", "推荐一个城市的景点",
				"", PlanParsing.planNodes(plan), PlanParsing.planEdges(plan), "", List.of(), List.of(), PlanParsing.startInputs(plan),
				null, null, null, new AdminEngine(), new AdminPromptTemplates(), Sleeper.DEFAULT, null, 6);
	}

	@Nested
	class Upstream {

		/**
		 * {@code TestParallelNodeBuilder.test_builder_concurrency_caps_at_configured_workers}
		 * （test_runner.py:533-553）的直接移植：maxWorkers=2、默认 2 方栅栏；断言调用次数与并发峰值
		 * （图形状的断言属装配层，任务 7 端到端补全）。
		 */
		@Test
		void builderConcurrencyCapsAtConfiguredWorkersDirect() {
			ScriptedModel model = new ScriptedModel(RECOVERY_PLAN, RECOVERY_CONFIGS);
			Map<String, Map<String, Object>> configs = NodeBuilderStage
				.runParallelNodeBuilders(difyInput(model, recoveryPlan(), 2));
			assertEquals(Json.readMap(RECOVERY_CONFIGS.get("node2")), configs.get("node2"));
			assertEquals(3, model.builderCalls);
			assertEquals(2, model.maxActiveBuilders);
		}

		/**
		 * {@code TestParallelNodeBuilder.test_higher_worker_config_runs_all_builders_in_one_wave}
		 * （test_runner.py:589-611）的直接移植：3 方栅栏对 maxWorkers=5——全部 Builder 必须同一波并发，
		 * 否则栅栏超时直接失败（与上游同样的"过不了就死锁"证明法）。
		 */
		@Test
		void higherWorkerConfigRunsAllBuildersInOneWaveDirect() {
			ScriptedModel model = new ScriptedModel(RECOVERY_PLAN, RECOVERY_CONFIGS, 3);
			NodeBuilderStage.runParallelNodeBuilders(difyInput(model, recoveryPlan(), 5));
			assertEquals(3, model.builderCalls);
			assertEquals(3, model.maxActiveBuilders);
		}

		/**
		 * {@code TestParallelNodeBuilder.test_failed_builder_cancels_queued_builders}
		 * （test_runner.py:635-669）的直接移植：单 worker，node1 立即失败、node2 占住 worker、node3 排队；
		 * 失败必须取消排队的 node3——它一次模型调用都不能有。错误码映射（MODEL_ERROR 信封）在任务 7 的
		 * {@code _run_stage} 里，直调只看原始异常。
		 */
		@Test
		void failedBuilderCancelsQueuedBuildersDirect() {
			FailFastModel model = new FailFastModel(RECOVERY_PLAN);
			RuntimeException error = assertThrows(RuntimeException.class,
					() -> NodeBuilderStage.runParallelNodeBuilders(difyInput(model, recoveryPlan(), 1)));
			assertEquals("permanent provider failure", error.getMessage());
			assertTrue(model.builderCalls.contains("node1"));
			assertFalse(model.builderCalls.contains("node3"));
		}

		/**
		 * {@code TestParallelNodeBuilder.test_builder_response_without_config_object_fails_closed}
		 * （test_runner.py:677-697）的直接移植：非对象的 config 先用掉一次纠正，再失败关闭。
		 */
		@Test
		void builderResponseWithoutConfigObjectFailsClosedDirect() {
			Map<String, String> configs = Map.of("node1", "{\"variables\": []}", "node2", "\"not an object\"");
			ScriptedModel model = new ScriptedModel(TWO_NODE_PLAN, configs);
			StageSchemaException error = assertThrows(StageSchemaException.class,
					() -> NodeBuilderStage.runParallelNodeBuilders(difyInput(model, Json.readMap(TWO_NODE_PLAN), 6)));
			assertTrue(error.getMessage().contains("'config'"));
			assertEquals(2, model.callsFor("node2"));
		}

		/**
		 * {@code TestBoundedFragmentRecovery.test_invalid_config_corrects_only_the_rejected_node}
		 * （test_runner.py:988-1010）的直接移植：4 种被拒形状各纠正一次，只多打被拒节点；纠正消息不回显被拒原文
		 * （图与 data 的断言属装配层，任务 7 端到端补全）。
		 */
		@ParameterizedTest
		@ValueSource(strings = { "{}", "{\"config\": []}", "{\"config\": \"private-rejected-value\"}",
				"{\"config\": null}" })
		void invalidConfigCorrectsOnlyTheRejectedNodeDirect(String rejected) {
			ScriptedModel model = new ScriptedModel(RECOVERY_PLAN, RECOVERY_CONFIGS, null, 3);
			model.responsesByNode.put("node2", List.of(rejected, "{\"config\":" + RECOVERY_CONFIGS.get("node2") + "}"));
			Map<String, Map<String, Object>> configs = NodeBuilderStage
				.runParallelNodeBuilders(difyInput(model, recoveryPlan(), 6));
			assertEquals(Json.readMap(RECOVERY_CONFIGS.get("node2")), configs.get("node2"));
			assertEquals(2, model.callsFor("node2"));
			assertEquals(1, model.callsFor("node1"));
			assertEquals(1, model.callsFor("node3"));
			assertFalse(lastMessageContent(model, "node2", 1).contains("private-rejected-value"));
		}

		/**
		 * {@code TestBoundedFragmentRecovery.test_invalid_config_exhaustion_returns_schema_error_and_empty_graph}
		 * （test_runner.py:1012-1032）的直接移植：纠正预算用尽抛 schema 错误（阶段名在 detail 里；空图是上层的
		 * 信封行为，直调只看异常），被拒原文不出现在错误里。
		 */
		@ParameterizedTest
		@ValueSource(strings = { "{}", "{\"config\": []}", "{\"config\": \"private-rejected-value\"}" })
		void invalidConfigExhaustionReturnsSchemaErrorDirect(String rejected) {
			ScriptedModel model = new ScriptedModel(RECOVERY_PLAN, RECOVERY_CONFIGS, null, 3);
			model.responsesByNode.put("node2", List.of(rejected));
			StageSchemaException error = assertThrows(StageSchemaException.class, () -> NodeBuilderStage
				.runParallelNodeBuilders(difyInput(model, recoveryPlan(), 6)));
			assertTrue(error.getMessage().contains("Builder node2"));
			assertFalse(error.getMessage().contains("private-rejected-value"));
			assertEquals(2, model.callsFor("node2"));
			assertEquals(1, model.callsFor("node1"));
			assertEquals(1, model.callsFor("node3"));
		}

		/**
		 * {@code TestBoundedFragmentRecovery.test_json_and_config_failures_share_two_attempts}
		 * （test_runner.py:1034-1048）的直接移植：JSON 失败与 config 失败共用 2 次尝试，错误码由<b>最后</b>一次
		 * 拒绝决定。
		 */
		@ParameterizedTest
		@MethodSource("jsonAndConfigFailures")
		void jsonAndConfigFailuresShareTwoAttemptsDirect(List<String> responses,
				Class<? extends RuntimeException> errorType) {
			ScriptedModel model = new ScriptedModel(RECOVERY_PLAN, RECOVERY_CONFIGS, null, 3);
			model.responsesByNode.put("node2", responses);
			assertThrows(errorType, () -> NodeBuilderStage.runParallelNodeBuilders(difyInput(model, recoveryPlan(), 6)));
			assertEquals(2, model.callsFor("node2"));
			assertEquals(1, model.callsFor("node1"));
			assertEquals(1, model.callsFor("node3"));
		}

		static Stream<Arguments> jsonAndConfigFailures() {
			return Stream.of(Arguments.of(List.of("[]", "{}"), StageSchemaException.class),
					Arguments.of(List.of("{}", "[]"), StageJsonException.class),
					Arguments.of(List.of("[]", "[]"), StageJsonException.class));
		}

		/**
		 * {@code TestBoundedFragmentRecovery.test_rejection_feedback_enables_correction_at_the_model_boundary}
		 * （test_runner.py:1057-1098）的 Builder 端直接移植：第二次尝试的纠正消息必须带被拒的 stage、code 与
		 * detail（按 shape 判别），且不回显被拒原文；Planner 端的两行归任务 7。
		 */
		@ParameterizedTest
		@MethodSource("rejectionFeedback")
		void rejectionFeedbackEnablesCorrectionAtTheModelBoundaryDirect(String rejected, String shape, String code) {
			ScriptedModel base = new ScriptedModel(RECOVERY_PLAN, RECOVERY_CONFIGS, null, 0);
			FeedbackModel model = new FeedbackModel(base, rejected, "Builder node2", shape, code);
			Map<String, Map<String, Object>> configs = NodeBuilderStage
				.runParallelNodeBuilders(difyInput(model, recoveryPlan(), 6));
			assertEquals(Json.readMap(RECOVERY_CONFIGS.get("node2")), configs.get("node2"));
			assertEquals(2, model.attempts());
			assertEquals(1, base.callsFor("node1"));
			assertEquals(1, base.callsFor("node3"));
		}

		static Stream<Arguments> rejectionFeedback() {
			// 与上游一致的 Builder node2 四行：stage 固定 "Builder node2"
			return Stream.of(Arguments.of("[]", "list", "INVALID_JSON"),
					Arguments.of("\"private-rejected-value\"", "str", "INVALID_JSON"),
					Arguments.of("{\"config\": []}", "list", "INVALID_SCHEMA"),
					Arguments.of("{}", null, "INVALID_SCHEMA"));
		}

		/**
		 * {@code TestBoundedFragmentRecovery.test_parser_exception_response_text_is_not_echoed_or_logged}
		 * （test_runner.py:1100-1130）的直接移植。Java 侧的解析器不抛异常、只回非对象 JSON
		 * （{@code ResponseParser} 先剥信封再交给修复器），所以这里用不可修复的响应文本走同一条拒绝通路，
		 * 断言保留原意：响应原文不进纠正消息、不进抛出的错误，两种结局（恢复 / 用尽）都只花 2 次调用。
		 */
		@ParameterizedTest
		@ValueSource(booleans = { false, true })
		void parserRejectionResponseTextIsNeverEchoedDirect(boolean recover) {
			ScriptedModel model = new ScriptedModel(RECOVERY_PLAN, RECOVERY_CONFIGS, null, 3);
			List<String> responses = new ArrayList<>(List.of("parser-rejection-trigger"));
			if (recover) {
				responses.add("{\"config\":" + RECOVERY_CONFIGS.get("node2") + "}");
			}
			model.responsesByNode.put("node2", responses);
			if (recover) {
				Map<String, Map<String, Object>> configs = NodeBuilderStage
					.runParallelNodeBuilders(difyInput(model, recoveryPlan(), 6));
				assertEquals(Json.readMap(RECOVERY_CONFIGS.get("node2")), configs.get("node2"));
			}
			else {
				RuntimeException error = assertThrows(RuntimeException.class, () -> NodeBuilderStage
					.runParallelNodeBuilders(difyInput(model, recoveryPlan(), 6)));
				assertFalse(error.getMessage().contains("parser-rejection-trigger"));
			}
			assertEquals(2, model.callsFor("node2"));
			assertFalse(lastMessageContent(model, "node2", 1).contains("parser-rejection-trigger"));
		}

		/**
		 * {@code TestReasoningEnvelopeParsing.test_unclosed_reasoning_envelope_does_not_extract_reasoning_json}
		 * （test_runner.py:1253-1272）的 Builder 端直接移植：未闭合信封不是回答，不得被修成可用对象；
		 * Builder 端只看 {@code "Builder end"} 阶段与 2 次调用（Planner 端与图断言归任务 7）。
		 */
		@Test
		void unclosedReasoningEnvelopeDoesNotExtractReasoningJsonDirect() {
			EnvelopeModel model = new EnvelopeModel("<think><!--dify-deepseek-reasoning-->", null);
			StageJsonException error = assertThrows(StageJsonException.class,
					() -> NodeBuilderStage.runParallelNodeBuilders(difyInput(model, envelopePlan(), 6)));
			assertTrue(error.getMessage().contains("Builder end"));
			assertEquals(2, model.callsFor("end"));
		}

		/**
		 * {@code TestReasoningEnvelopeParsing.test_genuine_answer_array_keeps_two_attempt_correction_budget}
		 * （test_runner.py:1274-1295）的 Builder 端直接移植：真回答是 JSON 数组时照用 2 次纠正预算——
		 * 第二次给对就恢复，第二次还是数组就报 INVALID_JSON。
		 */
		@ParameterizedTest
		@ValueSource(booleans = { false, true })
		void genuineAnswerArrayKeepsTwoAttemptCorrectionBudgetDirect(boolean recover) {
			String validAnswer = "{\"config\":" + ENVELOPE_CONFIGS.get("end") + "}";
			List<String> answers = new ArrayList<>(List.of("[" + validAnswer + "]"));
			if (recover) {
				answers.add(validAnswer);
			}
			EnvelopeModel model = new EnvelopeModel(ENVELOPE_PREFIX, answers);
			if (recover) {
				Map<String, Map<String, Object>> configs = NodeBuilderStage
					.runParallelNodeBuilders(difyInput(model, envelopePlan(), 6));
				assertEquals(Json.readMap(ENVELOPE_CONFIGS.get("end")), configs.get("end"));
			}
			else {
				StageJsonException error = assertThrows(StageJsonException.class, () -> NodeBuilderStage
					.runParallelNodeBuilders(difyInput(model, envelopePlan(), 6)));
				assertTrue(error.getMessage().contains("Builder end"));
			}
			assertEquals(2, model.callsFor("end"));
		}

		/**
		 * 上游 {@code _FailFastModel}（test_runner.py:646-664）：node1 立即永久失败，node2 占住 worker
		 * 300 毫秒，node3 靠排队暴露取消行为。
		 */
		private static final class FailFastModel implements LlmClient {

			private final String plannerJson;

			final List<String> builderCalls = new ArrayList<>();

			private FailFastModel(String plannerJson) {
				this.plannerJson = plannerJson;
			}

			@Override
			public String model() {
				return "fail-fast";
			}

			@Override
			public LlmResponse chat(List<Message> messages, Map<String, Object> params) {
				if (messages.get(0).content().toLowerCase(Locale.ROOT).contains("workflow planner")) {
					return new LlmResponse(plannerJson, 0, 0);
				}
				String prompt = messages.stream().map(Message::content).collect(Collectors.joining("\n"));
				String nodeId = Stream.of("node1", "node2", "node3")
					.filter(id -> prompt.contains("id=" + id + ", type="))
					.findFirst()
					.orElseThrow();
				builderCalls.add(nodeId);
				if (nodeId.equals("node1")) {
					throw new IllegalStateException("permanent provider failure");
				}
				try {
					Thread.sleep(300);
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new IllegalStateException(e);
				}
				return new LlmResponse("{\"config\": {}}", 0, 0);
			}

		}

		/**
		 * 上游 {@code _FeedbackDrivenModel}（test_runner.py:1063-1094）：第一次回被拒文本，第二次只有当
		 * 纠正消息带对了 stage / code / detail 才交出正确回答。
		 */
		private static final class FeedbackModel implements LlmClient {

			private final ScriptedModel base;

			private final String rejected;

			private final String stage;

			private final String shape;

			private final String code;

			private final AtomicInteger attempts = new AtomicInteger();

			private FeedbackModel(ScriptedModel base, String rejected, String stage, String shape, String code) {
				this.base = base;
				this.rejected = rejected;
				this.stage = stage;
				this.shape = shape;
				this.code = code;
			}

			int attempts() {
				return attempts.get();
			}

			@Override
			public String model() {
				return "feedback";
			}

			@Override
			public LlmResponse chat(List<Message> messages, Map<String, Object> params) {
				boolean isPlanner = messages.get(0).content().toLowerCase(Locale.ROOT).contains("workflow planner");
				String prompt = messages.stream().map(Message::content).collect(Collectors.joining("\n"));
				boolean isTarget = !isPlanner && prompt.contains("id=node2, type=");
				if (isTarget) {
					attempts.incrementAndGet();
					if (attempts.get() == 1) {
						return new LlmResponse(rejected, 0, 0);
					}
					Map<String, Object> feedback;
					try {
						feedback = Json.readMap(messages.get(messages.size() - 1).content());
					}
					catch (RuntimeException e) {
						return new LlmResponse(rejected, 0, 0);
					}
					// 这个模型需要被拒的 stage 与 shape 才能选择纠正；泛泛的对象指令做不到（上游注释同义）
					if (!stage.equals(feedback.get("stage")) || !code.equals(feedback.get("code"))) {
						return new LlmResponse(rejected, 0, 0);
					}
					String detail = String.valueOf(feedback.get("detail"));
					if (shape != null && !detail.endsWith(shape)) {
						return new LlmResponse(rejected, 0, 0);
					}
					if ("INVALID_SCHEMA".equals(code) && !detail.contains("config")) {
						return new LlmResponse(rejected, 0, 0);
					}
					if (messages.get(messages.size() - 1).content().contains("private-rejected-value")) {
						throw new AssertionError("the corrective message echoed the rejected response text");
					}
				}
				return base.chat(messages, params);
			}

		}

		/**
		 * 上游 {@code _ReasoningEnvelopeModel}（test_runner.py:1132-1164）的 Builder 端：end 节点的回答被
		 * 提供方推理信封包住（信封里的合成 config 不得混进回答对象）。
		 */
		private static final class EnvelopeModel extends ScriptedModel {

			private final String prefix;

			private final List<String> answers;

			private EnvelopeModel(String prefix, List<String> answers) {
				super(ENVELOPE_PLAN, ENVELOPE_CONFIGS, null, 0);
				this.prefix = prefix;
				this.answers = answers;
			}

			@Override
			public LlmResponse chat(List<Message> messages, Map<String, Object> params) {
				LlmResponse result = super.chat(messages, params);
				String prompt = messages.stream().map(Message::content).collect(Collectors.joining("\n"));
				boolean isPlanner = messages.get(0).content().toLowerCase(Locale.ROOT).contains("workflow planner");
				boolean isTarget = !isPlanner && prompt.contains("id=end, type=end");
				if (!isTarget) {
					return result;
				}
				String answer = result.text();
				if (answers != null) {
					answer = answers.get(Math.min(callsFor("end") - 1, answers.size() - 1));
				}
				return new LlmResponse(prefix + answer, 0, 0);
			}

		}

	}

	@Nested
	class Admin {

		/** 计划给的钉子：提示词只圈定目标节点——system 只带该类型速查，user 的段落按版式拼接。 */
		@Test
		void builderPromptIsScopedToTheTargetNode() {
			NodeBuilderStage.BuilderInput in = builderInput(Json.readMap(ADMIN_PLAN), null);
			List<LlmClient.Message> messages = NodeBuilderStage.nodeBuilderMessages(in,
					PlanParsing.planNodes(Json.readMap(ADMIN_PLAN)).get(1)); // LLM
			assertEquals("system", messages.get(0).role());
			assertTrue(messages.get(0).content().contains("- LLM:"));
			assertFalse(messages.get(0).content().contains("- End:"));
			assertEquals("user", messages.get(1).role());
			String user = messages.get(1).content();
			assertTrue(user.contains("id=node2, type=LLM"));
			assertTrue(user.contains("# Selected model"));
			assertTrue(user.contains("GLM-5.3-Flash"));
			assertTrue(user.contains("# App mode") && user.contains("sys.query"));
			assertTrue(user.contains("\"start_inputs\":[{\"variable\":\"city\"")); // 来自计划 JSON
			assertTrue(user.trim().endsWith("Return {\"config\": {...}} for target node node2 now."));
			// End 节点不带模型段
			assertFalse(NodeBuilderStage.nodeBuilderMessages(in, PlanParsing.planNodes(Json.readMap(ADMIN_PLAN)).get(2))
				.get(1)
				.content()
				.contains("# Selected model"));
		}

		/** 计划给的钉子：config 契约拒绝包装键与未知键；结构合法的空 config 放行（内容留给发布校验镜像）。 */
		@Test
		void configContractRejectsWrappersAndUnknownKeys() {
			// 结构合法；内容留给发布校验镜像
			assertDoesNotThrow(() -> NodeBuilderStage.validateConfig(Json.readMap("{\"config\":{}}"), "LLM", ADMIN));
			assertThrows(StageSchemaException.class,
					() -> NodeBuilderStage.validateConfig(Json.readMap("{}"), "LLM", ADMIN));
			assertThrows(StageSchemaException.class,
					() -> NodeBuilderStage.validateConfig(Json.readMap("{\"config\":[]}"), "LLM", ADMIN));
			assertThrows(StageSchemaException.class, () -> NodeBuilderStage
				.validateConfig(Json.readMap("{\"config\":{\"config\":{}}}"), "LLM", ADMIN));
			// 未知键
			assertThrows(StageSchemaException.class, () -> NodeBuilderStage
				.validateConfig(Json.readMap("{\"config\":{\"node_param\":{\"prompt_template\":[]}}}"), "LLM", ADMIN));
			// 容器的 block 由运行器装配
			assertThrows(StageSchemaException.class, () -> NodeBuilderStage
				.validateConfig(Json.readMap("{\"config\":{\"node_param\":{\"block\":{}}}}"), "Iterator", ADMIN));
			assertDoesNotThrow(() -> NodeBuilderStage.validateConfig(
					Json.readMap("{\"config\":{\"input_params\":[],\"output_params\":[],\"node_param\":{\"sys_prompt_content\":\"s\"}}}"),
					"LLM", ADMIN));
		}

	}

}
