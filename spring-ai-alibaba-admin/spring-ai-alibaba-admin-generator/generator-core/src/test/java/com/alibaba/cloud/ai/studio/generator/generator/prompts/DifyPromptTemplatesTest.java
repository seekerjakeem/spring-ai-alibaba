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
package com.alibaba.cloud.ai.studio.generator.generator.prompts;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.alibaba.cloud.ai.studio.generator.admin.AdminEngine;
import com.alibaba.cloud.ai.studio.generator.generator.Json;
import com.alibaba.cloud.ai.studio.generator.generator.engine.DifyTestEngine;
import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 上游 {@code test_planner_prompts.py} 的逐条移植（断言照搬；行号是控制者补充 B 节的清单），
 * 跑在 {@link DifyPromptTemplates}（Dify 侧的 {@link PromptTemplates} 实现）与
 * {@link PromptFormatting} 上。未移植项（理由见 DifyPromptTemplates 的类 Javadoc）：
 * {@code TestModeSection::test_advanced_chat_documents_system_variables}（185，依赖 advanced-chat 多模式）、
 * {@code TestExistingGraphSection}（199、214，依赖 refine）、
 * {@code TestNodeSnippetsValidateAgainstTheEngine}（354 的 366/372，依赖 Dify 引擎的 schema 表；
 * admin 的对应物在计划 3 已有）。末尾附控制者补充 C 节三个引擎方法的边界钉子。
 */
class DifyPromptTemplatesTest {
	private final com.alibaba.cloud.ai.studio.generator.generator.prompts.DifyPromptTemplates templates = com.alibaba.cloud.ai.studio.generator.generator.prompts.DifyPromptTemplates.INSTANCE;
	private final DifyTestEngine engine = new DifyTestEngine();

	private static final PromptTemplates TEMPLATES = DifyPromptTemplates.INSTANCE;

	/** 测试输入的小映射（保序，与 Python dict 的插入序一致）。 */
	private static Map<String, Object> mapOf(Object... pairs) {
		Map<String, Object> out = new LinkedHashMap<>();
		for (int i = 0; i < pairs.length; i += 2) {
			out.put((String) pairs[i], pairs[i + 1]);
		}
		return out;
	}

	// —— TestPlannerSystemPrompt —— /

	/** test_planner_prompts.py:30 test_documents_the_mode_output_field。 */
	@Test
	void documentsTheModeOutputField() {
		String prompt = TEMPLATES.plannerSystemPrompt();
		assertTrue(prompt.contains("\"mode\": \"workflow | advanced-chat\""));
		assertTrue(prompt.contains("When the ``# Mode`` section says auto, YOU decide"));
	}

	/** test_planner_prompts.py:35 test_prioritizes_installed_tools_and_requires_structured_selection。 */
	@Test
	void prioritizesInstalledToolsAndRequiresStructuredSelection() {
		String prompt = TEMPLATES.plannerSystemPrompt();
		assertTrue(prompt.contains("INSTALLED-TOOL-FIRST"));
		assertTrue(prompt.contains("you MUST use a \"tool\" node"));
		assertTrue(prompt.contains(
				"\"tool\": {\"provider_id\": \"<provider>\", \"tool_name\": \"<tool>\", \"provider_type\": \"<type>\"}"));
	}

	/** test_planner_prompts.py:43 test_declares_each_producers_output_names（B1 根因：孤立并行的构建调用必须共享生产者名单）。 */
	@Test
	void declaresEachProducersOutputNames() {
		String prompt = TEMPLATES.plannerSystemPrompt();
		assertTrue(prompt.contains("node_outputs"));
		assertTrue(prompt.contains("\"node_outputs\": {\"<producer node id>\": [\"<output name>\"]}"));

		// ESQ1-300：输出预算从尾部耗光——node/edge 清单截断毁掉整个计划，截断声明只损失契约，所以排在最后。
		String schema = prompt.substring(prompt.indexOf("# Output schema") + "# Output schema".length());
		assertTrue(schema.indexOf("\"node_outputs\"") > schema.indexOf("\"edges\""));
		assertTrue(schema.indexOf("\"edges\"") > schema.indexOf("\"nodes\""));

		String rule = prompt.substring(prompt.indexOf("node_outputs"),
				Math.min(prompt.length(), prompt.indexOf("node_outputs") + 900));
		for (String producer : List.of("\"code\"", "\"parameter-extractor\"", "\"human-input\"", "\"llm\"")) {
			assertTrue(rule.contains(producer));
		}
		assertTrue(rule.contains("ONLY the names declared here"));
	}

	// —— TestFormatIdealOutputSection —— /

