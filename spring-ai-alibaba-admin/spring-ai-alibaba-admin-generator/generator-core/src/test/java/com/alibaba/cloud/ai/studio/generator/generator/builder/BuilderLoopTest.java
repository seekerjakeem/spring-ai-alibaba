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
package com.alibaba.cloud.ai.studio.generator.generator.builder;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.alibaba.cloud.ai.studio.generator.generator.AdminFixtures;
import com.alibaba.cloud.ai.studio.generator.generator.ErrorCode;
import com.alibaba.cloud.ai.studio.generator.generator.GenerateError;
import com.alibaba.cloud.ai.studio.generator.generator.GenerateResult;
import com.alibaba.cloud.ai.studio.generator.generator.GenerationRequest;
import com.alibaba.cloud.ai.studio.generator.generator.Graphs;
import com.alibaba.cloud.ai.studio.generator.generator.ModelSelection;
import com.alibaba.cloud.ai.studio.generator.generator.ScriptedModel;
import com.alibaba.cloud.ai.studio.generator.llm.PermanentLlmException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BuilderLoop}：Dify Builder 外层重试循环的移植——成功即停、纠正指令带全部结构化错误、
 * MODEL_ERROR 也重试、三次用尽返回最后一次结果。
 */
class BuilderLoopTest {

	/** Script 夹具的指令。 */
	private static final String SCRIPT_INSTRUCTION = "Write a poem about a city.";

	/** Script 的坏配置：{@code output_params} 为空——End 引用的 {@code Script_080o.result} 因此未声明（UNRESOLVED_REFERENCE）。 */
	private static final String BAD_SCRIPT_CONFIG = "{\"input_params\":[{\"key\":\"text\",\"value_from\":\"refer\","
			+ "\"value\":\"${Start_115t.city}\",\"type\":\"String\"}],\"output_params\":[],"
			+ "\"node_param\":{\"script_content\":\"return text;\"}}";

	@Test
	void aCleanFirstAttemptRunsOnce() {
		ScriptedModel model = new ScriptedModel(AdminFixtures.PLAN, AdminFixtures.CONFIGS);
		BuilderLoop.BuilderLoopResult loop = BuilderLoop.run(AdminFixtures.request(model, List.of()));
		assertTrue(loop.succeeded());
		assertEquals(1, loop.attempts().size());
		assertEquals(1, model.plannerCalls);
	}

	@Test
	void secondAttemptCarriesEveryStructuredError() {
		// 第一次：End 引用了 Script 没有声明的输出 → UNRESOLVED_REFERENCE；第二次：正常
		ScriptedModel model = new ScriptedModel(AdminFixtures.SCRIPT_PLAN, AdminFixtures.SCRIPT_CONFIGS);
		model.responsesByNode = Map.of("node2", List.of(BAD_SCRIPT_CONFIG, AdminFixtures.SCRIPT_CONFIGS.get("node2")));
		BuilderLoop.BuilderLoopResult loop = BuilderLoop.run(
				AdminFixtures.request(model, List.of(), SCRIPT_INSTRUCTION, AdminFixtures.SELECTION));
		assertTrue(loop.succeeded());
		assertEquals(2, loop.attempts().size());
		assertEquals(2, model.plannerCalls);
		GenerateError first = loop.attempts().get(0).errors().get(0);
		assertEquals(ErrorCode.UNRESOLVED_REFERENCE, first.code());
		String secondInstruction = model.plannerMessages.get(1).content(); // 第二次的 Planner user 提示
		assertTrue(secondInstruction.startsWith("# User instruction\n\nYour previous attempt was rejected:\n"
				+ "- UNRESOLVED_REFERENCE: Reference ${Script_080o.result} not declared on node 'Script_080o' (node 'Script_080o')"),
				secondInstruction);
		// 计划文档漏掉、简报补上的：UNRESOLVED_REFERENCE 触发专段指引，词表是 admin 的（Script / ParameterExtractor /
		// LLM / output），不是 Dify 的（code / parameter-extractor / llm / text）
		assertTrue(secondInstruction.contains("For every UNRESOLVED_REFERENCE error above"), secondInstruction);
		assertTrue(secondInstruction.contains("'Script' node's 'output_params' entries"), secondInstruction);
		assertTrue(secondInstruction.contains("an 'LLM' node's 'output_params'"), secondInstruction);
		assertFalse(secondInstruction.contains("'code' node"), secondInstruction);
		assertTrue(secondInstruction
			.contains("Regenerate the COMPLETE graph. " + BuilderLoop.WORKFLOW_TOPOLOGY_DIRECTIVE));
		// 原指令原样附在末尾，后跟 Planner 模板自己的收尾行
		assertTrue(secondInstruction.contains("\n\n" + SCRIPT_INSTRUCTION + "\n\nReturn the JSON plan now."),
				secondInstruction);
	}

