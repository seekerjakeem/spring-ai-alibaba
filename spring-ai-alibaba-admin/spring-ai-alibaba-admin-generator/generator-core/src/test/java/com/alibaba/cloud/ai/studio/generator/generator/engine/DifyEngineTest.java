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
package com.alibaba.cloud.ai.studio.generator.generator.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * {@link DifyTestEngine} 由移植的上游测试钉住：dify/api/tests/unit_tests/services/workflow_generation/test_runner.py，
 * 方法名保持上游原名（控制者裁决 F1），每条断言是上游那一行断言的语义，不是弱化版；行号写在各方法注释里。
 *
 * <p>
 * <b>未移植清单</b>（控制者裁决 B，交给任务 7）：{@code test_a_genuine_selector_in_the_same_node_is_still_harvested}
 * 的最后两条断言（上游 7081-7085）调用 {@code WorkflowGenerator._collect_unresolved_refs(nodes=[node], mode="workflow")}，
 * 该函数随校验器移植（计划任务 7）。本任务只移植到第一条断言（上游 7069-7079）为止。
 *
 * <p>
 * <b>形式不同、语义相同</b>：{@code test_invented_structured_output_name_*} 三条在上游由
 * {@code @pytest.mark.parametrize} 展开 5 个名字（test_runner.py:5985、5995、6008，名字表 5960-5966）；这里在同名
 * Java 方法里循环同样的 5 个名字，断言逐名不变。
 */
class DifyEngineTest {

	private final DifyTestEngine engine = new DifyTestEngine();

	// —— 搭上游测试里那些原始 dict 的辅助（键序与上游字面量一致） ——

	/** 上游 {@code {"data": {...}}} 这类不带 id 的节点字面量。 */
	private static Map<String, Object> node(Map<String, Object> data) {
		Map<String, Object> node = new LinkedHashMap<>();
		node.put("data", data);
		return node;
	}

	/** 上游 {@code {"id": ..., "data": {...}}} 的节点字面量；id 用 {@code Object} 以便搭非字符串 id（2778 的过滤对象）。 */
	private static Map<String, Object> node(Object id, Map<String, Object> data) {
		Map<String, Object> node = new LinkedHashMap<>();
		node.put("id", id);
		node.put("data", data);
		return node;
	}

	/** 键序保持的 Python dict 字面量替身。 */
	private static Map<String, Object> mapOf(Object... keyValues) {
		Map<String, Object> map = new LinkedHashMap<>();
		for (int i = 0; i < keyValues.length; i += 2) {
			map.put((String) keyValues[i], keyValues[i + 1]);
		}
		return map;
	}

	private static List<Object> listOf(Object... items) {
		return new ArrayList<>(List.of(items));
	}

	/** 上游 _tool_node（test_runner.py:5685-5689）；{@code output_schema=null} 表示键整个省略。 */
	private static Map<String, Object> toolNode(Map<String, Object> outputSchema) {
		Map<String, Object> data = mapOf("type", "tool", "title", "JSON Parse", "provider_name", "json_process");
		if (outputSchema != null) {
			data.put("output_schema", outputSchema);
		}
		return node("node2", data);
	}

	/** 上游 _llm_node（test_runner.py:5969-5982）；{@code enabled=null} 表示 structured_output_enabled 键省略。 */
	private static Map<String, Object> llmNode(Boolean enabled, Map<String, Object> schemaProperties) {
		Map<String, Object> data = mapOf("type", "llm", "title", "LLM", "prompt_template",
				listOf(mapOf("role", "user", "text", "hi")));
		if (enabled != null) {
			data.put("structured_output_enabled", enabled);
		}
		if (schemaProperties != null) {
			data.put("structured_output", mapOf("schema", mapOf("properties", schemaProperties)));
		}
		return node("node2", data);
	}

	/** 上游 TestLlmNodeDeclaresTheEngineOutputs._SCHEMA（test_runner.py:6030）。 */
	private static Map<String, Object> schema() {
		return mapOf("answer", mapOf("type", "string"));
	}

	/** 上游 TestDottedReferencesResolveByTheirRoot._start（test_runner.py:6459-6468）。 */
	private static Map<String, Object> startNode(String... nameTypePairs) {
		List<Object> variables = new ArrayList<>();
		for (int i = 0; i < nameTypePairs.length; i += 2) {
			variables.add(mapOf("variable", nameTypePairs[i], "label", nameTypePairs[i], "type", nameTypePairs[i + 1]));
		}
		return node("node1", mapOf("type", "start", "title", "Start", "variables", variables));
	}