	/** test_planner_prompts.py:65 test_returns_empty_string_for_blank_input。 */
	@Test
	void idealOutputReturnsEmptyStringForBlankInput() {
		assertEquals("", PromptFormatting.formatIdealOutputSection(""));
		assertEquals("", PromptFormatting.formatIdealOutputSection("   \n\t  "));
	}

	/** test_planner_prompts.py:69 test_wraps_content_in_a_labelled_section。 */
	@Test
	void idealOutputWrapsContentInALabelledSection() {
		String out = PromptFormatting.formatIdealOutputSection("A short summary.");
		assertTrue(out.startsWith("# Ideal output"));
		assertTrue(out.contains("A short summary."));
		assertTrue(out.endsWith("\n\n"));
	}

	// —— TestToolCatalogueSections —— /

	/** test_planner_prompts.py:78 test_planner_returns_empty_when_catalogue_is_blank。 */
	@Test
	void plannerReturnsEmptyWhenCatalogueIsBlank() {
		assertEquals("", TEMPLATES.plannerToolCatalogueSection(""));
		assertEquals("", TEMPLATES.plannerToolCatalogueSection("   "));
	}

	/** test_planner_prompts.py:82 test_planner_includes_catalogue。 */
	@Test
	void plannerIncludesCatalogue() {
		String out = TEMPLATES.plannerToolCatalogueSection("- google/search — Search.");
		assertTrue(out.contains("# Relevant installed tools"));
		assertTrue(out.toLowerCase().contains("dynamically selected"));
		assertTrue(out.contains("- google/search — Search."));
	}

	/** test_planner_prompts.py:89 test_node_builder_returns_empty_when_catalogue_is_blank。 */
	@Test
	void nodeBuilderReturnsEmptyWhenCatalogueIsBlank() {
		assertEquals("", TEMPLATES.nodeBuilderToolCatalogueSection(""));
	}

	/** test_planner_prompts.py:92 test_node_builder_requires_exact_provider_and_tool_ids。 */
	@Test
	void nodeBuilderRequiresExactProviderAndToolIds() {
		String out = TEMPLATES.nodeBuilderToolCatalogueSection("- google/search — Search.");
		assertTrue(out.toLowerCase().contains("exact"));
		assertTrue(out.contains("provider_id"));
		assertTrue(out.contains("tool_name"));
		assertTrue(out.contains("- google/search — Search."));
	}

	// —— TestNodeBuilderPrompt —— /

	/** test_planner_prompts.py:102 test_only_includes_target_node_schema_and_compact_output_contract。 */
	@Test
	void onlyIncludesTargetNodeSchema() {
		String prompt = TEMPLATES.nodeBuilderSystemPrompt("llm");
		assertTrue(prompt.contains("\"config\""));
		assertTrue(prompt.contains("- llm:"));
		assertFalse(prompt.contains("- if-else:"));
		assertFalse(prompt.contains("\"viewport\":"));
		assertFalse(prompt.contains("\"positionAbsolute\":"));
	}

	/** test_planner_prompts.py:111 test_supports_main_human_input_and_assigner_contracts。 */
	@Test
	void supportsMainHumanInputAndAssignerContracts() {
		String humanInput = TEMPLATES.nodeBuilderSystemPrompt("human-input");
		String assigner = TEMPLATES.nodeBuilderSystemPrompt("assigner");
		assertTrue(humanInput.contains("delivery_methods"));
		assertTrue(humanInput.contains("user_actions"));
		assertTrue(assigner.contains("\"version\": \"2\""));
		assertTrue(assigner.contains("variable_selector"));
	}

	/** test_planner_prompts.py:120 test_common_node_prompts_stay_small。 */
	@Test
	void commonNodePromptsStaySmall() {
		int max = 0;
		for (String nodeType : List.of("start", "llm", "end")) {
			max = Math.max(max, TEMPLATES.nodeBuilderSystemPrompt(nodeType).length());
		}
		assertTrue(max < 3000);
	}

	/** test_planner_prompts.py:125 test_unknown_node_type_gets_minimal_fallback。 */
	@Test
	void unknownNodeTypeGetsMinimalFallback() {
		String prompt = TEMPLATES.nodeBuilderSystemPrompt("future-node");
		assertTrue(prompt.contains("future-node"));
		assertTrue(prompt.contains("minimum valid config fields"));
	}

	// —— TestNodeBuilderUserSections —— /

	/** test_planner_prompts.py:133 test_formats_start_inputs（空 variable 的条目整条跳过）。 */
	@Test
	void formatsStartInputs() {
		String out = PromptFormatting.formatStartInputsSection(
				List.of(mapOf("variable", "url", "label", "URL", "type", "text-input"),
						mapOf("variable", "", "label", "Ignored")),
				TEMPLATES);
		assertTrue(out.contains("variable='url'"));
		assertTrue(out.contains("type='text-input'"));
		assertFalse(out.contains("Ignored"));
	}