	@Test
	void givesUpAfterThreeAttemptsAndReturnsTheLastErrors() {
		ScriptedModel model = new ScriptedModel(AdminFixtures.SCRIPT_PLAN, AdminFixtures.SCRIPT_CONFIGS);
		// responsesByNode 对每一轮都生效：三次全回坏响应是故意的（上游同款夹具语义）
		model.responsesByNode = Map.of("node2", List.of(BAD_SCRIPT_CONFIG));
		BuilderLoop.BuilderLoopResult loop = BuilderLoop.run(
				AdminFixtures.request(model, List.of(), SCRIPT_INSTRUCTION, AdminFixtures.SELECTION));
		assertFalse(loop.succeeded());
		assertEquals(3, loop.attempts().size());
		assertEquals(3, model.plannerCalls);
		assertEquals(List.of(ErrorCode.UNRESOLVED_REFERENCE), codes(loop.result().errors()));
	}

	@Test
	void generatorModelDrivesTheCallsWhileNodesKeepTheSelectedModel() {
		// 夹具的 model() 是驱动生成的模型名；selectedModel 是另一个模型（写进节点），两者不混
		ScriptedModel model = new ScriptedModel(AdminFixtures.PLAN, AdminFixtures.CONFIGS);
		model.modelName = "generator-model";
		GenerationRequest req = AdminFixtures.request(model, List.of(), "推荐一个城市的景点",
				new ModelSelection("p", "selected-model", "chat"));
		GenerateResult result = BuilderLoop.run(req).result();
		assertTrue(result.errors().isEmpty(), result.errors().toString());
		// 终局配置是 admin 的序列化形状：身份在顶层、语义在 config（不是内部形状的 data）
		Map<?, ?> serialized = Graphs.node(result.config(), "LLM_080o");
		Map<?, ?> config = (Map<?, ?>) serialized.get("config");
		Map<?, ?> nodeParam = (Map<?, ?>) config.get("node_param");
		assertEquals("selected-model", ((Map<?, ?>) nodeParam.get("model_config")).get("model_id"));
		String builderPrompt = model.messagesByNode.get("node2").get(0).get(1).content();
		assertTrue(builderPrompt.contains("selected-model"), builderPrompt); // Builder 的 "Selected model" 段
		// 驱动生成的模型是夹具本身（由 modelName 给出）；选定模型只出现在节点的 model_config 与提示词里
		assertEquals("generator-model", model.model());
	}

	@Test
	void modelErrorsAreRetriedToo() {
		ScriptedModel model = new ScriptedModel(AdminFixtures.PLAN, AdminFixtures.CONFIGS);
		model.plannerFailures = List.of(new PermanentLlmException("boom")); // 第 1 次 Planner 调用直接失败
		BuilderLoop.BuilderLoopResult loop = BuilderLoop.run(AdminFixtures.request(model, List.of()));
		assertTrue(loop.succeeded());
		assertEquals(2, loop.attempts().size());
		assertEquals(ErrorCode.MODEL_ERROR, loop.attempts().get(0).errors().get(0).code());
		assertTrue(loop.attempts().get(0).errors().get(0).detail().startsWith("Failed to plan workflow: "),
				loop.attempts().get(0).errors().get(0).detail());
	}

	/**
	 * {@code terminalRetryInstruction} 的回退与指引触发：{@code errors} 空时用 {@code error} 字段；两者都空时用
	 * {@code "the generated graph had no nodes"}；只有含 {@code UNRESOLVED_REFERENCE} 才追加指引——按错误<b>码</b>
	 * 触发，别的码（如 MISSING_TERMINAL）不触发。
	 */
	@Test
	void retryInstructionFallsBackToErrorAndOnlyGuidesUnresolvedReference() {
		Map<String, Object> graph = Map.of("nodes", List.of(Map.of("id", "n1")));

		String fromError = BuilderLoop.terminalRetryInstruction("do it",
				new GenerateResult(graph, "", "", "", "the planner said no", List.of()));
		assertTrue(fromError.startsWith("Your previous attempt was rejected:\nthe planner said no\n\n"), fromError);
		assertFalse(fromError.contains("For every UNRESOLVED_REFERENCE error above"), fromError);
		assertTrue(fromError.endsWith("\n\ndo it"), fromError);

		String empty = BuilderLoop.terminalRetryInstruction("do it",
				new GenerateResult(graph, "", "", "", "", List.of()));
		assertTrue(empty.startsWith("Your previous attempt was rejected:\nthe generated graph had no nodes\n\n"),
				empty);
		assertFalse(empty.contains("For every UNRESOLVED_REFERENCE error above"), empty);

		String otherCode = BuilderLoop.terminalRetryInstruction("do it", new GenerateResult(graph, "", "", "", "x",
				List.of(GenerateError.of(ErrorCode.MISSING_TERMINAL, "no end"))));
		assertTrue(otherCode.startsWith("Your previous attempt was rejected:\n- MISSING_TERMINAL: no end\n\n"),
				otherCode);
		assertFalse(otherCode.contains("For every UNRESOLVED_REFERENCE error above"), otherCode);
	}

