package com.alibaba.cloud.ai.studio.generator.generator.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.alibaba.cloud.ai.studio.generator.admin.AdminEngine;
import com.alibaba.cloud.ai.studio.generator.generator.Json;
import com.alibaba.cloud.ai.studio.generator.generator.Graphs;
import com.alibaba.cloud.ai.studio.generator.generator.engine.DifyTestEngine;
import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;
import com.alibaba.cloud.ai.studio.generator.generator.planner.PlanParsing;

/**
 * {@link GraphAssembler} 的测试。
 *
 * <p>
 * {@code @Nested Admin} 是计划 Step 1 给出的两条用户用例（断言照计划原文），期望值已由真实 {@link AdminEngine}
 * 实跑核对；{@code @Nested Upstream} 是计划列出的三条上游用例（{@code DifyTestEngine}，断言照搬，
 * 每条的 {@code @see} 写上游行号）。
 *
 * <p>
 * <b>未移植清单</b>（计划正文列出、因为是 refine 专用而未移植；本类的 {@code assemble} 没有
 * {@code existing_by_id} / {@code existing_edges} 两个参数）：
 * <ul>
 * <li>{@code test_kept_child_without_planned_parent_recovers_containment}（test_runner.py:2031）——从上一轮草稿
 * 里搬 {@code action == "keep"} 的节点并复原 {@code parentId}。</li>
 * <li>{@code test_kept_node_with_removed_container_sheds_stale_markers}（test_runner.py:2065）——同上，反向情形。</li>
 * <li>{@code test_refine_entry_edge_keeps_existing_target_over_plan_order}（test_runner.py:2092）——容器的入口边
 * 保持上一轮草稿里的靶点。</li>
 * </ul>
 * 另外 {@code test_llm_reasoning_default_applies_only_to_new_nodes}（test_runner.py:1961）虽在
 * {@code TestAssembleParallelGraph} 里，但它按 {@code action} 参数化（{@code add} / {@code keep} /
 * {@code update}）并断言 {@code reasoning_format} 的缺省——那是 refine 上下文里的行为，且 admin 的 LLM
 * {@code node_param} 没有这个键（{@code AdminNodeChecks.NODE_PARAM_KEYS} 的 LLM 键集合里没有
 * {@code reasoning_format}，上游用的 pydantic {@code LLMNodeData} 在 admin 侧没有对应物）。
 *
 * @see runner.py:1718-1859 _assemble_parallel_graph
 */
class GraphAssemblerTest {

	// —— 计划正文 Step 1 的 Admin 用例 ——

	@Nested
	class Admin {

		private final AdminEngine engine = new AdminEngine();

		private Map<String, Object> plan() {
			return Json.readMap("{\"nodes\":[{\"id\":\"node1\",\"node_type\":\"Start\",\"label\":\"Start\",\"purpose\":\"Collect the city.\"},"
					+ "{\"id\":\"node2\",\"node_type\":\"LLM\",\"label\":\"Recommend\",\"purpose\":\"Recommend three attractions.\"},"
					+ "{\"id\":\"node3\",\"node_type\":\"End\",\"label\":\"Done\",\"purpose\":\"Publish the answer.\"}],"
					+ "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"},{\"source\":\"node2\",\"target\":\"node3\"}]}");
		}

