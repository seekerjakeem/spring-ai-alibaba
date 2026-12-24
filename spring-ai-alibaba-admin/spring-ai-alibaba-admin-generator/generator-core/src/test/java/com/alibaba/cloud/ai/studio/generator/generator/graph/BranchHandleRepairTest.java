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
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.alibaba.cloud.ai.studio.generator.generator.Graphs;
import com.alibaba.cloud.ai.studio.generator.generator.engine.DifyTestEngine;
import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alibaba.cloud.ai.studio.generator.admin.AdminEngine;

/**
 * {@link BranchHandleRepair} 由移植的上游测试钉住（{@code @Nested Upstream}：计划的六条 +
 * 第二模块的三条补钉，控制者补充 F；{@code @Nested Admin}：计划的六条，事实表 §3.3 逐条实跑证实），
 * 外加补充 E 的一条 isalnum 钉子。
 *
 * <p>
 * <b>未移植清单</b>（控制者补充 F）：上游第二个测试模块
 * {@code api/tests/unit_tests/core/workflow/test_graph_normalizers.py} 直接钉这三个移植函数，共 47 条
 * （TestDeclaredBranchHandles 8 条 947-1012、TestRepairBranchEdgeHandles 33 条 1020-1417、
 * TestUndeclaredBranchHandles 6 条 1421-1474）；本任务只移植其中钉住 :774 fail 臂条件与"缺键 stays absent"
 * 的三条（1180-1199、1392-1404、1406-1417），其余 44 条计划未列，不移植——计划只列了 test_runner.py 的六条；
 * 该模块是量事实时 grep 发现的，{@code undeclared_branch_handles} 在计划里没有任何直接上游测试。
 */
class BranchHandleRepairTest {

	// 两个引擎都无状态，用静态字段让 Admin 嵌套类的静态夹具方法也能拿到
	private static final WorkflowEngine dify = new DifyTestEngine();

	private static final WorkflowEngine admin = new AdminEngine();

	/** 上游 _if_else_node（test_runner.py:5123-5131）。 */
	private static Map<String, Object> ifElseNode() {
		return Graphs.node("branch", "if-else", "{\"cases\":[{\"case_id\":\"true\",\"conditions\":[]}]}");
	}

	/** 计划的六条上游测试（test_runner.py），断言照搬；引擎是 DifyTestEngine。 */
	@Nested
	class Upstream {

		/** 上游 test_assigns_true_then_false_to_default_handle_edges（test_runner.py:5133-5143）；第二条边没有 sourceHandle 键。 */
		@Test
		void test_assigns_true_then_false_to_default_handle_edges() {
			List<Map<String, Object>> edges = new ArrayList<>(
					List.of(Graphs.edge("branch", "a", "source"), Graphs.edge("branch", "b", null)));
			BranchHandleRepair.repair(List.of(ifElseNode()), edges, dify);
			assertEquals("true", edges.get(0).get("sourceHandle"));
			assertEquals("false", edges.get(1).get("sourceHandle"));
		}

		/** 上游 test_respects_an_already_correct_handle（test_runner.py:5145-5155）。 */
		@Test
		void test_respects_an_already_correct_handle() {
			List<Map<String, Object>> edges = new ArrayList<>(
					List.of(Graphs.edge("branch", "a", "true"), Graphs.edge("branch", "b", "source")));
			BranchHandleRepair.repair(List.of(ifElseNode()), edges, dify);
			assertEquals("true", edges.get(0).get("sourceHandle"));
			assertEquals("false", edges.get(1).get("sourceHandle"));
		}

		/** 上游 test_leaves_ambiguous_assignments_alone（test_runner.py:5157-5169）；三条默认边只有两个自由键，一个都不动。 */
		@Test
		void test_leaves_ambiguous_assignments_alone() {
			List<Map<String, Object>> edges = new ArrayList<>(List.of(Graphs.edge("branch", "a", "source"),
					Graphs.edge("branch", "b", "source"), Graphs.edge("branch", "c", "source")));
			BranchHandleRepair.repair(List.of(ifElseNode()), edges, dify);
			assertEquals("source", edges.get(0).get("sourceHandle"));
			assertEquals("source", edges.get(1).get("sourceHandle"));
			assertEquals("source", edges.get(2).get("sourceHandle"));
		}