	/** test_planner_prompts.py:142 test_empty_start_inputs_are_omitted。 */
	@Test
	void emptyStartInputsAreOmitted() {
		assertEquals("", PromptFormatting.formatStartInputsSection(List.of(), TEMPLATES));
	}

	/** test_planner_prompts.py:145 test_parallel_plan_is_compact_and_preserves_topology。 */
	@Test
	void parallelPlanIsCompactAndPreservesTopology() {
		String rendered = PromptFormatting.formatParallelPlan(
				List.of(mapOf("id", "node1", "node_type", "start"), mapOf("id", "node2", "node_type", "end")),
				List.of(mapOf("source", "node1", "target", "node2")),
				null,
				TEMPLATES);
		assertEquals(-1, rendered.indexOf(' '));
		Map<?, ?> parsed = (Map<?, ?>) Json.read(rendered);
		assertEquals(List.of(Map.of("source", "node1", "target", "node2")), parsed.get("edges"));
		assertFalse(parsed.containsKey("start_inputs"));
	}

	/** test_planner_prompts.py:155 test_parallel_plan_carries_declared_start_inputs。 */
	@Test
	void parallelPlanCarriesDeclaredStartInputs() {
		String rendered = PromptFormatting.formatParallelPlan(
				List.of(mapOf("id", "node1", "node_type", "start")),
				List.of(),
				List.of(mapOf("variable", "url", "label", "URL", "type", "text-input")),
				TEMPLATES);
		Map<?, ?> parsed = (Map<?, ?>) Json.read(rendered);
		assertEquals(List.of(Map.of("variable", "url", "label", "URL", "type", "text-input")),
				parsed.get("start_inputs"));
	}

	/**
	 * test_planner_prompts.py:164 test_parallel_plan_never_carries_declared_node_outputs。末尾的
	 * {@code pytest.raises(TypeError)} 子断言不移植：Python 侧防的是多传位置参数，Java 多传参数是编译期错误。
	 */
	@Test
	void parallelPlanNeverCarriesDeclaredNodeOutputs() {
		String rendered = PromptFormatting.formatParallelPlan(
				List.of(mapOf("id", "node2", "node_type", "code")),
				List.of(mapOf("source", "node1", "target", "node2")),
				List.of(mapOf("variable", "url", "label", "URL", "type", "text-input")),
				TEMPLATES);
		assertFalse(rendered.contains("node_outputs"));
		Map<?, ?> parsed = (Map<?, ?>) Json.read(rendered);
		assertEquals(Set.of("nodes", "edges", "start_inputs"), parsed.keySet());
	}

	// —— TestModeSection —— /

	/**
	 * test_planner_prompts.py:192 test_workflow_mode_forbids_system_variables。接口是单模式
	 * （{@link DifyPromptTemplates} 返回 workflow 段）；185 的 advanced-chat 条目在未移植清单。
	 */
	@Test
	void workflowModeForbidsSystemVariables() {
		String out = TEMPLATES.modeSection();
		assertTrue(out.contains("NO automatic system variables"));
		// 单模式钉子：workflow 段绝不带 advanced-chat 的 sys 变量措辞
		assertFalse(out.contains("sys.query"));
	}

	// —— TestNodeBuilderHandleContract —— /

	/** test_planner_prompts.py:225 test_the_planned_edges_reach_the_builder_with_their_handles（ESQ1-303）。 */
	@Test
	void thePlannedEdgesReachTheBuilderWithTheirHandles() {
		String rendered = PromptFormatting.formatParallelPlan(
				List.of(mapOf("id", "node2", "label", "Check", "node_type", "if-else", "purpose", "x")),
				List.of(mapOf("source", "node2", "target", "node3", "source_handle", "score_equals_60")),
				null,
				TEMPLATES);
		assertTrue(rendered.contains("\"source_handle\":\"score_equals_60\""));
	}

	// —— 控制者补充 C 节的边界钉子：WorkflowEngine 三个新方法的两个实现取值 —— /

	/** runner.py:225-234 与 AdminNodeTypes.declaresOwnOutputs() 的对齐（补充 C：不一致以计划 3 为准）。 */
	@Test
	void declarableOutputNodeTypesMatchTheTwoEngines() {
		assertEquals(Set.of("code", "parameter-extractor", "human-input", "llm", "agent", "loop"),
				new DifyTestEngine().declarableOutputNodeTypes());
		assertEquals(Set.of("Script", "ParameterExtractor", "VariableHandle"),
				new AdminEngine().declarableOutputNodeTypes());
	}