		/**
		 * 计划 Step 1 的 {@code configsBecomeAdminNodes}：config 里的 {@code type} / {@code title} 被丢弃
		 * （用计划的 label / node_type），{@code node_param} 等内容原样进 {@code data}；包装层类型是
		 * {@code "custom"}；计划边原样搬，{@code sourceHandle} 缺省（装配阶段不补边默认值）。
		 */
		@Test
		void configsBecomeAdminNodes() {
			Map<String, Object> graph = GraphAssembler.assemble(PlanParsing.planNodes(plan()),
					PlanParsing.planEdges(plan()),
					Map.of("node1",
							Json.readMap("{\"input_params\":[],\"output_params\":[{\"key\":\"city\",\"type\":\"String\"}],\"node_param\":{}}"),
							"node2",
							Json.readMap("{\"input_params\":[],\"output_params\":[],\"node_param\":{\"sys_prompt_content\":\"s\",\"prompt_content\":\"p\"},\"type\":\"LLM\",\"title\":\"x\"}"),
							"node3",
							Json.readMap("{\"input_params\":[],\"output_params\":[],\"node_param\":{\"output_type\":\"text\",\"text_template\":\"t\"}}")),
					engine);
			List<Map<String, Object>> nodes = Graphs.nodes(graph);
			assertEquals(List.of("node1", "node2", "node3"), Graphs.ids(nodes));
			assertEquals("Start", Graphs.data(nodes.get(0)).get("type"));
			assertEquals("Start", Graphs.data(nodes.get(0)).get("title"));
			assertEquals("Collect the city.", Graphs.data(nodes.get(0)).get("desc"));
			assertEquals(
					Json.readMap("{\"type\":\"LLM\",\"title\":\"Recommend\",\"desc\":\"Recommend three attractions.\",\"selected\":false,"
							+ "\"input_params\":[],\"output_params\":[],"
							+ "\"node_param\":{\"sys_prompt_content\":\"s\",\"prompt_content\":\"p\"}}"),
					Graphs.data(nodes.get(1)));
			assertEquals("node1", nodes.get(0).get("id"));
			assertEquals("custom", nodes.get(0).get("type"));
			assertEquals(List.of("node1|null|node2", "node2|null|node3"), Graphs.endpoints(Graphs.edges(graph)));
		}

		/**
		 * 审查 Low-1 的钉子：配置里带来的 {@code selected} 必须被丢掉（四个共享键之一），
		 * 节点 {@code data} 里的 {@code selected} 只能是引擎默认值的 {@code false}——
		 * 缺了这条，"pop 掉 selected" 的变异在整套测试下存活。
		 */
		@Test
		void aConfigsSelectedKeyIsDropped() {
			Map<String, Object> graph = GraphAssembler.assemble(PlanParsing.planNodes(plan()),
					PlanParsing.planEdges(plan()),
					Map.of("node1", Json.readMap("{\"selected\":true,\"input_params\":[]}"),
							"node2", Json.readMap("{\"selected\":true,\"node_param\":{\"prompt_content\":\"p\"}}"),
							"node3", Json.readMap("{\"selected\":true,\"node_param\":{\"output_type\":\"text\"}}")),
					engine);
			for (Map<String, Object> node : Graphs.nodes(graph)) {
				assertEquals(Boolean.FALSE, Graphs.data(node).get("selected"), String.valueOf(node.get("id")));
			}
		}

		/**
		 * 计划 Step 1 的 {@code containersGetStartAndEndMarkersAndTheirEdges}：容器的起始与结束标记都合成
		 * （admin 与 Dify 的差异，见 {@link GraphAssembler} 的类注释）；合成的入口边与结束边插在"计划里指向该容器的
		 * 那条边之后"。
		 */
		@Test
		void containersGetStartAndEndMarkersAndTheirEdges() {
			Map<String, Object> plan = Json.readMap("{\"nodes\":[{\"id\":\"node1\",\"node_type\":\"Start\",\"label\":\"s\",\"purpose\":\"p\"},"
					+ "{\"id\":\"node5\",\"node_type\":\"Iterator\",\"label\":\"loop\",\"purpose\":\"p\"},"
					+ "{\"id\":\"node6\",\"node_type\":\"LLM\",\"label\":\"c\",\"purpose\":\"p\",\"parent\":\"loop\"},"
					+ "{\"id\":\"node3\",\"node_type\":\"End\",\"label\":\"e\",\"purpose\":\"p\"}],"
					+ "\"edges\":[{\"source\":\"node1\",\"target\":\"node5\"},{\"source\":\"node5\",\"target\":\"node3\"}]}");
			Map<String, Map<String, Object>> configs = Map.of("node1", Json.readMap("{}"), "node5",
					Json.readMap("{\"node_param\":{\"iterator_type\":\"byArray\"}}"),
					"node6", Json.readMap("{\"node_param\":{\"prompt_content\":\"x\"}}"), "node3", Json.readMap("{}"));
			Map<String, Object> graph = GraphAssembler.assemble(PlanParsing.planNodes(plan),
					PlanParsing.planEdges(plan), configs, engine);
			assertEquals(List.of("node1", "node5", "node5start", "node6", "node5end", "node3"),
					Graphs.ids(Graphs.nodes(graph)));
			assertEquals("node5", Graphs.nodes(graph).get(3).get("parentId"));
			assertEquals("IteratorStart", Graphs.data(Graphs.nodes(graph).get(2)).get("type"));
			assertEquals("IteratorEnd", Graphs.data(Graphs.nodes(graph).get(4)).get("type"));
			assertEquals(List.of("node1|null|node5", "node5start|null|node6", "node6|null|node5end", "node5|null|node3"),
					Graphs.endpoints(Graphs.edges(graph)));
		}

