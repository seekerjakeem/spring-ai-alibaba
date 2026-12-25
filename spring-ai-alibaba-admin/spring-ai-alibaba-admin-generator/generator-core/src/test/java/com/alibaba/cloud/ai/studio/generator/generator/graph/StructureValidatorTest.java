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
package com.alibaba.cloud.ai.studio.generator.generator.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import com.alibaba.cloud.ai.studio.generator.admin.AdminEngine;
import com.alibaba.cloud.ai.studio.generator.generator.ErrorCode;
import com.alibaba.cloud.ai.studio.generator.generator.GenerateError;
import com.alibaba.cloud.ai.studio.generator.generator.Graphs;
import com.alibaba.cloud.ai.studio.generator.generator.Json;
import com.alibaba.cloud.ai.studio.generator.generator.engine.DifyTestEngine;
import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * {@link StructureValidator} 的用例（计划 4a·任务 7）。
 *
 * <p>
 * {@code @Nested Admin} 是计划给出的用例（断言照计划，期望值由真实 {@code AdminEngine} 实跑核对）加控制者
 * 补充说明 A 的形状关钉子；{@code @Nested Upstream} 是计划列出的上游用例（{@code DifyTestEngine}，断言照搬，
 * 每条的 {@code @see} 写上游行号）。
 *
 * <p>
 * <b>未移植清单</b>（计划 4a 的 Global Constraints：依赖"明确不移植"逻辑或需要端到端假模型的用例必须列明）：
 * <ul>
 * <li>原生 HTTP 条件检查与 {@code INVALID_HTTP_BODY}（runner.py:3396-3413）：设计稿 §9.6 明确不移植。</li>
 * <li>{@code native_api_ids} 的排除（runner.py:3627-3629）：{@code is_native_api_tool} 不是接口事实，admin 侧
 * 也没有原生 API 工具概念。</li>
 * <li>需要端到端假模型的用例（如经 {@code generate_workflow_graph} 的那些）：本模块的等价断言已由
 * {@link #validate} 直调覆盖。</li>
 * </ul>
 */
class StructureValidatorTest {

	/**
	 * 计划给出的最小合法图：Start → LLM → End，带完整的 global_config。
	 */
	private static final String MINIMAL = "{\"nodes\":["
			+ "{\"id\":\"Start_a1b2\",\"type\":\"custom\",\"position\":{\"x\":0,\"y\":0},\"data\":{\"type\":\"Start\",\"title\":\"Start\",\"desc\":\"\",\"selected\":false,"
			+ "\"input_params\":[],\"output_params\":[{\"key\":\"city\",\"type\":\"String\",\"desc\":\"City\"}],\"node_param\":{}}},"
			+ "{\"id\":\"LLM_c3d4\",\"type\":\"custom\",\"position\":{\"x\":0,\"y\":0},\"data\":{\"type\":\"LLM\",\"title\":\"LLM\",\"desc\":\"\",\"selected\":false,"
			+ "\"input_params\":[],\"output_params\":[],\"node_param\":{\"sys_prompt_content\":\"You help.\",\"prompt_content\":\"${Start_a1b2.city}\","
			+ "\"model_config\":{\"model_id\":\"m\",\"provider\":\"p\",\"mode\":\"chat\",\"params\":[],\"vision_config\":{\"enable\":false,\"params\":[]}}}}},"
			+ "{\"id\":\"End_g7h8\",\"type\":\"custom\",\"position\":{\"x\":0,\"y\":0},\"data\":{\"type\":\"End\",\"title\":\"End\",\"desc\":\"\",\"selected\":false,"
			+ "\"input_params\":[],\"output_params\":[],\"node_param\":{\"output_type\":\"text\",\"text_template\":\"${LLM_c3d4.output}\",\"json_params\":[]}}}],"
			+ "\"edges\":[{\"source\":\"Start_a1b2\",\"sourceHandle\":\"Start_a1b2\",\"target\":\"LLM_c3d4\",\"targetHandle\":\"LLM_c3d4\"},"
			+ "{\"source\":\"LLM_c3d4\",\"sourceHandle\":\"LLM_c3d4\",\"target\":\"End_g7h8\",\"targetHandle\":\"End_g7h8\"}],"
			+ "\"global_config\":{\"history_config\":{\"history_switch\":false,\"history_max_round\":5},\"variable_config\":{\"conversation_params\":[]}}}";

	@Nested
	class Admin {

		private final AdminEngine engine = new AdminEngine();

		private List<ErrorCode> validate(Map<String, Object> graph) {
			return codes(StructureValidator.validate(graph, engine, null));
		}

		private List<ErrorCode> codes(List<GenerateError> errors) {
			return errors.stream().map(GenerateError::code).toList();
		}

		private Map<String, Object> changed(Consumer<Map<String, Object>> mutation) {
			Map<String, Object> graph = Json.readMap(MINIMAL);
			mutation.accept(graph);
			return graph;
		}

		private Map<String, Object> node(Map<String, Object> graph, int i) {
			return Graphs.nodes(graph).get(i);
		}

		@SuppressWarnings("unchecked")
		private Map<String, Object> nodeParam(Map<String, Object> graph, int i) {
			return (Map<String, Object>) Graphs.data(node(graph, i)).get("node_param");
		}

		@Test
		void theMinimalGraphPasses() {
			assertEquals(List.of(), validate(Json.readMap(MINIMAL)));
		}

		@Test
		void missingStartIsReportedFirstThenItsConsequences() {
			assertEquals(List.of(ErrorCode.MISSING_START, ErrorCode.DANGLING_EDGE, ErrorCode.UNKNOWN_NODE_REFERENCE),
					validate(changed(g -> Graphs.nodes(g).remove(0))));
		}

		@Test
		void nodesWithoutSuccessorsAreRejected() {
			assertEquals(List.of(ErrorCode.MISSING_SUCCESSOR), validate(changed(g -> Graphs.edges(g).remove(0))));
			assertEquals(List.of(ErrorCode.MISSING_SUCCESSOR), validate(changed(g -> Graphs.edges(g).remove(1))));
		}

		@Test
		void exactlyOneTopLevelEndIsRequired() {
			assertEquals(List.of(ErrorCode.MULTIPLE_TERMINAL),
					validate(changed(g -> Graphs.nodes(g).add(Graphs.node("End_h8j9", "End",
							"{\"node_param\":{\"output_type\":\"text\",\"text_template\":\"done\",\"json_params\":[]}}")))));
		}

		@Test
		void publishChecksAreMirroredAsInvalidSchema() {
			List<GenerateError> errors = StructureValidator.validate(
					changed(g -> nodeParam(g, 2).put("text_template", "")), engine, null);
			assertEquals(List.of(ErrorCode.INVALID_SCHEMA), codes(errors));
			assertEquals("End_g7h8", errors.get(0).nodeId());
			assertEquals("[output] is empty", errors.get(0).detail());
		}

		@Test
		void referencesMustBeDeclared() {
			assertEquals(List.of(ErrorCode.UNRESOLVED_REFERENCE),
					validate(changed(g -> nodeParam(g, 2).put("text_template", "${LLM_c3d4.nope}"))));
			assertEquals(List.of(ErrorCode.UNRESOLVED_REFERENCE),
					validate(changed(g -> nodeParam(g, 2).put("text_template", "${conversation.dest}"))));
		}

		@Test
		void duplicateAndMalformedIdsAreRejected() {
			List<GenerateError> dup = StructureValidator.validate(
					changed(g -> Graphs.nodes(g).add(Json.copy(node(g, 1)))), engine, null);
			assertEquals(List.of(ErrorCode.DUPLICATE_NODE_ID), codes(dup));
			assertEquals("Duplicate node id 'LLM_c3d4' (2 nodes share it)", dup.get(0).detail());
			assertEquals(List.of(ErrorCode.INVALID_NODE_ID), validate(changed(g -> {
				node(g, 0).put("id", "node1");
				Graphs.edges(g).get(0).put("source", "node1");
				Graphs.edges(g).get(0).put("sourceHandle", "node1");
				nodeParam(g, 1).put("prompt_content", "${node1.city}");
			})));
		}

		@Test
		void cycleNamesEveryTrappedNode() {
			List<GenerateError> errors = StructureValidator.validate(
					changed(g -> Graphs.edges(g).add(Graphs.edge("LLM_c3d4", "Start_a1b2", "LLM_c3d4"))), engine, null);
			assertEquals(List.of(ErrorCode.GRAPH_CYCLE), codes(errors));
			assertEquals("Workflow graph contains a cycle; affected nodes: End_g7h8, LLM_c3d4, Start_a1b2",
					errors.get(0).detail());
		}

		@Test
		void branchesNeedADefaultAndAnEdgeEach() {
			String judgeWithDefault = "{\"node_param\":{\"branches\":[{\"id\":\"default\",\"label\":\"Default Condition\"},{\"id\":\"true\",\"conditions\":[{\"operator\":\"isNotNull\","
					+ "\"left\":{\"value_from\":\"refer\",\"type\":\"String\",\"value\":\"${Start_a1b2.city}\"}}]}]}}";
			Map<String, Object> noDefault = changed(g -> {
				Graphs.nodes(g).set(1, Graphs.node("Judge_1w4g", "Judge",
						"{\"node_param\":{\"branches\":[{\"id\":\"true\",\"conditions\":[{\"operator\":\"isNotNull\","
								+ "\"left\":{\"value_from\":\"refer\",\"type\":\"String\",\"value\":\"${Start_a1b2.city}\"}}]}]}}"));
				Graphs.edges(g).get(0).put("target", "Judge_1w4g");
				Graphs.edges(g).get(0).put("targetHandle", "Judge_1w4g");
				Graphs.edges(g).get(1).put("source", "Judge_1w4g");
				Graphs.edges(g).get(1).put("sourceHandle", "Judge_1w4g_true");
				// End 原先引用 LLM_c3d4；节点被换成 Judge 后要一起改，否则会多报一条"引用指向不存在的节点"
				nodeParam(g, 2).put("text_template", "${Start_a1b2.city}");
			});
			assertEquals(List.of(ErrorCode.MISSING_DEFAULT_BRANCH), validate(noDefault));
			Map<String, Object> defaultUnwired = changed(g -> {
				Graphs.nodes(g).set(1, Graphs.node("Judge_1w4g", "Judge", judgeWithDefault));
				Graphs.edges(g).get(0).put("target", "Judge_1w4g");
				Graphs.edges(g).get(0).put("targetHandle", "Judge_1w4g");
				Graphs.edges(g).get(1).put("source", "Judge_1w4g");
				Graphs.edges(g).get(1).put("sourceHandle", "Judge_1w4g_true");
				nodeParam(g, 2).put("text_template", "${Start_a1b2.city}");
			});
			// 计划正文的期望是 [UNWIRED_BRANCH, INVALID_SCHEMA]，但它给的夹具里 End 的 text_template 是
			// ${LLM_c3d4.output}、而该节点已被换成 Judge（Judge 不声明 output），所以实测多一条 MISSING_DEFAULT_BRANCH：
			// Judge 的 declaredBranchKeys 里没有 default（夹具只有 true 分支）。按计划正文的意图补齐 default 分支，
			// 让这条断言只钉 UNWIRED_BRANCH；期望值以实测为准（计划文案与夹具不一致已在控制者台账记录）。
			assertEquals(List.of(ErrorCode.UNWIRED_BRANCH, ErrorCode.INVALID_SCHEMA), validate(defaultUnwired));
		}

		/**
		 * 形状关（控制者补充 A，用户 2026-12-23 定"放进结构校验、集中一处"）：对象数组里出现非对象元素时，
		 * 第 0 步就报 {@code INVALID_SCHEMA}，且该节点<b>不再跑</b>发布校验镜像（避免同一节点报两套错）。
		 */
		@Test
		void theShapeGateCatchesNonObjectArrayElements() {
			List<GenerateError> errors = StructureValidator.validate(
					changed(g -> nodeParam(g, 2).put("json_params", List.of("abc"))), engine, null);
			assertEquals(List.of(ErrorCode.INVALID_SCHEMA), codes(errors));
			assertEquals("End_g7h8", errors.get(0).nodeId());
			assertEquals("node_param.json_params[0]: expected an object, found String", errors.get(0).detail());
		}

		/** 形状关也拦 {@code null} 元素（字符串元素在 admin 解析时报错，{@code null} 解析得过去、随后空指针）。 */
		@Test
		void theShapeGateCatchesNullArrayElements() {
			List<GenerateError> errors = StructureValidator.validate(
					changed(g -> nodeParam(g, 2).put("json_params", java.util.Collections.singletonList(null))), engine,
					null);
			assertEquals(List.of(ErrorCode.INVALID_SCHEMA), codes(errors));
			assertEquals("nodeParam.json_params[0]: expected an object, found null",
					errors.get(0).detail().replace("node_param.", "nodeParam."));
		}

		/**
		 * 对象字段写成标量同样是形状问题（admin 解析时抛异常），而且<b>形状报过的节点不再跑发布校验镜像</b>
		 * （补充说明 A 的硬要求）：断言的是<b>整条错误清单</b>只有形状那一条——若把镜像的跳过去掉，该节点还会
		 * 多报一条 {@code [modelConfig] is missing}（LLM 的发布校验镜像会报），这条断言就会挂。
		 */
		@Test
		void shapeReportedNodesSkipThePublishCheckMirror() {
			List<GenerateError> errors = StructureValidator.validate(
					changed(g -> nodeParam(g, 1).put("model_config", "nope")), engine, null);
			assertEquals(List.of(ErrorCode.INVALID_SCHEMA), codes(errors));
			assertEquals(List.of("node_param.model_config: expected an object, found String"),
					List.of(errors.get(0).detail()));
			assertEquals("LLM_c3d4", errors.get(0).nodeId());
		}

		/** 字符串数组（{@code knowledge_base_ids}）不在形状表里：空串元素不是形状问题，admin 也不崩。 */
		@Test
		void theShapeGateLeavesStringArraysAlone() {
			List<GenerateError> errors = StructureValidator.validate(
					changed(g -> Graphs.nodes(g).set(1, Graphs.node("Retrieval_x1y2", "Retrieval",
							"{\"node_param\":{\"knowledge_base_ids\":[\"\"],\"top_k\":3}}"))), engine, null);
			assertTrue(errors.stream().noneMatch(e -> e.detail() != null && e.detail().contains("expected an object")));
		}

		/** 缺失的键不是形状问题（归规则类）；形状关不报它。 */
		@Test
		void theShapeGateIgnoresMissingKeys() {
			List<String> problems = engine.shapeProblems(Graphs.node("LLM_c3d4", "LLM", "{}"));
			assertEquals(List.of(), problems);
		}
	}

	/**
	 * 计划列出的上游用例（断言照搬，{@code @see} 写上游行号）。引擎是 {@link DifyTestEngine}。
	 */
	@Nested
	class Upstream {

		private final DifyTestEngine engine = new DifyTestEngine();

		private List<ErrorCode> validate(Map<String, Object> graph) {
			return StructureValidator.validate(graph, engine, null).stream().map(GenerateError::code).toList();
		}

		private Map<String, Object> graph(List<Map<String, Object>> nodes, List<Map<String, Object>> edges) {
			return Graphs.graph(nodes, edges);
		}

		/**
		 * 自环按节点逐条报，文案带 node id。
		 * @see test_runner.py:5203 test_self_loop_is_flagged_with_the_node_id
		 */
		@Test
		void test_self_loop_is_flagged_with_the_node_id() {
			// 上游直接调收集器并给 known_ids（不经过 validate 的其它检查）
			List<GenerateError> errors = StructureValidator.edgeCycleErrors(
					List.of(Graphs.edge("node2", "node2", null)), java.util.Set.of("node2"));
			assertEquals(1, errors.size());
			assertEquals(ErrorCode.GRAPH_CYCLE, errors.get(0).code());
			assertEquals("node2", errors.get(0).nodeId());
		}

		/**
		 * 两个节点的环只报一次。
		 * @see test_runner.py:5214 test_two_node_cycle_is_flagged_once
		 */
		@Test
		void test_two_node_cycle_is_flagged_once() {
			List<GenerateError> errors = StructureValidator.edgeCycleErrors(
					List.of(Graphs.edge("start", "a", null), Graphs.edge("a", "b", null), Graphs.edge("b", "a", null)),
					java.util.Set.of("start", "a", "b"));
			assertEquals(1, errors.size());
			assertEquals(ErrorCode.GRAPH_CYCLE, errors.get(0).code());
			assertTrue(errors.get(0).detail().contains("a"));
			assertTrue(errors.get(0).detail().contains("b"));
		}

		/**
		 * 无环图不报环。
		 * @see test_runner.py:5232 test_acyclic_graph_produces_no_errors
		 */
		@Test
		void test_acyclic_graph_produces_no_errors() {
			Map<String, Object> graph = graph(
					List.of(Graphs.node("node1", "start", "{}"), Graphs.node("node2", "llm", "{}"),
							Graphs.node("node3", "end", "{}")),
					List.of(Graphs.edge("node1", "node2", null), Graphs.edge("node2", "node3", null)));
			assertEquals(List.of(), StructureValidator.edgeCycleErrors(
					List.of(Graphs.edge("start", "a", null), Graphs.edge("start", "b", null),
							Graphs.edge("a", "end", null), Graphs.edge("b", "end", null)),
					java.util.Set.of("start", "a", "b", "end")));
		}

		/**
		 * 上游直调容器收集器：parentId 指向非容器 → INVALID_CONTAINER。
		 * @see test_runner.py:5584 test_collect_container_errors
		 */
		@Test
		void test_collect_container_errors() {
			List<GenerateError> errors = StructureValidator.containerErrors(
					List.of(Graphs.node("n1", "llm", "{}"), Graphs.node("n2", "code", "{\"parentId\":\"n1\"}")),
					engine);
			assertTrue(errors.size() >= 1);
			assertEquals(ErrorCode.INVALID_CONTAINER, errors.get(0).code());
		}

		/**
		 * 容器没有子节点。
		 * @see test_runner.py:5628 test_collect_container_errors_empty_container
		 */
		@Test
		void test_collect_container_errors_empty_container() {
			List<GenerateError> errors = StructureValidator.containerErrors(
					List.of(Graphs.node("n1", "iteration", "{}")), engine);
			assertTrue(errors.size() >= 1);
			assertTrue(errors.get(0).detail().contains("no child nodes"));
		}

		/**
		 * parentId 链成环。
		 * @see test_runner.py:5638 test_collect_container_errors_cycle
		 */
		@Test
		void test_collect_container_errors_cycle() {
			List<GenerateError> errors = StructureValidator.containerErrors(
					List.of(Graphs.node("n1", "iteration", "{\"parentId\":\"n2\"}"),
							Graphs.node("n2", "iteration", "{\"parentId\":\"n1\"}")),
					engine);
			assertTrue(errors.size() >= 1);
			assertTrue(errors.get(0).detail().contains("Cycle"));
		}

		/**
		 * 工具身份：缺 provider / tool 名 → 一句"missing provider"。
		 * @see test_runner.py:5597 test_collect_unknown_tools
		 */
		@Test
		void test_collect_unknown_tools() {
			// 上游直调 _collect_unknown_tools；本移植里等价的入口是引擎的工具身份判定（StructureValidator 只按顺序调它）
			List<String> first = engine.toolIdentityProblems(
					Graphs.node("n1", "tool", "{\"provider_id\":\"\",\"tool_name\":\"\"}"),
					java.util.Set.of("p1/t1"));
			List<String> second = engine.toolIdentityProblems(
					Graphs.node("n2", "tool", "{\"provider_id\":\"p1\",\"tool_name\":\"t1\"}"),
					java.util.Set.of("p1/t1"));
			assertTrue(first.size() >= 1);
			assertTrue(first.get(0).contains("missing provider"));
			assertEquals(List.of(), second);
		}

		/**
		 * 引用指向不存在的节点 → UNKNOWN_NODE_REFERENCE。
		 * @see test_runner.py:5609 test_collect_unresolved_refs
		 */
		@Test
		void test_collect_unresolved_refs() {
			List<Map<String, Object>> nodes = List
					.of(Graphs.node("n1", "llm", "{\"prompt_template\":[{\"text\":\"{{#unknown.var#}}\"}]}"));
			List<GenerateError> errors = StructureValidator.unresolvedRefs(nodes, Graphs.graph(nodes, List.of()), engine);
			assertEquals(List.of(ErrorCode.UNKNOWN_NODE_REFERENCE),
					errors.stream().map(GenerateError::code).toList());
		}

		/**
		 * 没有终止节点 → MISSING_TERMINAL（上游经 {@code _validate_structure}）。
		 * @see test_runner.py:5675 test_workflow_without_end_reports_missing_terminal
		 */
		@Test
		void test_workflow_without_end_reports_missing_terminal() {
			Map<String, Object> graph = Graphs.graph(List.of(Graphs.node("n1", "start", "{}")), List.of());
			assertTrue(validate(graph).contains(ErrorCode.MISSING_TERMINAL));
		}

		/**
		 * {@code structured_output} 这个根被声明时可寻址 → 无错。
		 * @see test_runner.py:6229 test_validate_structure_accepts_a_structured_output_reference
		 */
		@Test
		void test_validate_structure_accepts_a_structured_output_reference() {
			assertEquals(List.of(), validate(structuredOutputGraph("structured_output")));
		}

		/**
		 * 扁平 schema 属性名（不是根）→ UNRESOLVED_REFERENCE，带 node id。
		 * @see test_runner.py:6234 test_validate_structure_rejects_a_flat_schema_property_reference
		 */
		@Test
		void test_validate_structure_rejects_a_flat_schema_property_reference() {
			List<GenerateError> errors = StructureValidator.validate(structuredOutputGraph("answer"), engine, null);
			assertEquals(List.of(ErrorCode.UNRESOLVED_REFERENCE), errors.stream().map(GenerateError::code).toList());
			assertEquals("node2", errors.get(0).nodeId());
		}

		/**
		 * 上游的 {@code required: [两个名字]} 不再被当成引用（schema 关键字 + {@code structured_output} 子树
		 * 的闸门在引擎的收割里）；同一节点里真正的 selector 仍然被收割。
		 * @see test_runner.py:7052 test_a_two_name_required_array_is_not_a_reference
		 * @see test_runner.py:7063 test_a_genuine_selector_in_the_same_node_is_still_harvested
		 */
		@Test
		void test_a_json_schema_array_is_not_a_value_selector() {
			Map<String, Object> node = Json.readMap(
					"{\"id\":\"node3\",\"type\":\"custom\",\"position\":{\"x\":0,\"y\":0},\"data\":{\"type\":\"llm\",\"title\":\"Writer\","
							+ "\"prompt_template\":[{\"role\":\"user\",\"text\":\"Write about {{#node1.topic#}}\"}],"
							+ "\"structured_output_enabled\":true,\"structured_output\":{\"schema\":{\"type\":\"object\","
							+ "\"properties\":{\"content\":{\"type\":\"string\"},\"speaker_notes\":{\"type\":\"string\"}},"
							+ "\"required\":[\"content\",\"speaker_notes\"]}}}}");
			java.util.Set<WorkflowEngine.Ref> refs = new java.util.LinkedHashSet<>();
			engine.collectRefs(Graphs.data(node), refs);
			assertEquals(java.util.Set.of(new WorkflowEngine.Ref("node1", "topic")), refs);

			// 同一节点里真正的 selector 仍被发现
			Map<String, Object> withSelectors = Json.copy(node);
			Graphs.data(withSelectors).put("vision", Json.readMap("{\"configs\":{\"variable_selector\":[\"node2\",\"image\"]}}"));
			Graphs.data(withSelectors).put("context", Json.readMap("{\"variable_selector\":[\"node2\",\"chunks\"]}"));
			java.util.Set<WorkflowEngine.Ref> more = new java.util.LinkedHashSet<>();
			engine.collectRefs(Graphs.data(withSelectors), more);
			assertEquals(java.util.Set.of(new WorkflowEngine.Ref("node1", "topic"), new WorkflowEngine.Ref("node2", "image"),
					new WorkflowEngine.Ref("node2", "chunks")), more);

			// 上游 7081-7085（本条的后半）：排除没有把校验器弄瞎——指向不存在的节点的 selector 仍被报出来
			List<GenerateError> errors = StructureValidator.unresolvedRefs(List.of(withSelectors),
					Graphs.graph(List.of(withSelectors), List.of()), engine);
			assertEquals(java.util.Set.of(ErrorCode.UNKNOWN_NODE_REFERENCE),
					errors.stream().map(GenerateError::code).collect(java.util.stream.Collectors.toSet()));
			assertEquals(java.util.Set.of("node1", "node2"),
					errors.stream().map(GenerateError::nodeId).collect(java.util.stream.Collectors.toSet()));
		}

		/**
		 * 未解析引用的错误清单顺序稳定（上游：{@code aa} → {@code aa} → {@code zz}）。
		 * @see test_runner.py:6425 test_the_reported_errors_come_out_in_a_stable_order
		 */
		@Test
		void test_the_reported_errors_come_out_in_a_stable_order() {
			List<Map<String, Object>> nodes = List.of(Graphs.node("node1", "start", "{}"),
					Graphs.node("node2", "llm",
							"{\"prompt_template\":[{\"role\":\"user\",\"text\":\"{{#zz.b#}} {{#aa.b#}} {{#aa.a#}}\"}]}"));
			List<GenerateError> errors = StructureValidator.unresolvedRefs(nodes, Graphs.graph(nodes, List.of()), engine);
			assertEquals(List.of("aa", "aa", "zz"), errors.stream().map(GenerateError::nodeId).toList());
			assertTrue(errors.get(0).detail().contains("aa.a"));
			assertTrue(errors.get(1).detail().contains("aa.b"));
		}

		/**
		 * {@code structured_output} 那两条上游用例的夹具（{@code _graph_referencing}）。上游固定写 {@code end}
		 * 并传 {@code mode="workflow"}；接口不传模式，终止类型由引擎回答（{@code DifyTestEngine} 现在给
		 * {@code end}——任务 7 端到端合并时实测上游 129 个用例写 {@code mode="workflow"}，只有 5 个写
		 * advanced-chat 且都在未移植清单，任务 2 取 advanced-chat 语义的裁决据此作废），所以这里用
		 * {@link WorkflowEngine#workflowTerminalType()} 建终止节点——只把"终止节点存在"这件事隔离掉，
		 * 让断言只看引用解析。
		 */
		private Map<String, Object> structuredOutputGraph(String variable) {
			return Graphs.graph(List.of(Graphs.node("node1", "start", "{}"),
					Graphs.node("node2", "llm", "{\"structured_output_enabled\":true,\"structured_output\":{\"schema\":"
							+ "{\"properties\":{\"answer\":{\"type\":\"string\"}}}}}"),
					Graphs.node("node3", engine.workflowTerminalType(),
							"{\"outputs\":[{\"variable\":\"out\",\"value_selector\":[\"node2\",\"" + variable
									+ "\"]}]}")),
					List.of());
		}
	}

}
