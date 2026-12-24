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

import com.alibaba.cloud.ai.studio.generator.admin.AdminEngine;
import com.alibaba.cloud.ai.studio.generator.generator.ErrorCode;
import com.alibaba.cloud.ai.studio.generator.generator.GenerateError;
import com.alibaba.cloud.ai.studio.generator.generator.Graphs;
import com.alibaba.cloud.ai.studio.generator.generator.Json;
import com.alibaba.cloud.ai.studio.generator.generator.ModelSelection;
import com.alibaba.cloud.ai.studio.generator.generator.engine.DifyTestEngine;
import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * {@link GraphPostprocessor} 的用例（计划 4a·任务 8）。
 *
 * <p>
 * {@code @Nested Admin} 是计划给出的用例（断言照计划）；{@code @Nested Upstream} 把计划点名的两条上游端到端用例里
 * 关于<b>去重</b>与<b>未声明 handle 被校验器报出</b>的断言抽出来，用同形的内部夹具直接驱动（{@code @see} 写上游行号）。
 * 上游那条去重用例本体经端到端假模型（{@code generate_workflow_graph}），抽取的理由见类尾说明；另一条直接调
 * {@code _validate_structure}，两条断言原样搬来。
 */
class GraphPostprocessorTest {

	@Nested
	class Admin {

		@Test
		void orderIsSanitizeLayoutDefaultsHandlesDedupeReconcileHeal() {
			Map<String, Object> graph = Json.readMap("{\"nodes\":["
					+ "{\"id\":\"node1\",\"data\":{\"type\":\"Start\",\"output_params\":[]}},"
					+ "{\"id\":\"node2\",\"data\":{\"type\":\"LLM\",\"node_param\":{\"sys_prompt_content\":\"s\",\"prompt_content\":\"${node1.town}\","
					+ "\"model_config\":{\"model_id\":\"old\",\"provider\":\"x\",\"mode\":\"chat\"}}}},"
					+ "{\"id\":\"node3\",\"data\":{\"type\":\"End\",\"node_param\":{\"output_type\":\"text\",\"text_template\":\"${node2.output}\",\"json_params\":[]}}}],"
					+ "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"},{\"source\":\"node1\",\"target\":\"node2\"},{\"source\":\"node2\",\"target\":\"node3\"}],\"global_config\":{}}");
			GraphPostprocessor.postprocess(graph, new AdminEngine(new ModelSelection("9ec8c04a", "GLM-5.3-Flash", "chat")));
			List<Map<String, Object>> nodes = Graphs.nodes(graph);
			List<Map<String, Object>> edges = Graphs.edges(graph);
			assertEquals(List.of("Start_115t", "LLM_080o", "End_0txk"), Graphs.ids(nodes));
			assertEquals("custom", nodes.get(0).get("type"));
			assertEquals(320, nodes.get(0).get("width"));
			assertEquals("Start_115t", Graphs.data(nodes.get(0)).get("title"));
			assertEquals(Json.read("{\"x\":12,\"y\":12}"), nodes.get(0).get("position"));
			assertEquals(Json.read("{\"x\":482,\"y\":12}"), nodes.get(1).get("position"));
			// 引用调和注入了 start 变量
			assertEquals("[{\"key\":\"town\",\"type\":\"String\",\"desc\":\"Town\"}]",
					Json.write(Graphs.data(nodes.get(0)).get("output_params")));
			assertEquals("${Start_115t.town}",
					((Map<?, ?>) Graphs.data(nodes.get(1)).get("node_param")).get("prompt_content"));
			// 修复集盖了模型
			assertEquals("GLM-5.3-Flash", ((Map<?, ?>) ((Map<?, ?>) Graphs.data(nodes.get(1)).get("node_param"))
					.get("model_config")).get("model_id"));
			assertEquals(List.of("Start_115t-Start_115t-LLM_080o-LLM_080o",
					"LLM_080o-LLM_080o-End_0txk-End_0txk"), edges.stream().map(e -> e.get("id")).toList());
			assertTrue(StructureValidator.validate(graph, new AdminEngine(), null).isEmpty());
		}