	/** 上游 TestAJsonSchemaArrayIsNotAValueSelector._llm_with_schema（test_runner.py:7031-7044）。 */
	private static Map<String, Object> llmWithSchema(Map<String, Object> schema) {
		return mapOf("id", "node3", "type", "custom", "position", mapOf("x", 0, "y", 0), "data",
				mapOf("type", "llm", "title", "Writer", "prompt_template",
						listOf(mapOf("role", "user", "text", "Write about {{#node1.topic#}}")),
						"structured_output_enabled", true, "structured_output", mapOf("schema", schema)));
	}

	/** 上游 TestAJsonSchemaArrayIsNotAValueSelector._refs（test_runner.py:7046-7050）：收割 data 子树。 */
	private Set<WorkflowEngine.Ref> refs(Map<String, Object> nodeData) {
		Set<WorkflowEngine.Ref> out = new LinkedHashSet<>();
		engine.collectRefs(nodeData, out);
		return out;
	}

	@Nested
	class Declarations {

		/** 上游 test_declares_variable（test_runner.py:5532-5581）。 */
		@Test
		void test_declares_variable() {
			// LLM 节点：结构化输出的 schema 属性从来不是平铺输出（上游 5535-5541 的说明）
			assertTrue(engine.declaresVariable(node(mapOf("type", "llm")), "text"));
			Map<String, Object> llmSo = node(mapOf("type", "llm", "structured_output_enabled", true,
					"structured_output", mapOf("schema", mapOf("properties", mapOf("json_var", mapOf())))));
			assertTrue(engine.declaresVariable(llmSo, "structured_output"));
			assertFalse(engine.declaresVariable(llmSo, "json_var"));
			assertFalse(engine.declaresVariable(llmSo, "other_var"));

			// Code 节点
			assertTrue(engine.declaresVariable(node(mapOf("type", "code", "outputs", mapOf("code_var", "str"))),
					"code_var"));

			// Knowledge retrieval
			assertTrue(engine.declaresVariable(node(mapOf("type", "knowledge-retrieval")), "result"));

			// Parameter extractor
			assertTrue(engine.declaresVariable(
					node(mapOf("type", "parameter-extractor", "parameters", listOf(mapOf("name", "param1")))),
					"param1"));

			// HTTP request
			assertTrue(engine.declaresVariable(node(mapOf("type", "http-request")), "body"));

			// Template transform
			assertTrue(engine.declaresVariable(node(mapOf("type", "template-transform")), "output"));

			// Tool
			assertTrue(engine.declaresVariable(node(mapOf("type", "tool")), "anything"));

			// 其它类型默认不声明
			assertFalse(engine.declaresVariable(node(mapOf("type", "unknown")), "anything"));
		}

		/** 上游 test_list_operator_declares_its_fixed_outputs（test_runner.py:2138-2141）。 */
		@Test
		void test_list_operator_declares_its_fixed_outputs() {
			Map<String, Object> node = node(mapOf("type", "list-operator"));
			assertTrue(engine.declaresVariable(node, "first_record"));
			assertFalse(engine.declaresVariable(node, "not_an_output"));
		}

		/** 上游 test_structured_output_is_declared_only_when_really_enabled_with_a_schema（test_runner.py:6032-6052）。 */
		@Test
		void test_structured_output_is_declared_only_when_really_enabled_with_a_schema() {
			Map<String, Object> real = llmNode(true, schema());

			assertTrue(engine.declaresVariable(real, "structured_output"));
			// walker 交来的是三段占位符的整条点尾（上游 6036-6038）
			assertTrue(engine.declaresVariable(real, "structured_output.answer"));

			// 从未计划、关掉开关但留着 schema、开着开关但没有 schema：三种都没有 structured_output 输出
			assertFalse(engine.declaresVariable(llmNode(null, null), "structured_output"));
			assertFalse(engine.declaresVariable(llmNode(false, schema()), "structured_output"));
			assertFalse(engine.declaresVariable(llmNode(true, null), "structured_output"));
		}

		/** 上游 test_a_schema_property_is_not_a_flat_output（test_runner.py:6054-6060）。 */
		@Test
		void test_a_schema_property_is_not_a_flat_output() {
			// 这条曾经返回 True，导致 {{#node2.answer#}} 静默跑到运行时才炸（上游 6055-6057）
			Map<String, Object> real = llmNode(true, schema());

			assertFalse(engine.declaresVariable(real, "answer"));
		}