	/**
	 * 被拒判定的三个分支各自单独命中（{@code errors} 非空、{@code error} 非空、图里没有节点）——后两个在流水线的
	 * 正常路径上不可达（凡拒绝都带结构化 errors），是 build.py:1886 的防御性对等，只能直测。
	 */
	@Test
	void rejectedCoversItsThreeBranches() {
		Map<String, Object> nonEmptyGraph = new LinkedHashMap<>();
		nonEmptyGraph.put("nodes", List.of(Map.of("id", "n1")));
		Map<String, Object> emptyGraph = new LinkedHashMap<>();
		emptyGraph.put("nodes", List.of());

		assertTrue(BuilderLoop.rejected(new GenerateResult(emptyGraph, "", "", "", "",
				List.of(GenerateError.of(ErrorCode.UNRESOLVED_REFERENCE, "x")))));
		assertTrue(BuilderLoop.rejected(new GenerateResult(nonEmptyGraph, "", "", "", "something failed", List.of())));
		assertTrue(BuilderLoop.rejected(new GenerateResult(emptyGraph, "", "", "", "", List.of())));
		assertFalse(BuilderLoop.rejected(new GenerateResult(nonEmptyGraph, "", "", "", "", List.of())));
	}

	/**
	 * 边界守卫的两类错误是终态：不重试。空白指令包装进纠正指令后不再空白，重试会绕过守卫白调一轮模型
	 * （审查实测：第 1 次 EMPTY_INSTRUCTION、第 2 次成功；clamp + 终态判定是修复）。
	 */
	@Test
	void boundaryErrorsAreNotRetried() {
		ScriptedModel blank = new ScriptedModel(AdminFixtures.PLAN, AdminFixtures.CONFIGS);
		BuilderLoop.BuilderLoopResult blankLoop = BuilderLoop.run(
				AdminFixtures.request(blank, List.of(), "   ", AdminFixtures.SELECTION));
		assertFalse(blankLoop.succeeded());
		assertEquals(1, blankLoop.attempts().size());
		assertEquals(List.of(ErrorCode.EMPTY_INSTRUCTION), codes(blankLoop.result().errors()));
		assertEquals(0, blank.calls);

		ScriptedModel tooLong = new ScriptedModel(AdminFixtures.PLAN, AdminFixtures.CONFIGS);
		BuilderLoop.BuilderLoopResult longLoop = BuilderLoop.run(
				AdminFixtures.request(tooLong, List.of(), "x".repeat(10_001), AdminFixtures.SELECTION));
		assertFalse(longLoop.succeeded());
		assertEquals(1, longLoop.attempts().size());
		assertEquals(List.of(ErrorCode.INSTRUCTION_TOO_LONG), codes(longLoop.result().errors()));
		assertEquals(0, tooLong.calls);
	}

	/** 带预算的重载把 {@code maxAttempts} 钳到 {@code [1, 3]}：0→1、99→3，中间值原样。 */
	@Test
	void attemptBudgetIsClampedToOneThroughThree() {
		int[][] cases = { { 0, 1 }, { 1, 1 }, { 2, 2 }, { 3, 3 }, { 99, 3 } };
		for (int[] c : cases) {
			ScriptedModel model = new ScriptedModel(AdminFixtures.SCRIPT_PLAN, AdminFixtures.SCRIPT_CONFIGS);
			model.responsesByNode = Map.of("node2", List.of(BAD_SCRIPT_CONFIG));
			BuilderLoop.BuilderLoopResult loop = BuilderLoop.run(
					AdminFixtures.request(model, List.of(), SCRIPT_INSTRUCTION, AdminFixtures.SELECTION), c[0]);
			assertFalse(loop.succeeded(), "budget " + c[0]);
			assertEquals(c[1], loop.attempts().size(), "budget " + c[0]);
			assertEquals(c[1], model.plannerCalls, "budget " + c[0]);
		}
	}

	private static List<ErrorCode> codes(List<GenerateError> errors) {
		return errors.stream().map(GenerateError::code).toList();
	}

}