		/** 上游 test_question_classifier_uses_class_ids（test_runner.py:5171-5189）；两条边都没有 sourceHandle 键。 */
		@Test
		void test_question_classifier_uses_class_ids() {
			Map<String, Object> node = Graphs.node("qc", "question-classifier",
					"{\"classes\":[{\"id\":\"1\",\"name\":\"A\"},{\"id\":\"2\",\"name\":\"B\"}]}");
			List<Map<String, Object>> edges = new ArrayList<>(
					List.of(Graphs.edge("qc", "a", null), Graphs.edge("qc", "b", null)));
			BranchHandleRepair.repair(List.of(node), edges, dify);
			assertEquals("1", edges.get(0).get("sourceHandle"));
			assertEquals("2", edges.get(1).get("sourceHandle"));
		}

		/** 上游 test_non_branch_nodes_are_untouched（test_runner.py:5191-5197）。 */
		@Test
		void test_non_branch_nodes_are_untouched() {
			Map<String, Object> node = Graphs.node("llm1", "llm", null);
			List<Map<String, Object>> edges = new ArrayList<>(List.of(Graphs.edge("llm1", "end", "source")));
			BranchHandleRepair.repair(List.of(node), edges, dify);
			assertEquals("source", edges.get(0).get("sourceHandle"));
		}

		/** 上游 test_repair_branch_edge_handles（test_runner.py:5661-5666，模块级函数；边带空串 handle）。 */
		@Test
		void test_repair_branch_edge_handles() {
			Map<String, Object> node = Graphs.node("n1", "question-classifier",
					"{\"classes\":[{\"id\":\"c1\",\"name\":\"c1\"}]}");
			List<Map<String, Object>> edges = new ArrayList<>(List.of(Graphs.edge("n1", "n2", "")));
			BranchHandleRepair.repair(List.of(node), edges, dify);
			assertEquals("c1", edges.get(0).get("sourceHandle"));
		}

		/**
		 * 上游 test_a_missing_source_handle_key_on_a_fail_branch_node_means_source_and_is_untouched
		 * （test_graph_normalizers.py:1180-1199，控制者补充 F 的第一条补钉）：graphon 把缺键 / None 的
		 * sourceHandle 兜成 "source"，这是已合法的图——必须原样通过，第一遍不许写回（"原值非 null 才写回"的出处）。
		 * 上游夹具 {@code _edges} 会把 None 也写成键值；这里用缺键表达同一事实，断言键在修复后仍然缺席。
		 */
		@Test
		void test_a_missing_source_handle_key_on_a_fail_branch_node_means_source_and_is_untouched() {
			Map<String, Object> node = Graphs.node("h", "http-request", "{\"error_strategy\":\"fail-branch\"}");
			List<Map<String, Object>> edges = new ArrayList<>(
					List.of(Graphs.edge("h", "a", null), Graphs.edge("h", "b", null)));
			assertTrue(BranchHandleRepair.repair(List.of(node), edges, dify).isEmpty());
			assertNull(edges.get(0).get("sourceHandle"));
			assertNull(edges.get(1).get("sourceHandle"));
			assertFalse(edges.get(0).containsKey("sourceHandle"));
			assertFalse(edges.get(1).containsKey("sourceHandle"));

			edges = new ArrayList<>(List.of(Graphs.edge("h", "a", "source"), Graphs.edge("h", "b", null)));
			assertTrue(BranchHandleRepair.repair(List.of(node), edges, dify).isEmpty());
			assertEquals("source", edges.get(0).get("sourceHandle"));
			assertNull(edges.get(1).get("sourceHandle"));
			assertFalse(edges.get(1).containsKey("sourceHandle"));

			edges = new ArrayList<>(
					List.of(Graphs.edge("h", "a", null), Graphs.edge("h", "b", null), Graphs.edge("h", "e", "fail-branch")));
			assertTrue(BranchHandleRepair.repair(List.of(node), edges, dify).isEmpty());
			assertNull(edges.get(0).get("sourceHandle"));
			assertNull(edges.get(1).get("sourceHandle"));
			assertEquals("fail-branch", edges.get(2).get("sourceHandle"));
		}