		/** 上游 test_a_file_list_start_variables_attributes_do_not_resolve（test_runner.py:6470-6481）。 */
		@Test
		void test_a_file_list_start_variables_attributes_do_not_resolve() {
			// ArrayFileSegment 不是 FileSegment 子类，运行时取不到属性 → 引擎验证过的不解析必须报出来
			Map<String, Object> node = startNode("docs", "file-list");

			assertTrue(engine.declaresVariable(node, "docs"));
			assertFalse(engine.declaresVariable(node, "docs.url"));
		}

		/** 上游 test_a_scalar_start_variable_has_nothing_to_address（test_runner.py:6503-6510）。 */
		@Test
		void test_a_scalar_start_variable_has_nothing_to_address() {
			// 文本输入是标量：{{#node1.topic.url#}} 运行时解析为空
			Map<String, Object> node = startNode("topic", "text-input");

			assertTrue(engine.declaresVariable(node, "topic"));
			assertFalse(engine.declaresVariable(node, "topic.url"));
		}

		/** 上游 test_tool_node_declares_its_fixed_envelope（test_runner.py:5692-5698）。 */
		@Test
		void test_tool_node_declares_its_fixed_envelope() {
			Map<String, Object> node = toolNode(mapOf("properties", mapOf("parsed", mapOf("type", "string"))));
			assertTrue(engine.declaresVariable(node, "text"));
			assertTrue(engine.declaresVariable(node, "files"));
			assertTrue(engine.declaresVariable(node, "json"));
		}

		/** 上游 test_tool_node_declares_its_output_schema_properties（test_runner.py:5701-5705）。 */
		@Test
		void test_tool_node_declares_its_output_schema_properties() {
			Map<String, Object> node = toolNode(mapOf("properties", mapOf("parsed", mapOf("type", "string"))));
			assertTrue(engine.declaresVariable(node, "parsed"));
		}

		/** 上游 test_tool_node_rejects_an_undeclared_output_when_a_schema_is_present（test_runner.py:5708-5713）。 */
		@Test
		void test_tool_node_rejects_an_undeclared_output_when_a_schema_is_present() {
			// ESQ1-296 / ESQ1-289：result 是模型编造的引用
			Map<String, Object> node = toolNode(mapOf("properties", mapOf("parsed", mapOf("type", "string"))));
			assertFalse(engine.declaresVariable(node, "result"));
		}

		/** 上游 test_tool_node_fails_open_without_an_output_schema（test_runner.py:5716-5721）。 */
		@Test
		void test_tool_node_fails_open_without_an_output_schema() {
			// cmd+K 安全兜底：描述不了的工具保持既有行为
			assertTrue(engine.declaresVariable(toolNode(null), "anything"));
			assertTrue(engine.declaresVariable(toolNode(mapOf()), "anything"));
		}

	}

	@Nested
	class AliasesAndSoleOutputs {

		/** 上游 test_tool_result_is_aliased_to_text（test_runner.py:5724-5729）。 */
		@Test
		void test_tool_result_is_aliased_to_text() {
			// 自愈常见笔误，而不是让整张图失败（上游 5725）
			Map<String, Object> node = toolNode(mapOf("properties", mapOf("parsed", mapOf("type", "string"))));
			assertEquals("text", engine.aliasedOutput(node, "result"));
		}

		/** 上游 test_invented_structured_output_name_aliases_to_text_when_never_planned（test_runner.py:5986-5992）。 */
		@Test
		void test_invented_structured_output_name_aliases_to_text_when_never_planned() {
			// B3a：完全没有 structured-output 键——schema-less LLM 的唯一真实输出是 text
			Map<String, Object> node = llmNode(null, null);
			for (String inventedName : DifyEngineTest.inventedNames()) {
				assertEquals("text", engine.aliasedOutput(node, inventedName), inventedName);
			}
		}

		/**
		 * 上游 test_invented_structured_output_name_aliases_to_text_when_flag_off_despite_a_leftover_schema
		 * （test_runner.py:5996-6005）。
		 */
		@Test
		void test_invented_structured_output_name_aliases_to_text_when_flag_off_despite_a_leftover_schema() {
			// 决定 schema-less 的是开关，不只是 schema 存在与否（上游 5997-6001）
			Map<String, Object> node = llmNode(false, mapOf("answer", mapOf("type", "string")));
			for (String inventedName : DifyEngineTest.inventedNames()) {
				assertEquals("text", engine.aliasedOutput(node, inventedName), inventedName);
			}
		}