		/** 容器内已有计划出边的子节点不再补到结束标记的边（admin 追加规则的另一半）。 */
		@Test
		void childrenWithPlannedOutEdgesAreNotWiredToTheEndMarker() {
			Map<String, Object> plan = Json.readMap("{\"nodes\":[{\"id\":\"node5\",\"node_type\":\"Iterator\",\"label\":\"loop\",\"purpose\":\"p\"},"
					+ "{\"id\":\"node6\",\"node_type\":\"LLM\",\"label\":\"c\",\"purpose\":\"p\",\"parent\":\"loop\"},"
					+ "{\"id\":\"node7\",\"node_type\":\"LLM\",\"label\":\"d\",\"purpose\":\"p\",\"parent\":\"loop\"},"
					+ "{\"id\":\"node3\",\"node_type\":\"End\",\"label\":\"e\",\"purpose\":\"p\"}],"
					+ "\"edges\":[{\"source\":\"node5\",\"target\":\"node3\"},{\"source\":\"node6\",\"target\":\"node7\"}]}");
			Map<String, Map<String, Object>> configs = Map.of("node5", Json.readMap("{\"node_param\":{\"iterator_type\":\"byArray\"}}"),
					"node6", Json.readMap("{\"node_param\":{\"prompt_content\":\"x\"}}"),
					"node7", Json.readMap("{\"node_param\":{\"prompt_content\":\"y\"}}"), "node3", Json.readMap("{}"));
			Map<String, Object> graph = GraphAssembler.assemble(PlanParsing.planNodes(plan),
					PlanParsing.planEdges(plan), configs, engine);
			// node6 在计划里有出边（→ node7），因此只有 node7 补到结束标记；没有计划边进入的容器，
			// 它的入口边与结束边追加在全部计划边之后
			assertEquals(List.of("node5|null|node3", "node6|null|node7", "node5start|null|node6",
					"node7|null|node5end"), Graphs.endpoints(Graphs.edges(graph)));
		}

		/** 计划里已有以起始标记为源的边时不重复合成入口边（runner.py:1851-1857 的 {@code start_id in planned_sources}）。 */
		@Test
		void aPlannedEntryEdgeSuppressesTheSynthesizedOne() {
			Map<String, Object> plan = Json.readMap("{\"nodes\":[{\"id\":\"node5\",\"node_type\":\"Iterator\",\"label\":\"loop\",\"purpose\":\"p\"},"
					+ "{\"id\":\"node6\",\"node_type\":\"LLM\",\"label\":\"c\",\"purpose\":\"p\",\"parent\":\"loop\"},"
					+ "{\"id\":\"node3\",\"node_type\":\"End\",\"label\":\"e\",\"purpose\":\"p\"}],"
					+ "\"edges\":[{\"source\":\"node5start\",\"target\":\"node6\"},{\"source\":\"node5\",\"target\":\"node3\"}]}");
			Map<String, Map<String, Object>> configs = Map.of("node5", Json.readMap("{\"node_param\":{\"iterator_type\":\"byArray\"}}"),
					"node6", Json.readMap("{\"node_param\":{\"prompt_content\":\"x\"}}"), "node3", Json.readMap("{}"));
			Map<String, Object> graph = GraphAssembler.assemble(PlanParsing.planNodes(plan),
					PlanParsing.planEdges(plan), configs, engine);
			assertEquals(3, Graphs.edges(graph).size());
			assertEquals(List.of("node5start|null|node6", "node5|null|node3", "node6|null|node5end"),
					Graphs.endpoints(Graphs.edges(graph)));
		}