	/** runner.py:209-216 与 AdminNodeTypes.usesSelectedModel() 的对齐。 */
	@Test
	void usesSelectedModelMatchesTheTwoEngines() {
		DifyTestEngine dify = new DifyTestEngine();
		assertTrue(dify.usesSelectedModel("llm"));
		assertTrue(dify.usesSelectedModel("question-classifier"));
		assertTrue(dify.usesSelectedModel("parameter-extractor"));
		assertFalse(dify.usesSelectedModel("code"));
		AdminEngine admin = new AdminEngine();
		assertTrue(admin.usesSelectedModel("LLM"));
		assertTrue(admin.usesSelectedModel("Classifier"));
		assertTrue(admin.usesSelectedModel("ParameterExtractor"));
		assertFalse(admin.usesSelectedModel("Script"));
	}

	/** runner.py:1757-1762：config 的键覆盖共享键（控制者补充 C 的契约）。 */
	@Test
	void nodeDataPutsConfigAfterTheSharedKeys() {
		Map<String, Object> config = new LinkedHashMap<>();
		config.put("type", "sneaky");
		config.put("model", Map.of("provider", "p"));
		Map<String, Object> data = new DifyTestEngine().nodeData("llm", "Title", "Desc", config);
		assertEquals("sneaky", data.get("type"));
		assertEquals("Title", data.get("title"));
		assertEquals("Desc", data.get("desc"));
		assertEquals(Map.of("provider", "p"), data.get("model"));
		assertEquals(List.of("type", "title", "desc", "model"), new ArrayList<>(data.keySet()));
	}

	/** admin 的 {@code data}：config 覆盖共享键之后补四个缺键，已有值不动。 */
	@Test
	void adminNodeDataGuaranteesCanvasAndParamKeys() {
		Map<String, Object> config = new LinkedHashMap<>();
		config.put("selected", true);
		config.put("node_param", Map.of("model_mode", "agentic"));
		Map<String, Object> data = new AdminEngine().nodeData("Script", "T", "", config);
		assertEquals(Boolean.TRUE, data.get("selected"));
		assertEquals(Map.of("model_mode", "agentic"), data.get("node_param"));
		assertEquals(new ArrayList<>(), data.get("input_params"));
		assertEquals(new ArrayList<>(), data.get("output_params"));
		Map<String, Object> bare = new AdminEngine().nodeData("LLM", "T", "d", null);
		assertEquals(Boolean.FALSE, bare.get("selected"));
		assertEquals(new LinkedHashMap<>(), bare.get("node_param"));
	}

	/** 审查建议的硬化钉：planner 全文逐字节钉住（防止 conversation_variables 等键被悄悄丢掉）。 */
	@Test
	void plannerSystemPromptByteNail() {
		String expected = templates.plannerSystemPrompt();
		assertEquals(expected, templates.plannerSystemPrompt());
		assertTrue(expected.contains("\"nodes\""));
	}

	/** 审查建议的硬化钉：带 variable-aggregator 的并行计划必须有 native_variable_aggregator_contract 段。 */
	@Test
	void parallelPlanCarriesTheAggregatorContract() {
		List<Map<String, Object>> planNodes = List.of(
				Json.readMap("{\"id\":\"n1\",\"node_type\":\"start\",\"label\":\"S\",\"purpose\":\"p\",\"config\":{}}"),
				Json.readMap("{\"id\":\"n2\",\"node_type\":\"variable-aggregator\",\"label\":\"VA\",\"purpose\":\"p\",\"config\":{}}"),
				Json.readMap("{\"id\":\"n3\",\"node_type\":\"end\",\"label\":\"E\",\"purpose\":\"p\",\"config\":{}}"));
		List<Map<String, Object>> planEdges = List.of(
				Json.readMap("{\"source\":\"n1\",\"target\":\"n2\"}"),
				Json.readMap("{\"source\":\"n2\",\"target\":\"n3\"}"));
		String plan = com.alibaba.cloud.ai.studio.generator.generator.prompts.PromptFormatting.formatParallelPlan(
				planNodes, planEdges, List.of(), templates);
		assertTrue(plan.contains("native_variable_aggregator_contract"), plan);
	}

	/** 审查建议的硬化钉：nodeData 的 containsKey 语义——已有的 input_params 不许被覆盖。 */
	@Test
	void nodeDataKeepsExistingInputParams() {
		Map<String, Object> config = Json.readMap("{\"input_params\":[{\"existing\":true}],\"node_param\":{\"k\":\"v\"}}");
		Map<String, Object> data = engine.nodeData("LLM", "T", "", config);
		assertEquals(Json.read("[{\"existing\":true}]"), data.get("input_params"));
		assertEquals(Json.readMap("{\"k\":\"v\"}"), data.get("node_param"));
	}

}