		/**
		 * 控制者补充说明 B（任务 4 审查留的缺口）：溢出停车深度。整张图都是环（Kahn 一个节点都到不了）时，
		 * 溢出深度是 0，两个节点的 {@code x} 都落在布局的 x 偏移上。期望值先实测（{@code AdminEngine.layoutXOffset()}
		 * = 12）再写，注释里点明"整张图都到不了 → 溢出深度 0"。
		 */
		@Test
		void aFullyCyclicGraphParksEveryNodeAtTheLayoutOffset() {
			Map<String, Object> graph = Json.readMap("{\"nodes\":["
					+ "{\"id\":\"a\",\"data\":{\"type\":\"LLM\"}},"
					+ "{\"id\":\"b\",\"data\":{\"type\":\"LLM\"}}],"
					+ "\"edges\":[{\"source\":\"a\",\"target\":\"b\"},{\"source\":\"b\",\"target\":\"a\"}],\"global_config\":{}}");
			WorkflowEngine engine = new AdminEngine();
			TopLevelLayout.layout(Graphs.nodes(graph), Graphs.edges(graph), engine);
			int offset = (int) engine.layoutXOffset();
			for (Map<String, Object> node : Graphs.nodes(graph)) {
				assertEquals(offset, ((Map<?, ?>) node.get("position")).get("x"), "node " + node.get("id"));
			}
		}

		/**
		 * 溢出深度<b>不等于 0</b> 的那一支（任务 8 审查的 MEDIUM 项）：上面那条纯环图的溢出深度本来就是 0，
		 * "停 depth 0"与"停 max+1"在那里没有区别，所以杀不掉那两个变异。这里再造一张图：一条
		 * {@code Start → LLM} 能到（深度 1），另有一条 {@code a↔b} 互指的环到不了——溢出深度 = 1 + 1 = 2，
		 * 环上两个节点的 {@code x} 落在 {@code offset + 2 × step} 上。变异（到不了的节点停 depth 0）会挂在这里。
		 */
		@Test
		void unreachableNodesParkOneStepDeeperThanTheDeepestReachableNode() {
			Map<String, Object> graph = Json.readMap("{\"nodes\":["
					+ "{\"id\":\"Start_a1b2\",\"data\":{\"type\":\"Start\"}},"
					+ "{\"id\":\"LLM_c3d4\",\"data\":{\"type\":\"LLM\"}},"
					+ "{\"id\":\"a\",\"data\":{\"type\":\"LLM\"}},"
					+ "{\"id\":\"b\",\"data\":{\"type\":\"LLM\"}}],"
					+ "\"edges\":[{\"source\":\"Start_a1b2\",\"target\":\"LLM_c3d4\"},"
					+ "{\"source\":\"a\",\"target\":\"b\"},{\"source\":\"b\",\"target\":\"a\"}],\"global_config\":{}}");
			WorkflowEngine engine = new AdminEngine();
			TopLevelLayout.layout(Graphs.nodes(graph), Graphs.edges(graph), engine);
			// 到得了的：Start 深度 0、LLM 深度 1；到不了的：环上 a/b 停在溢出深度 2
			Map<String, Integer> expectedX = Map.of("Start_a1b2",
					(int) engine.layoutXOffset(), "LLM_c3d4",
					(int) (engine.layoutXOffset() + engine.layoutXStep()), "a",
					(int) (engine.layoutXOffset() + 2 * engine.layoutXStep()), "b",
					(int) (engine.layoutXOffset() + 2 * engine.layoutXStep()));
			for (Map<String, Object> node : Graphs.nodes(graph)) {
				String id = String.valueOf(node.get("id"));
				assertEquals(expectedX.get(id), ((Map<?, ?>) node.get("position")).get("x"), "node " + id);
			}
		}
	}

	@Nested
	class Upstream {