		/**
		 * 上游 test_an_unknown_name_on_a_branch_type_node_with_an_unwired_fail_branch_is_not_eliminated
		 * （test_graph_normalizers.py:1392-1404，控制者补充 F）：失败臂尚未接线时，认不出的名字可能指失败臂——
		 * 失败关闭，不消元。这是补充 A 接口改动的回归保护之一。
		 */
		@Test
		void test_an_unknown_name_on_a_branch_type_node_with_an_unwired_fail_branch_is_not_eliminated() {
			Map<String, Object> node = Graphs.node("n", "if-else",
					"{\"cases\":[{\"case_id\":\"true\",\"logical_operator\":\"and\",\"conditions\":[]}],"
							+ "\"error_strategy\":\"fail-branch\"}");
			List<Map<String, Object>> edges = new ArrayList<>(
					List.of(Graphs.edge("n", "a", "true"), Graphs.edge("n", "b", "whatever")));
			List<Map<String, Object>> unresolved = BranchHandleRepair.repair(List.of(node), edges, dify);
			assertEquals(List.of("whatever"), unresolved.stream().map(u -> u.get("handle")).toList());
			assertEquals("true", edges.get(0).get("sourceHandle"));
			assertEquals("whatever", edges.get(1).get("sourceHandle"));
		}

		/**
		 * 上游 test_a_branch_type_node_with_its_fail_branch_wired_still_eliminates（test_graph_normalizers.py:1406-1417，
		 * 控制者补充 F）：失败臂接线后，剩下的那条自由分支臂（ELSE）是未知名字的被迫归宿。
		 */
		@Test
		void test_a_branch_type_node_with_its_fail_branch_wired_still_eliminates() {
			Map<String, Object> node = Graphs.node("n", "if-else",
					"{\"cases\":[{\"case_id\":\"true\",\"logical_operator\":\"and\",\"conditions\":[]}],"
							+ "\"error_strategy\":\"fail-branch\"}");
			List<Map<String, Object>> edges = new ArrayList<>(List.of(Graphs.edge("n", "a", "true"),
					Graphs.edge("n", "e", "fail-branch"), Graphs.edge("n", "b", "whatever")));
			assertTrue(BranchHandleRepair.repair(List.of(node), edges, dify).isEmpty());
			assertEquals("true", edges.get(0).get("sourceHandle"));
			assertEquals("fail-branch", edges.get(1).get("sourceHandle"));
			assertEquals("false", edges.get(2).get("sourceHandle"));
		}

		/**
		 * 评审补钉（M1/M2 的覆盖缺口）：同一节点上具名未知边与默认 handle 未知边<b>并存</b>时，第二遍的
		 * {@code defaulted.isEmpty()}（:777）与第三遍的 {@code named.isEmpty()}（:786）都不成立，两条消元规则
		 * 都必须让路，两条未知边一起原样返回。上游测试没有这种混合形状（要么全默认、要么单条具名）。夹具与
		 * 断言逐字来自真实 Python 实测（repair_branch_edge_handles）：unresolved 恰两条——"whatever" 在前
		 * （存原始值）、缺键在后（handle 为 None，且键修复后仍缺席），声明的 "true" 边不动。
		 */
		@Test
		void test_a_named_unknown_and_a_default_unknown_together_stay_unresolved() {
			List<Map<String, Object>> edges = new ArrayList<>(List.of(Graphs.edge("branch", "a", "true"),
					Graphs.edge("branch", "b", "whatever"), Graphs.edge("branch", "c", null)));
			List<Map<String, Object>> unresolved = BranchHandleRepair.repair(List.of(ifElseNode()), edges, dify);
			assertEquals("true", edges.get(0).get("sourceHandle"));
			assertEquals(2, unresolved.size());
			assertEquals("b", unresolved.get(0).get("target"));
			assertEquals("whatever", unresolved.get(0).get("handle"));
			assertEquals(List.of("true", "false"), unresolved.get(0).get("declared"));
			assertEquals("c", unresolved.get(1).get("target"));
			assertNull(unresolved.get(1).get("handle"));
			assertFalse(edges.get(2).containsKey("sourceHandle"));
		}

