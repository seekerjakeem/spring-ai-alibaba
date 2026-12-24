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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.alibaba.cloud.ai.studio.generator.admin.AdminEngine;
import com.alibaba.cloud.ai.studio.generator.generator.Graphs;
import com.alibaba.cloud.ai.studio.generator.generator.engine.DifyTestEngine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link NodeIdSanitizer} 由两组测试钉住：{@code Upstream} 是四个上游测试的逐字移植（断言照搬、方法名保持上游
 * 原名），{@code Admin} 钉 admin 引擎形状下的行为。
 *
 * <p>
 * 上游来源：dify/api/tests/unit_tests/services/workflow_generation/test_runner.py 的
 * {@code test_collision_between_stripped_and_existing_id_gets_a_suffix}（4941-4966）、
 * {@code test_sanitizes_dots_and_spaces}（4968-4982）、
 * {@code test_id_with_no_valid_characters_gets_a_fallback}（4984-4996）、
 * {@code test_postprocess_graph_edges}（5649-5658）。行号是控制者补充 C 的校正范围（AST def→end_lineno）。
 *
 * <p>
 * <b>已知分歧（控制者补充 B；有意政策，不是疏漏）</b>：{@code NodeIdSanitizer} + Dify 引擎在"容器改名后标记节点
 * 是否跟随"上与 Dify 原函数 {@code _sanitize_node_ids} 不同。"标记节点跟随容器共享同尾"与"sourceHandle 以旧 id
 * 加下划线为前缀时改写前缀"都是 <b>admin 侧的形状要求</b>（设计稿 §9.5），经
 * {@code engine.generatorOwnedMarkerTypes()} / {@code engine.markerNodeId()} 注入；Dify 原函数对每个节点独立消毒
 * （runner.py:2782-2798）、不动 sourceHandle（2803-2817 只动 source/target/边 id）。实测：{@code node-5} 改成
 * {@code node5_2} 时 Dify 让 {@code node-5start} 独立变成 {@code node5start}，两者不再共享后缀；
 * {@code NodeIdSanitizer} 则让标记跟随容器。四个上游测试都不含标记节点与 sourceHandle，不受影响。
 *
 * <p>
 * <b>与计划正文的一处期望差异（控制者补充 A，实测修正）</b>：{@code takenIdIsNeverReused} 计划原文单断言期望
 * {@code Script_06jl}，与 admin 现行代码不符——真实 {@code AdminIdScheme.sanitize} 的唯一性在<b>完整 id</b> 上：
 * 跨类型占用（{@code LLM_080o} 占了后缀 080o）不触发重哈希、得 {@code Script_080o}；只有同类型占用
 * （{@code Script_080o}）才退到 {@code node2#1} 重哈希得 {@code Script_06jl}。本测试按实测写成两条断言；
 * {@code AdminIdScheme} 一字不改（计划 3 已闭合，由 {@code AdminIdSchemeTest} 钉住）。
 *
 * <p>
 * <b>无 {@code data.type} 的节点（控制者补充 C）</b>：{@code AdminIdScheme.sanitize} 对缺类型会 NPE
 * （{@code requireNonNull(nodeType)}，任务 1 审查记下的开放项），{@code NodeIdSanitizer} 对它退回 Dify 式剥字符
 * 路径；Admin 组的 {@code nodeWithoutDataTypeIsStrippedInsteadOfThrowing} 钉住"不抛、产出合法 id"。
 */
class NodeIdSanitizerTest {

	// —— Upstream：DifyTestEngine，断言照搬 ——

	@Nested
	class Upstream {

		private final DifyTestEngine engine = new DifyTestEngine();

		/** 上游 4941-4966。 */
		@Test
		void test_collision_between_stripped_and_existing_id_gets_a_suffix() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(
					Graphs.node("node1", "start", "{\"variables\":[]}"),
					Graphs.node("node-1", "llm",
							"{\"prompt_template\":[{\"role\":\"user\",\"text\":\"{{#node-1.text#}} and {{#node1.x#}}\"}]}")));
			List<Map<String, Object>> edges = new ArrayList<>(List.of(Graphs.edge("node1", "node-1", null)));
			edges.get(0).put("id", "e");

			NodeIdSanitizer.sanitize(nodes, edges, engine);

			List<String> ids = Graphs.ids(nodes);
			assertEquals(2, new LinkedHashSet<>(ids).size());
			assertEquals("node1", ids.get(0));
			String renamed = ids.get(1);
			assertNotEquals("node1", renamed);
			// Edge target follows the rename; references to the untouched sibling stay untouched.
			assertEquals(renamed, edges.get(0).get("target"));
			String text = (String) ((Map<?, ?>) ((List<?>) Graphs.data(nodes.get(1)).get("prompt_template")).get(0))
				.get("text");
			assertTrue(text.contains("{{#" + renamed + ".text#}}"));
			assertTrue(text.contains("{{#node1.x#}}"));
		}

		/** 上游 4968-4982。 */
		@Test
		void test_sanitizes_dots_and_spaces() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(
					Graphs.node("step.one", "start", "{\"variables\":[]}"),
					Graphs.node("step two", "llm",
							"{\"prompt_template\":[{\"role\":\"user\",\"text\":\"{{#step two.text#}}\"}]}")));
			List<Map<String, Object>> edges = new ArrayList<>(List.of(Graphs.edge("step.one", "step two", null)));
			edges.get(0).put("id", "e");

			NodeIdSanitizer.sanitize(nodes, edges, engine);

			assertEquals(List.of("stepone", "steptwo"), Graphs.ids(nodes));
			assertEquals("stepone", edges.get(0).get("source"));
			assertEquals("steptwo", edges.get(0).get("target"));
			String text = (String) ((Map<?, ?>) ((List<?>) Graphs.data(nodes.get(1)).get("prompt_template")).get(0))
				.get("text");
			assertTrue(text.contains("{{#steptwo.text#}}"));
		}

		/** 上游 4984-4996。 */
		@Test
		void test_id_with_no_valid_characters_gets_a_fallback() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(
					Graphs.node("节点", "start", "{\"variables\":[]}"),
					Graphs.node("node2", "end", "{\"outputs\":[]}")));
			List<Map<String, Object>> edges = new ArrayList<>(List.of(Graphs.edge("节点", "node2", null)));
			edges.get(0).put("id", "e");

			NodeIdSanitizer.sanitize(nodes, edges, engine);

			String newId = Graphs.id(nodes.get(0));
			assertFalse(newId.isEmpty());
			assertNotEquals("节点", newId);
			assertEquals(newId, edges.get(0).get("source"));
		}

		/** 上游 5649-5658（名字叫 postprocess，实际直接调 _sanitize_node_ids）。 */
		@Test
		void test_postprocess_graph_edges() {
			List<Map<String, Object>> nodes = new ArrayList<>(
					List.of(Graphs.node("sys", "start", null), Graphs.node("bad id", "llm", null)));
			List<Map<String, Object>> edges = new ArrayList<>(List.of(Graphs.edge("sys", "bad id", null)));
			edges.get(0).put("id", "edge_1");

			NodeIdSanitizer.sanitize(nodes, edges, engine);

			assertNotEquals("bad id", Graphs.id(nodes.get(1)));
		}

		/**
		 * 评审缺口 2（变异验证查出无钉）：dataIdFields 预趟按"旧 id 从长到短"逐对替换（事实表 D/§3.4 的 id-field
		 * follow 探针；runner.py:2815 从长到短）。实测真实 {@code _sanitize_node_ids}：合法 node5 先占位，
		 * {@code node-5} 剥字符撞车退到 node5_2、标记 {@code node-5start} 独立剥得 node5start（Dify 每节点独立消毒，
		 * 2782-2798），容器 {@code start_node_id} 得 node5start——若按插入序先替短的 node-5，它会被折成
		 * node5_2start。
		 */
		@Test
		void idFieldRewritePrefersTheLongestOldId() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(
					Graphs.node("node5", "start", "{\"variables\":[]}"),
					Graphs.node("node-5", "iteration",
							"{\"start_node_id\":\"node-5start\",\"iterator_type\":\"byArray\"}"),
					Graphs.node("node-5start", "iteration-start", "{\"parentId\":\"node-5\"}")));
			NodeIdSanitizer.sanitize(nodes, new ArrayList<>(), engine);
			assertEquals(List.of("node5", "node5_2", "node5start"), Graphs.ids(nodes));
			assertEquals("node5start", Graphs.data(nodes.get(1)).get("start_node_id"));
		}

	}

	// —— Admin：AdminEngine，计划的五条 + 控制者补充 A/C 的修正 ——

	@Nested
	class Admin {

		private final AdminEngine engine = new AdminEngine();

		@Test
		void plannerIdsBecomeTypePrefixedAndEverythingFollows() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(
					Graphs.node("node1", "Start", "{\"output_params\":[{\"key\":\"city\",\"type\":\"String\"}]}"),
					Graphs.node("node2", "LLM", "{\"node_param\":{\"prompt_content\":\"我想去 ${node1.city}\"}}"),
					Graphs.node("node3", "End",
							"{\"node_param\":{\"output_type\":\"text\",\"text_template\":\"${node2.output}\",\"json_params\":[]}}")));
			List<Map<String, Object>> edges = new ArrayList<>(
					List.of(Graphs.edge("node1", "node2", null), Graphs.edge("node2", "node3", null)));
			Map<String, String> idMap = NodeIdSanitizer.sanitize(nodes, edges, engine);
			assertEquals(Map.of("node1", "Start_115t", "node2", "LLM_080o", "node3", "End_0txk"), idMap);
			assertEquals(List.of("Start_115t", "LLM_080o", "End_0txk"), Graphs.ids(nodes));
			assertEquals(List.of("Start_115t|null|LLM_080o", "LLM_080o|null|End_0txk"), Graphs.endpoints(edges));
			assertEquals("我想去 ${Start_115t.city}",
					((Map<?, ?>) Graphs.data(nodes.get(1)).get("node_param")).get("prompt_content"));
			assertEquals("${LLM_080o.output}",
					((Map<?, ?>) Graphs.data(nodes.get(2)).get("node_param")).get("text_template"));
		}

		/**
		 * 控制者补充 A 的两条断言（实测真实 {@code AdminIdScheme.sanitize}，非模拟）：admin 的唯一性在完整 id 上，
		 * 4 位后缀跨类型重复是允许的，同类型占用才是重哈希路径的真实触发条件。
		 */
		@Test
		void takenIdIsNeverReused() {
			// (a) 跨类型占用：LLM_080o 占了后缀 080o，但 Script_080o ≠ LLM_080o，不冲突就不重哈希
			//（AdminIdScheme.java 117-133：只有 occupied.contains(candidate) 才退到 oldId#n）
			List<Map<String, Object>> nodes = new ArrayList<>(
					List.of(Graphs.node("LLM_080o", "LLM", "{}"), Graphs.node("node2", "Script", "{}")));
			assertEquals(Map.of("node2", "Script_080o"), NodeIdSanitizer.sanitize(nodes, new ArrayList<>(), engine));
			// (b) 同类型占用：候选 Script_080o 已被合法 id 占用 → 对 node2#1 重哈希 → Script_06jl
			List<Map<String, Object>> sameType = new ArrayList<>(
					List.of(Graphs.node("Script_080o", "Script", "{}"), Graphs.node("node2", "Script", "{}")));
			assertEquals(Map.of("node2", "Script_06jl"),
					NodeIdSanitizer.sanitize(sameType, new ArrayList<>(), engine));
		}

		@Test
		void containerMarkersFollowTheirContainersSuffix() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(
					Graphs.node("node5", "Iterator",
							"{\"input_params\":[{\"key\":\"cities\",\"value_from\":\"refer\",\"value\":\"${Start_x.cities}\"}],"
									+ "\"node_param\":{\"iterator_type\":\"byArray\"}}"),
					Graphs.node("node5start", "IteratorStart", "{}"),
					Graphs.node("node6", "VariableHandle",
							"{\"node_param\":{\"type\":\"template\",\"template_content\":\"${node5.cities} #${node5.index}\"}}"),
					Graphs.node("node5end", "IteratorEnd", "{}")));
			for (int i : new int[] { 1, 2, 3 }) {
				nodes.get(i).put("parentId", "node5");
			}
			List<Map<String, Object>> edges = new ArrayList<>(
					List.of(Graphs.edge("node5start", "node6", null), Graphs.edge("node6", "node5end", null)));
			NodeIdSanitizer.sanitize(nodes, edges, engine);
			assertEquals(List.of("Iterator_107n", "IteratorStart_107n", "VariableHandle_07n5", "IteratorEnd_107n"),
					Graphs.ids(nodes));
			assertEquals("Iterator_107n", nodes.get(2).get("parentId"));
			assertEquals("${Iterator_107n.cities} #${Iterator_107n.index}",
					((Map<?, ?>) Graphs.data(nodes.get(2)).get("node_param")).get("template_content"));
			assertEquals(List.of("IteratorStart_107n|null|VariableHandle_07n5", "VariableHandle_07n5|null|IteratorEnd_107n"),
					Graphs.endpoints(edges));
		}

		@Test
		void handlePrefixedWithTheOldIdIsRewritten() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(
					Graphs.node("node4", "Judge", "{\"node_param\":{\"branches\":[{\"id\":\"default\"},{\"id\":\"true\"}]}}"),
					Graphs.node("node7", "LLM", "{}")));
			List<Map<String, Object>> edges = new ArrayList<>(List.of(Graphs.edge("node4", "node7", "node4_true")));
			NodeIdSanitizer.sanitize(nodes, edges, engine);
			assertEquals(List.of("Judge_1w4g|Judge_1w4g_true|LLM_0u49"), Graphs.endpoints(edges));
		}

		@Test
		void validIdsAreLeftAlone() {
			List<Map<String, Object>> nodes = new ArrayList<>(
					List.of(Graphs.node("Start_Rzdf", "Start", "{}"),
							Graphs.node("LLM_9V8G", "LLM", "{\"node_param\":{\"prompt_content\":\"${Start_Rzdf.city}\"}}")));
			List<Map<String, Object>> edges = new ArrayList<>(List.of(Graphs.edge("Start_Rzdf", "LLM_9V8G", null)));
			assertTrue(NodeIdSanitizer.sanitize(nodes, edges, engine).isEmpty());
			assertEquals(List.of("Start_Rzdf", "LLM_9V8G"), Graphs.ids(nodes));
		}

		/**
		 * 控制者补充 C：节点没有 {@code data} / {@code data.type} 时 {@code AdminIdScheme.sanitize} 会 NPE
		 * （{@code requireNonNull(nodeType)}），NodeIdSanitizer 退回 Dify 式剥字符路径——不抛、产出合法 id
		 * （"bad id" 剥掉空格得 "badid"，全部落在 [a-zA-Z0-9_]）。
		 */
		@Test
		void nodeWithoutDataTypeIsStrippedInsteadOfThrowing() {
			Map<String, Object> bare = new LinkedHashMap<>();
			bare.put("id", "bad id");
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(bare));
			Map<String, String> idMap = NodeIdSanitizer.sanitize(nodes, new ArrayList<>(), engine);
			assertEquals(Map.of("bad id", "badid"), idMap);
			assertEquals("badid", bare.get("id"));
		}

		/**
		 * 评审缺口 1（变异验证查出无钉）：这钉住"每次调用从 1 起的 node_N 计数器"（runner.py:2781、2789-2790）——
		 * 同一 JVM 里连调两次 sanitize 都得 node_1、node_2（实测真实 {@code _sanitize_node_ids} 同此）；跨调用
		 * 共享计数器的变异会把第二次推到 node_3、node_4。
		 */
		@Test
		void typelessNodesStrippingToEmptyGetNodeNPerCall() {
			List<Map<String, Object>> first = new ArrayList<>(List.of(bare("###"), bare("@@@")));
			assertEquals(Map.of("###", "node_1", "@@@", "node_2"),
					NodeIdSanitizer.sanitize(first, new ArrayList<>(), engine));
			assertEquals(List.of("node_1", "node_2"), Graphs.ids(first));
			List<Map<String, Object>> second = new ArrayList<>(List.of(bare("###"), bare("@@@")));
			NodeIdSanitizer.sanitize(second, new ArrayList<>(), engine);
			assertEquals(List.of("node_1", "node_2"), Graphs.ids(second));
		}

		/** 与 {@code nodeWithoutDataTypeIsStrippedInsteadOfThrowing} 同款构造：只有 id、没有 data 的裸节点。 */
		private static Map<String, Object> bare(String id) {
			Map<String, Object> bare = new LinkedHashMap<>();
			bare.put("id", id);
			return bare;
		}

	}

}