		/** 容器没有子节点时不合成任何标记（也没有入口边可接）。 */
		@Test
		void emptyContainersGetNoMarkers() {
			Map<String, Object> plan = Json.readMap(
					"{\"nodes\":[{\"id\":\"node5\",\"node_type\":\"Parallel\",\"label\":\"p\",\"purpose\":\"p\"}],\"edges\":[]}");
			Map<String, Map<String, Object>> configs = Map.of("node5", Json.readMap("{}"));
			Map<String, Object> graph = GraphAssembler.assemble(PlanParsing.planNodes(plan),
					PlanParsing.planEdges(plan), configs, engine);
			assertEquals(List.of("node5"), Graphs.ids(Graphs.nodes(graph)));
			assertEquals(List.of(), Graphs.endpoints(Graphs.edges(graph)));
		}

	}

	// —— 上游用例（DifyTestEngine，断言照搬） ——

	@Nested
	class Upstream {

		private final WorkflowEngine engine = new DifyTestEngine();

		/**
		 * {@code test_loop_children_are_stamped_and_wired_to_loop_start}（test_runner.py:1993-2011）：容器子节点
		 * 的 {@code parentId} 与印盖、标记节点的 {@code data.type}、合成的入口边。断言按上游；admin 的容器子节点
		 * 用引擎自己的印章（Dify 是 {@code isInLoop} / {@code loop_id}），故这里不断言印章内容。
		 */
		@Test
		void loopChildrenAreStampedAndWiredToLoopStart() {
			List<Map<String, Object>> planNodes = List.of(
					Json.readMap("{\"id\":\"node1\",\"label\":\"Retry Loop\",\"node_type\":\"loop\",\"purpose\":\"x\"}"),
					Json.readMap("{\"id\":\"node2\",\"label\":\"Step\",\"node_type\":\"llm\",\"purpose\":\"x\",\"parent\":\"Retry Loop\"}"));
			Map<String, Object> graph = GraphAssembler.assemble(planNodes, List.of(),
					Map.of("node1", new java.util.LinkedHashMap<>(), "node2", new java.util.LinkedHashMap<>()), engine);
			Map<String, Object> child = nodeById(graph, "node2");
			assertEquals("node1", child.get("parentId"));
			Map<String, Object> loopStart = nodeById(graph, "node1start");
			assertEquals("loop-start", Graphs.data(loopStart).get("type"));
			assertEquals(List.of("node1start|null|node2"), Graphs.endpoints(Graphs.edges(graph)));
		}