		/**
		 * 评审补钉（M3 的覆盖缺口——套件里没有任何测到词干路的输入）：canon 短于 {@code _MIN_STEM}（:465）的
		 * handle 不得靠前缀认领声明键（"no" 不得吞掉 "nothing"）。夹具用 question-classifier——if-else 的
		 * ELSE 别名表里有 "no"（:456-458），会按别名直接命中而根本到不了词干分支（实测同输入 if-else 时
		 * {@code names.get("no") == "false"}）；分类器的别名只来自类名（:638-641），类名 Alpha/Beta 给不出
		 * "no"，也无精确命中，只剩词干路可走。实测 Dify：_MIN_STEM=3 时原样未解析；同输入把 _MIN_STEM 改 1
		 * 即翻成 "nothing"——本钉子拦的就是这一翻。
		 */
		@Test
		void test_a_handle_shorter_than_the_min_stem_never_matches_by_prefix() {
			Map<String, Object> node = Graphs.node("qc", "question-classifier",
					"{\"classes\":[{\"id\":\"nothing\",\"name\":\"Alpha\"},{\"id\":\"1\",\"name\":\"Beta\"}]}");
			List<Map<String, Object>> edges = new ArrayList<>(List.of(Graphs.edge("qc", "b", "no")));
			List<Map<String, Object>> unresolved = BranchHandleRepair.repair(List.of(node), edges, dify);
			assertEquals(1, unresolved.size());
			assertEquals("b", unresolved.get(0).get("target"));
			assertEquals("no", unresolved.get(0).get("handle"));
			assertEquals(List.of("nothing", "1"), unresolved.get(0).get("declared"));
			assertEquals("no", edges.get(0).get("sourceHandle"));
		}

	}

	/** 计划的六条 admin 测试（照计划写，事实表 §3.3 逐条给了产生规则并实跑证实）。 */
	@Nested
	class Admin {

		/** 分支：default + qZWF（声明键依次是 qZWF、default）。 */
		private static Map<String, Object> judge() {
			return Graphs.node("Judge_1w4g", "Judge", "{\"node_param\":{\"branches\":[{\"id\":\"default\",\"label\":\"Default Condition\"},"
					+ "{\"id\":\"qZWF\",\"conditions\":[{\"operator\":\"isNotNull\",\"left\":{\"value_from\":\"refer\",\"type\":\"String\",\"value\":\"${Start_a1b2.city}\"}}]}]}}");
		}

		private static List<String> repaired(List<Map<String, Object>> nodes, List<Map<String, Object>> edges) {
			BranchHandleRepair.repair(nodes, edges, admin);
			BranchHandleRepair.qualify(edges, admin);
			return Graphs.endpoints(edges);
		}

		@Test
		void defaultHandleEdgesTakeTheDeclaredKeysInOrder() {
			List<Map<String, Object>> edges = new ArrayList<>(
					List.of(Graphs.edge("Judge_1w4g", "LLM_c3d4", null), Graphs.edge("Judge_1w4g", "Script_e5f6", "source")));
			assertTrue(BranchHandleRepair.repair(List.of(judge()), edges, admin).isEmpty());
			BranchHandleRepair.qualify(edges, admin);
			assertEquals(List.of("Judge_1w4g|Judge_1w4g_qZWF|LLM_c3d4", "Judge_1w4g|Judge_1w4g_default|Script_e5f6"),
					Graphs.endpoints(edges));
		}

		@Test
		void aliasesResolveOntoDeclaredKeys() {
			assertEquals(List.of("Judge_1w4g|Judge_1w4g_default|LLM_c3d4", "Judge_1w4g|Judge_1w4g_qZWF|Script_e5f6"),
					repaired(List.of(judge()), new ArrayList<>(
							List.of(Graphs.edge("Judge_1w4g", "LLM_c3d4", "else"), Graphs.edge("Judge_1w4g", "Script_e5f6", "if")))));
		}

