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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.alibaba.cloud.ai.studio.generator.generator.Graphs;
import com.alibaba.cloud.ai.studio.generator.generator.Json;
import com.alibaba.cloud.ai.studio.generator.admin.AdminEngine;
import com.alibaba.cloud.ai.studio.generator.generator.engine.DifyTestEngine;

/**
 * {@link TopLevelLayout} 由移植的上游测试钉住（方法名保持上游原名；dify/api/tests/unit_tests/services/
 * workflow_generation/test_runner.py 的 {@code TestWorkflowGeneratorLayeredLayout}，行号写在各方法注释里），
 * 位置常量取自 {@link DifyTestEngine}（80 / 320 / 280 / 160）。
 *
 * <p>
 * <b>未移植清单</b>：{@code test_postprocess_lays_out_nodes_left_to_right_regardless_of_input}
 * （test_runner.py:2710-2770）端到端、需要假模型（{@code WorkflowGenerator.generate_workflow_graph} +
 * {@code _GraphFixtureModel}），其布局部分已由下面五条覆盖。
 *
 * <p>
 * 数值断言按上游原样（{@code <} / {@code ==} / {@code >} / {@code !=}）取 {@code Number.doubleValue()} 比较
 * （控制者补充 B：不比整张 map，避免把装箱问题引进上游用例）。
 */
class TopLevelLayoutTest {

	/** 上游测试（Dify 引擎的测试语义）：{@code TestWorkflowGeneratorLayeredLayout}，test_runner.py:5006-5112。 */
	@Nested
	class Upstream {

		private final DifyTestEngine engine = new DifyTestEngine();

		/** 上游 {@code _node}（test_runner.py:5006-5008）：没有 {@code position} 键。 */
		private static Map<String, Object> node(String id, String type) {
			Map<String, Object> data = new LinkedHashMap<>();
			data.put("type", type);
			data.put("title", id);
			Map<String, Object> node = new LinkedHashMap<>();
			node.put("id", id);
			node.put("type", "custom");
			node.put("data", data);
			return node;
		}

		/** 上游 {@code {"source": ..., "target": ...}} 的边字面量。 */
		private static Map<String, Object> edge(String source, String target) {
			Map<String, Object> edge = new LinkedHashMap<>();
			edge.put("source", source);
			edge.put("target", target);
			return edge;
		}

		/** 上游 {@code pos = {n["id"]: n["position"] for n in nodes}}。 */
		private static Map<String, Map<String, Object>> positions(List<Map<String, Object>> nodes) {
			Map<String, Map<String, Object>> pos = new LinkedHashMap<>();
			for (Map<String, Object> node : nodes) {
				@SuppressWarnings("unchecked")
				Map<String, Object> position = (Map<String, Object>) node.get("position");
				pos.put((String) node.get("id"), position);
			}
			return pos;
		}

		/** 上游断言取数值比较；坐标是装箱裁决里的 {@link Number}，用 {@code doubleValue()}。 */
		private static double x(Map<String, Map<String, Object>> pos, String id) {
			return ((Number) pos.get(id).get("x")).doubleValue();
		}

		/** 同 {@link #x}，取 y。 */
		private static double y(Map<String, Map<String, Object>> pos, String id) {
			return ((Number) pos.get(id).get("y")).doubleValue();
		}

		/** test_diamond_branches_share_a_column_in_separate_lanes（test_runner.py:5010-5032）。 */
		@Test
		void test_diamond_branches_share_a_column_in_separate_lanes() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(node("start", "start"), node("branch", "if-else"),
					node("a", "llm"), node("b", "llm"), node("join", "variable-aggregator")));
			List<Map<String, Object>> edges = List.of(edge("start", "branch"), edge("branch", "a"), edge("branch", "b"),
					edge("a", "join"), edge("b", "join"));

			TopLevelLayout.layout(nodes, edges, engine);