		/** 上游 test_invented_structured_output_name_is_not_aliased_when_really_enabled（test_runner.py:6009-6015）。 */
		@Test
		void test_invented_structured_output_name_is_not_aliased_when_really_enabled() {
			// 真开了结构化输出的 LLM 可能真有同名的 schema 属性，别名不得抹掉它（上游 6010-6011）
			Map<String, Object> node = llmNode(true, mapOf("answer", mapOf("type", "string")));
			for (String inventedName : DifyEngineTest.inventedNames()) {
				assertNull(engine.aliasedOutput(node, inventedName), inventedName);
			}
		}

		/** 上游 test_single_human_input_output_is_inferred（test_runner.py:2116-2123）。 */
		@Test
		void test_single_human_input_output_is_inferred() {
			Map<String, Object> node = node(mapOf("type", "human-input", "inputs",
					listOf(mapOf("output_variable_name", "approval"), "junk entry")));
			assertEquals("approval", engine.soleDeclaredVariable(node));
		}

		/** 上游 test_multiple_human_input_outputs_are_ambiguous（test_runner.py:2125-2132）。 */
		@Test
		void test_multiple_human_input_outputs_are_ambiguous() {
			Map<String, Object> node = node(mapOf("type", "human-input", "inputs",
					listOf(mapOf("output_variable_name", "a"), mapOf("output_variable_name", "b"))));
			assertNull(engine.soleDeclaredVariable(node));
		}

		/** 上游 test_single_parameter_extractor_output_is_inferred（test_runner.py:2134-2136）。 */
		@Test
		void test_single_parameter_extractor_output_is_inferred() {
			Map<String, Object> node = node(mapOf("type", "parameter-extractor", "parameters",
					listOf(mapOf("name", "city"))));
			assertEquals("city", engine.soleDeclaredVariable(node));
		}

	}

	@Nested
	class Walker {

		/** 上游 test_walker_matches_double_brace_placeholders_only（test_runner.py:3724-3746）。 */
		@Test
		void test_walker_matches_double_brace_placeholders_only() {
			// Dify 的运行时占位符是双大括号 {{#node.var#}}；单大括号 {#…#} 不是占位符（上游 3725-3730）
			Set<WorkflowEngine.Ref> refs = new HashSet<>();
			engine.collectRefs(mapOf("prompt_template",
					listOf(mapOf("role", "user", "text", "Bad single: {#node1.url#}"),
							mapOf("role", "user", "text", "Good double: {{#node2.text#}}"))), refs);

			// 单大括号的不收；只有双大括号算引用（上游 3744-3745）
			assertTrue(refs.contains(new WorkflowEngine.Ref("node2", "text")));
			assertFalse(refs.contains(new WorkflowEngine.Ref("node1", "url")));
		}

		/** 上游 test_walker_does_not_match_hyphenated_placeholders（test_runner.py:3916-3923）。 */
		@Test
		void test_walker_does_not_match_hyphenated_placeholders() {
			// walker 正则与运行时正则一致：连字符占位符不算检测到的引用（上游 3917-3920）
			Set<WorkflowEngine.Ref> refs = new HashSet<>();
			engine.collectRefs(mapOf("text", "Hyphenated: {{#node-1.url#}}. Clean: {{#node1.url#}}."), refs);
			assertEquals(Set.of(new WorkflowEngine.Ref("node1", "url")), refs);
		}

		/** 上游 test_a_three_element_list_that_is_not_structured_output_is_not_a_reference（test_runner.py:6143-6155）。 */
		@Test
		void test_a_three_element_list_that_is_not_structured_output_is_not_a_reference() {
			// 只有引擎的 structured-output 三段选择器算引用；其余三字符串列表都是普通数据（上游 6144-6145）
			Set<WorkflowEngine.Ref> refs = new HashSet<>();
			engine.collectRefs(
					mapOf("outputs",
							listOf(mapOf("variable", "out", "value_selector", listOf("node2", "text", "headline"))),
							"tags", listOf("a", "b", "c")),
					refs);

			assertEquals(Set.of(), refs);
		}