		@Test
		void qualifiedAndPrefixedKeysAreRecognised() {
			Map<String, Object> node = Graphs.node("Judge_1w4g", "Judge",
					"{\"node_param\":{\"branches\":[{\"id\":\"default\"},{\"id\":\"true\"}]}}");
			assertEquals(List.of("Judge_1w4g|Judge_1w4g_true|LLM_c3d4", "Judge_1w4g|Judge_1w4g_default|Script_e5f6"),
					repaired(List.of(node),
							new ArrayList<>(List.of(Graphs.edge("Judge_1w4g", "LLM_c3d4", "true"),
									Graphs.edge("Judge_1w4g", "Script_e5f6", "Judge_1w4g_default")))));
		}

		@Test
		void ambiguousNamesAreLeftForTheValidator() {
			List<Map<String, Object>> edges = new ArrayList<>(List.of(Graphs.edge("Judge_1w4g", "LLM_c3d4", "maybe"),
					Graphs.edge("Judge_1w4g", "Script_e5f6", "perhaps")));
			assertEquals(2, BranchHandleRepair.repair(List.of(judge()), edges, admin).size());
			assertEquals(List.of("Judge_1w4g|maybe|LLM_c3d4", "Judge_1w4g|perhaps|Script_e5f6"), Graphs.endpoints(edges));
			BranchHandleRepair.qualify(edges, admin);
			List<Map<String, Object>> bad = BranchHandleRepair.undeclared(List.of(judge()), edges, admin);
			assertEquals(List.of("maybe", "perhaps"), bad.stream().map(b -> b.get("handle")).toList());
			assertEquals(List.of("qZWF", "default"), bad.get(0).get("declared"));
			assertEquals("LLM_c3d4", bad.get(0).get("target"));
		}

		@Test
		void classifierMatchesBySubjectName() {
			Map<String, Object> classifier = Graphs.node("Classifier_zMrH", "Classifier",
					"{\"node_param\":{\"conditions\":[{\"id\":\"default\",\"subject\":\"\"},{\"id\":\"HDEY\",\"subject\":\"售前服务\"}]}}");
			assertEquals(List.of("Classifier_zMrH|Classifier_zMrH_HDEY|LLM_c3d4", "Classifier_zMrH|Classifier_zMrH_default|Script_e5f6"),
					repaired(List.of(classifier), new ArrayList<>(List.of(Graphs.edge("Classifier_zMrH", "LLM_c3d4", "售前服务"),
							Graphs.edge("Classifier_zMrH", "Script_e5f6", null)))));
		}

		@Test
		void plainNodesGetTheSuccessHandleAndFailBranchesTheirArm() {
			Map<String, Object> script = Graphs.node("Script_e5f6", "Script",
					"{\"node_param\":{\"script_type\":\"python\",\"script_content\":\"def main():\\n    return {'output': 'x'}\","
							+ "\"try_catch_config\":{\"strategy\":\"failBranch\"}}}");
			assertEquals(List.of("Script_e5f6|Script_e5f6|LLM_c3d4", "Script_e5f6|Script_e5f6_fail|End_g7h8",
					"LLM_c3d4|LLM_c3d4|End_g7h8"),
					repaired(List.of(script), new ArrayList<>(List.of(Graphs.edge("Script_e5f6", "LLM_c3d4", null),
							Graphs.edge("Script_e5f6", "End_g7h8", "error"), Graphs.edge("LLM_c3d4", "End_g7h8", null)))));
		}

	}

	/**
	 * 控制者补充 E：Python isalnum() = 字母 ∪ Nd ∪ Nl ∪ No；Java 的 isLetterOrDigit 对 ²（No）、Ⅻ（Nl）、
	 * ½（No）判 false 而 Python 判 true——这三个字符必须被保留进规范形。先小写再过滤（与 Python 同序）：
	 * Ⅻ 小写成 ⅻ（仍是 Nl），实测 Python 的 {@code _canon_name('²Ⅻ½')} 同样给出 {@code '²ⅻ½'}。
	 */
	@Test
	void pythonAlnumKeepsSuperscriptRomanAndFractionCharacters() {
		assertEquals("²ⅻ½", BranchHandleRepair.canonName("²Ⅻ½"));
	}

}