		/**
		 * {@code test_planned_edge_handles_are_copied_to_graph_edges}（test_runner.py:2014-2029）：计划边里的
		 * {@code source_handle} / {@code target_handle} 两种写法都照搬到边的 {@code sourceHandle} /
		 * {@code targetHandle}。
		 */
		@Test
		void plannedEdgeHandlesAreCopiedToGraphEdges() {
			List<Map<String, Object>> planNodes = List.of(
					Json.readMap("{\"id\":\"node1\",\"label\":\"Branch\",\"node_type\":\"if-else\",\"purpose\":\"x\"}"),
					Json.readMap("{\"id\":\"node2\",\"label\":\"Then\",\"node_type\":\"llm\",\"purpose\":\"x\"}"));
			List<Map<String, Object>> planEdges = List.of(Json.readMap(
					"{\"source\":\"node1\",\"target\":\"node2\",\"source_handle\":\"case1\",\"target_handle\":\"target\"}"));
			Map<String, Object> graph = GraphAssembler.assemble(planNodes, planEdges,
					Map.of("node1", new java.util.LinkedHashMap<>(), "node2", new java.util.LinkedHashMap<>()), engine);
			Map<String, Object> edge = Graphs.edges(graph).get(0);
			assertEquals("case1", edge.get("sourceHandle"));
			assertEquals("target", edge.get("targetHandle"));
		}

		/** 上游用 camelCase 写 handle 的等价分支（runner.py:1836-1837 的 {@code or} 两侧）。 */
		@Test
		void camelCaseHandlesAreAlsoCopied() {
			List<Map<String, Object>> planNodes = List.of(
					Json.readMap("{\"id\":\"node1\",\"label\":\"Branch\",\"node_type\":\"if-else\",\"purpose\":\"x\"}"),
					Json.readMap("{\"id\":\"node2\",\"label\":\"Then\",\"node_type\":\"llm\",\"purpose\":\"x\"}"));
			List<Map<String, Object>> planEdges = List.of(Json.readMap(
					"{\"source\":\"node1\",\"target\":\"node2\",\"sourceHandle\":\"case1\",\"targetHandle\":\"target\"}"));
			Map<String, Object> graph = GraphAssembler.assemble(planNodes, planEdges,
					Map.of("node1", new java.util.LinkedHashMap<>(), "node2", new java.util.LinkedHashMap<>()), engine);
			Map<String, Object> edge = Graphs.edges(graph).get(0);
			assertEquals("case1", edge.get("sourceHandle"));
			assertEquals("target", edge.get("targetHandle"));
		}

		/**
		 * {@code test_llm_reasoning_default_applies_only_to_new_nodes}（test_runner.py:1961-1991）的
		 * <b>装配侧等价断言</b>：计划里的 label / node_type / purpose 进 {@code data}，而 config 里的
		 * {@code reasoning_format}（以及共享四键）一律照搬——Dify 的 {@code separated} 缺省只在 refine 上下文
		 * （{@code existing is None} 的 {@code action == "add"} 分支）里出现，本移植没有 refine。
		 */
		@Test
		void llmConfigIsCopiedWithoutADifyReasoningDefault() {
			Map<String, Object> config = Json.readMap(
					"{\"model\":{\"provider\":\"deepseek\",\"name\":\"deepseek-v4-pro\",\"mode\":\"chat\",\"completion_params\":{}},"
							+ "\"prompt_template\":[{\"role\":\"user\",\"text\":\"x\"}],\"context\":{\"enabled\":false}}");
			Map<String, Object> graph = GraphAssembler.assemble(
					List.of(Json.readMap("{\"id\":\"report\",\"node_type\":\"llm\",\"label\":\"Report\",\"purpose\":\"\"}")),
					List.of(), Map.of("report", config), engine);
			Map<String, Object> data = Graphs.data(Graphs.nodes(graph).get(0));
			assertEquals("llm", data.get("type"));
			assertEquals("Report", data.get("title"));
			assertEquals("", data.get("desc"));
			assertEquals(config.get("model"), data.get("model"));
			// 装配阶段不盖 selected（AdminNodeShape.fillNodeDefaults 在 GraphPostprocessor 里补）
			assertEquals(false, data.containsKey("selected"));
			assertEquals(false, data.containsKey("reasoning_format"));
		}

		private Map<String, Object> nodeById(Map<String, Object> graph, String id) {
			for (Map<String, Object> node : Graphs.nodes(graph)) {
				if (id.equals(node.get("id"))) {
					return node;
				}
			}
			throw new AssertionError("no node " + id);
		}

	}

}