			Map<String, Map<String, Object>> pos = positions(nodes);
			assertTrue(x(pos, "start") < x(pos, "branch") && x(pos, "branch") < x(pos, "a")
					&& x(pos, "a") < x(pos, "join"));
			// The two arms share the column but not the lane.
			assertEquals(x(pos, "a"), x(pos, "b"));
			assertNotEquals(y(pos, "a"), y(pos, "b"));
		}

		/** test_out_of_order_node_array_still_flows_left_to_right（test_runner.py:5034-5049）。 */
		@Test
		void test_out_of_order_node_array_still_flows_left_to_right() {
			// Builder emitted the array end-first; topology must win.
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(node("end", "end"), node("middle", "llm"),
					node("start", "start")));
			List<Map<String, Object>> edges = List.of(edge("start", "middle"), edge("middle", "end"));

			TopLevelLayout.layout(nodes, edges, engine);

			Map<String, Map<String, Object>> pos = positions(nodes);
			assertTrue(x(pos, "start") < x(pos, "middle") && x(pos, "middle") < x(pos, "end"));
		}

		/** test_join_lands_right_of_its_deepest_branch（test_runner.py:5051-5070）。 */
		@Test
		void test_join_lands_right_of_its_deepest_branch() {
			// start → a → b → join, start → join: BFS depth would put join at 1;
			// longest-path layering must put it at 3.
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(node("start", "start"), node("a", "llm"),
					node("b", "llm"), node("join", "end")));
			List<Map<String, Object>> edges = List.of(edge("start", "a"), edge("a", "b"), edge("b", "join"),
					edge("start", "join"));

			TopLevelLayout.layout(nodes, edges, engine);

			Map<String, Map<String, Object>> pos = positions(nodes);
			assertTrue(x(pos, "join") > x(pos, "b") && x(pos, "b") > x(pos, "a") && x(pos, "a") > x(pos, "start"));
		}

		/** test_container_children_are_not_repositioned（test_runner.py:5072-5093）。 */
		@Test
		void test_container_children_are_not_repositioned() {
			Map<String, Object> innerPosition = new LinkedHashMap<>();
			innerPosition.put("x", 60.0);
			innerPosition.put("y", 78.0);
			Map<String, Object> inner = node("inner", "llm");
			inner.put("parentId", "iter");
			inner.put("position", innerPosition);
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(node("start", "start"), node("iter", "iteration"),
					inner, node("end", "end")));
			List<Map<String, Object>> edges = List.of(edge("start", "iter"), edge("iter", "end"));

			TopLevelLayout.layout(nodes, edges, engine);

			Map<String, Object> laidOut = nodes.stream().filter(n -> "inner".equals(n.get("id"))).findFirst()
					.orElseThrow();
			assertEquals(innerPosition, laidOut.get("position"));
		}

		/** test_cycle_members_are_parked_instead_of_hanging（test_runner.py:5095-5112）。 */
		@Test
		void test_cycle_members_are_parked_instead_of_hanging() {
			// A cycle must not hang the layout pass; its members get parked one
			// layer past the laid-out nodes (validation flags the cycle itself).
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(node("start", "start"), node("a", "llm"),
					node("b", "llm")));
			List<Map<String, Object>> edges = List.of(edge("start", "a"), edge("a", "b"), edge("b", "a"));

			TopLevelLayout.layout(nodes, edges, engine);

			for (Map<String, Object> node : nodes) {
				assertNotNull(node.get("position"));
			}
		}

	}

	/** admin 引擎下的位置期望（admin 常量 12 / 470 / 12 / 340；位置存 Integer，见计划 320）。 */
	@Nested
	class Admin {

		private final AdminEngine engine = new AdminEngine();

		@Test
		void diamondBranchesShareAColumnInSeparateLanes() {
			List<Map<String, Object>> nodes = new ArrayList<>(
					List.of(Graphs.node("Start_a1b2", "Start", "{}"), Graphs.node("LLM_c3d4", "LLM", "{}"),
							Graphs.node("Script_e5f6", "Script", "{}"), Graphs.node("End_g7h8", "End", "{}")));
			List<Map<String, Object>> edges = List.of(Graphs.edge("Start_a1b2", "LLM_c3d4", null),
					Graphs.edge("Start_a1b2", "Script_e5f6", null), Graphs.edge("LLM_c3d4", "End_g7h8", null),
					Graphs.edge("Script_e5f6", "End_g7h8", null));
			TopLevelLayout.layout(nodes, edges, engine);
			// 计划原文 942 是算术笔误，按 Dify 公式为 952（事实表 §2.3）：12 + 470 × 2。
			assertEquals(List.of(Json.read("{\"x\":12,\"y\":12}"), Json.read("{\"x\":482,\"y\":12}"),
					Json.read("{\"x\":482,\"y\":352}"), Json.read("{\"x\":952,\"y\":12}")),
					nodes.stream().map(n -> n.get("position")).toList());
		}

		@Test
		void containerChildrenKeepTheirOwnPositions() {
			List<Map<String, Object>> nodes = new ArrayList<>(
					List.of(Graphs.node("Iterator_107n", "Iterator", "{}"), Graphs.node("LLM_9V8G", "LLM", "{}")));
			nodes.get(0).put("position", Json.read("{\"x\":300,\"y\":200}"));
			nodes.get(1).put("parentId", "Iterator_107n");
			nodes.get(1).put("position", Json.read("{\"x\":805,\"y\":152}"));
			TopLevelLayout.layout(nodes, List.of(), engine);
			assertEquals(Json.read("{\"x\":12,\"y\":12}"), nodes.get(0).get("position"));
			assertEquals(Json.read("{\"x\":805,\"y\":152}"), nodes.get(1).get("position"));
		}

	}

}