		/**
		 * 上游 test_a_genuine_selector_in_the_same_node_is_still_harvested 的第一条断言（test_runner.py:7069-7079，
		 * 控制者裁决 B）。7081-7085 的两条断言交给任务 7（见类 Javadoc 的未移植清单）。
		 */
		@Test
		void test_a_genuine_selector_in_the_same_node_is_still_harvested() {
			// 回归守卫：排除只能去掉误报，不能吞掉真选择器（上游 7064-7068）
			Map<String, Object> node = llmWithSchema(mapOf("type", "object", "properties",
					mapOf("content", mapOf("type", "string"), "speaker_notes", mapOf("type", "string")), "required",
					listOf("content", "speaker_notes")));
			Map<String, Object> data = (Map<String, Object>) node.get("data");
			data.put("vision", mapOf("configs", mapOf("variable_selector", listOf("node2", "image"))));
			data.put("context", mapOf("variable_selector", listOf("node2", "chunks")));

			assertEquals(Set.of(new WorkflowEngine.Ref("node1", "topic"), new WorkflowEngine.Ref("node2", "image"),
					new WorkflowEngine.Ref("node2", "chunks")), refs(data));
		}

	}

	// —— 控制者裁决 A 补的两条钉子：Dify 的合法 id 判据不是 ^[a-zA-Z0-9_]+$（runner.py:2778-2784） ——

	/**
	 * 空串 id 在 Dify 是<b>合法</b>的：2784 的正则 search 在空串上不中，即视为合法、保持原样，也不占用 {@code used}
	 * （实测见事实表 E.2c (a)：ids {@code ['', 'node_1']}）。{@code ^[a-zA-Z0-9_]+$} 会把它当非法消毒成
	 * {@code node_1}——那不是 Dify 的行为。
	 */
	@Test
	void emptyStringIdIsValid() {
		assertTrue(engine.isValidNodeId(node("", mapOf("type", "llm"))));
	}

	/**
	 * 非字符串 id 既不保留也不消毒：2778 的 isinstance 过滤先把它筛掉（实测见事实表 E.2c (b)：
	 * ids {@code [None, 7, 'ab']} 原样通过）。接口约定消毒只对不合法节点调用，所以这里钉的是判据本身。
	 */
	@Test
	void nonStringIdIsNotValid() {
		assertFalse(engine.isValidNodeId(node(null, mapOf("type", "llm"))));
		assertFalse(engine.isValidNodeId(node(Integer.valueOf(7), mapOf("type", "llm"))));
		assertFalse(engine.isValidNodeId(mapOf("data", mapOf("type", "llm"))));
	}

	/**
	 * 控制者裁决 A 的取舍钉子：接口的 {@code sanitizeNodeId(node, used)} 没有计数器参数，所以 {@code node_N} 的 N
	 * <b>每次调用从 1 重新起算</b>（Dify 的 {@code fallback_seq} 是整图一次调用的函数内计数器，runner.py:2781、
	 * 2789-2790）。与 {@code used} 的冲突才走 {@code _2}、{@code _3} 后缀（2791-2795）。实测对照（事实表 E.2c
	 * (c)(d)）：Dify 一次调用里两个全非法 id 是 node_1、node_2，而本引擎分两次调用得到 node_1、node_1_2——差异
	 * 只出现在同一张图有多个全非法 id 时，四个上游测试都钉不到这一点。
	 */
	@Test
	void fallbackNumberingRestartsPerCallAndCollisionsSuffixAgainstUsed() {
		assertEquals("node_1", engine.sanitizeNodeId(node("!!!", mapOf("type", "llm")), new HashSet<>()));
		Set<String> used = new HashSet<>(Set.of("node_1"));
		assertEquals("node_1_2", engine.sanitizeNodeId(node("!!!", mapOf("type", "llm")), used));
		// 剥离结果与已占用的合法 id 相撞 → 加后缀（Dify 实测 node-1 在 node1 旁边 → node1_2，事实表 E.2）
		assertEquals("node1_2", engine.sanitizeNodeId(node("node-1", mapOf("type", "llm")), new HashSet<>(Set.of("node1"))));
	}

	/**
	 * 控制者补充 A 的钉子：失败臂键是 Dify 内联在 graph_normalizers.py:774 的字面量，它同时是
	 * {@code _UNCOUNTED_UNUSED_HANDLES} 的成员（:524，那一面由 uncountedUnusedKeys 钉）。
	 */
	@Test
	void failBranchHandleIsTheDifyFailArmKey() {
		assertEquals("fail-branch", engine.failBranchHandle());
	}

	/** 上游 _INVENTED_STRUCTURED_OUTPUT_NAMES（test_runner.py:5960-5966）。 */
	private static List<String> inventedNames() {
		return List.of("__structured_output__", "__structured_output", "structured_output", "output", "result");
	}

}