		private final DifyTestEngine engine = new DifyTestEngine();

		/**
		 * 去重：重复的四元组只留一条，边 id 由四元组拼出。上游那条经端到端的假模型（{@code generate_workflow_graph}）
		 * 断言同一件事；这里用同形的内部夹具直接驱动 {@link GraphPostprocessor#postprocess}。
		 * @see test_runner.py:2772 test_postprocess_dedupes_repeated_edges
		 */
		@Test
		void repeatedEdgesAreDedupedAndIdsFollowTheHandles() {
			// 上游的夹具只写 source / target、两个 handle 都缺（{@code _fill_edge_defaults} 会补成
			// "source" / "target"）；{@code Graphs.edge} 会预置 targetHandle，所以这里按上游的写法手工建边。
			Map<String, Object> graph = Graphs.graph(
					List.of(Graphs.node("node1", "start", "{}"), Graphs.node("node2", "end", "{}")),
					new ArrayList<>(List.of(
							Json.readMap("{\"source\":\"node1\",\"target\":\"node2\"}"),
							Json.readMap("{\"source\":\"node1\",\"target\":\"node2\"}"))));
			GraphPostprocessor.postprocess(graph, engine);
			List<Map<String, Object>> edges = Graphs.edges(graph);
			assertEquals(1, edges.size());
			// Dify 的键用 _fill_edge_defaults 补完后的值：没有 handle 就是 "source" / "target"（runner.py:1944-1946）
			// ——注意这与 admin 不同：admin 的 qualifyHandle 把默认 handle 换成节点 id（上一条 admin 用例钉的就是那个）。
			assertEquals("node1-source-node2-target", edges.get(0).get("id"));
		}

		/**
		 * 不可归位的分支 handle 不会被猜：后处理之后仍然留在边上，由结构校验报成
		 * {@code INVALID_BRANCH_HANDLE} 并点名节点。上游那条经端到端断言同一件事。
		 * @see test_runner.py:6751 test_an_unrepairable_branch_handle_is_an_invalid_branch_handle_error_naming_the_node
		 */
		@Test
		void undeclaredHandleSurvivesPostprocessAndIsReported() {
			Map<String, Object> branch = Graphs.node("node2", "if-else",
					"{\"cases\":[{\"case_id\":\"true\",\"logical_operator\":\"and\",\"conditions\":[]}]}");
			Map<String, Object> graph = Graphs.graph(
					List.of(Graphs.node("node1", "start", "{}"), branch, Graphs.node("node6", "end", "{}")),
					List.of(Graphs.edge("node1", "node2", null), Graphs.edge("node2", "node6", "pass"),
							Graphs.edge("node2", "node6", "fail")));
			GraphPostprocessor.postprocess(graph, engine);
			List<GenerateError> errors = StructureValidator.validate(graph, engine, null);
			List<GenerateError> branchErrors = errors.stream()
				.filter(e -> e.code() == ErrorCode.INVALID_BRANCH_HANDLE)
				.toList();
			assertEquals(2, branchErrors.size());
			assertTrue(branchErrors.stream().allMatch(e -> "node2".equals(e.nodeId())));
			assertTrue(branchErrors.get(0).detail().contains("'pass'"));
			assertTrue(branchErrors.get(0).detail().contains("['true', 'false']"));
		}
	}

	/*
	 * 未移植说明：上游 {@code test_postprocess_dedupes_repeated_edges}（2772）本体经
	 * {@code generate_workflow_graph} 端到端（要假模型），所以按计划 4a 的 Global Constraints 抽成上面那条同形断言；
	 * 另一条 {@code test_an_unrepairable_branch_handle_is_an_invalid_branch_handle_error_naming_the_node}（6751）
	 * 本身直接调 {@code _validate_structure}，两条断言都已搬过来（未声明 handle 被报出、节点被点名），只是夹具换成
	 * 内部形状、并在前面多跑一次 {@code postprocess}（上游那条是在后处理之后才校验的）。
	 */

}
