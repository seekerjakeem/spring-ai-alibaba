package com.alibaba.cloud.ai.studio.generator.generator.planner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.alibaba.cloud.ai.studio.generator.generator.Json;
import com.alibaba.cloud.ai.studio.generator.generator.PlanEvent;
import com.alibaba.cloud.ai.studio.generator.generator.engine.DifyTestEngine;
import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;

/**
 * {@link PlanParsing} 的测试。两个嵌套类：
 * <ul>
 * <li>{@code Upstream}——Dify 上游 {@code TestPlanDeclaredNodeOutputs} 的直调移植
 * （test_runner.py:1311-1327，直调 {@code _parse_node_outputs}；{@code DifyTestEngine} 提供可声明输出的类型词表）。</li>
 * <li>{@code Admin}——计划事件、start 输入、plan 节点/边的取法的钉子。</li>
 * </ul>
 */
class PlanParsingTest {

	private static final WorkflowEngine DIFY = new DifyTestEngine();

	/** 上游 {@code TestPlanDeclaredNodeOutputs._PLAN_NODES}（test_runner.py:1303-1309）。 */
	private static final List<Map<String, Object>> PLAN_NODES = List.of(
			Map.of("id", "node1", "node_type", "start"),
			Map.of("id", "node2", "node_type", "code"),
			Map.of("id", "node3", "node_type", "end"),
			Map.of("id", "node4", "node_type", "parameter-extractor"),
			Map.of("id", "node5", "node_type", "http-request"));

	@Nested
	class Upstream {

		/** :1311-1315 {@code test_a_type_with_fixed_outputs_may_not_redeclare_them}。 */
		@Test
		void aTypeWithFixedOutputsMayNotRedeclareThem() {
			// http-request 恒暴露 body / status_code / headers / files；end 也没有自声明输出——声明了不作数
			assertEquals(Map.of(), PlanParsing.parseNodeOutputs(
					Map.of("node5", List.of("response"), "node3", List.of("result")), PLAN_NODES, DIFY));
		}

		/** :1317-1318 {@code test_an_unplanned_node_id_is_dropped}。 */
		@Test
		void anUnplannedNodeIdIsDropped() {
			assertEquals(Map.of(),
					PlanParsing.parseNodeOutputs(Map.of("nodeX", List.of("whatever")), PLAN_NODES, DIFY));
		}

		/** :1321-1327 {@code test_a_name_the_reference_grammar_rejects_is_dropped}（6 组参数）。 */
		@ParameterizedTest
		@ValueSource(strings = { "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx", "slides-json", "slides json", "2slides", "a.b",
				"-" })
		void aNameTheReferenceGrammarRejectsIsDropped(String unreferenceable) {
			assertEquals(Map.of("node2", List.of("ok")), PlanParsing.parseNodeOutputs(
					Map.of("node2", List.of(unreferenceable, "ok")), PLAN_NODES, DIFY));
		}

	}

	@Nested
	class Admin {

		/** 计划给的钉子：计划事件只带 label / node_type / purpose（不漏 id），appName 去首尾空白，空 variable 丢弃。 */
		@Test
		void planEventCarriesThePlanWithoutLeakingIds() {
			Map<String, Object> plan = Json.readMap("{\"title\":\"T\",\"description\":\"D\",\"app_name\":\" N \","
					+ "\"icon\":\"📍\",\"nodes\":[{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"Start\",\"purpose\":\"p\"}],"
					+ "\"start_inputs\":[{\"variable\":\"city\",\"label\":\"City\",\"type\":\"String\"},{\"variable\":\"  \"}]}");
			List<Map<String, Object>> nodes = PlanParsing.planNodes(plan);
			PlanEvent event = PlanParsing.buildPlanEvent(plan, nodes, PlanParsing.startInputs(plan));
			assertEquals("T", event.title());
			assertEquals("D", event.description());
			assertEquals("N", event.appName());
			assertEquals("📍", event.icon());
			assertEquals(Json.read("[{\"label\":\"Start\",\"node_type\":\"Start\",\"purpose\":\"p\"}]"),
					Json.read(Json.write(event.nodes())));
			assertEquals(1, event.startInputs().size());
		}

		/** {@code planNodes}：nodes 是列表就原样返回（同一个对象），否则空列表。 */
		@Test
		void planNodesReturnsTheListAsIsAndEmptyOtherwise() {
			Map<String, Object> withNodes = Json.readMap("{\"nodes\":[{\"id\":\"node1\",\"node_type\":\"Start\"}]}");
			assertSame(withNodes.get("nodes"), PlanParsing.planNodes(withNodes));
			assertEquals(List.of(), PlanParsing.planNodes(Json.readMap("{\"title\":\"T\"}")));
			assertEquals(List.of(), PlanParsing.planNodes(Json.readMap("{\"nodes\":\"node1\"}")));
		}

		/** runner.py:819 {@code plan_edges}：只要 dict 项，其余丢掉；没有 edges 键为空。 */
		@Test
		void planEdgesKeepsOnlyTheDictEntries() {
			Map<String, Object> plan = Json.readMap(
					"{\"edges\":[{\"source\":\"a\",\"target\":\"b\"},7,null,{\"source\":\"b\"}]}");
			assertEquals(List.of(Json.readMap("{\"source\":\"a\",\"target\":\"b\"}"), Json.readMap("{\"source\":\"b\"}")),
					PlanParsing.planEdges(plan));
			assertEquals(List.of(), PlanParsing.planEdges(Json.readMap("{\"title\":\"T\"}")));
			assertEquals(List.of(), PlanParsing.planEdges(Json.readMap("{\"edges\":\"a->b\"}")));
		}

	}

}
