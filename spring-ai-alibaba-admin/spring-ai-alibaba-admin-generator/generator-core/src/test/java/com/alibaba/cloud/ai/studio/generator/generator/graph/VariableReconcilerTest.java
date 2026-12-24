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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.alibaba.cloud.ai.studio.generator.admin.AdminEngine;
import com.alibaba.cloud.ai.studio.generator.generator.Graphs;
import com.alibaba.cloud.ai.studio.generator.generator.Json;
import com.alibaba.cloud.ai.studio.generator.generator.engine.DifyTestEngine;
import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;

/**
 * {@link VariableReconciler} 由移植的上游测试钉住（方法名保持上游原名；dify/api/tests/unit_tests/services/
 * workflow_generation/test_runner.py，行号写在各方法注释里）：{@code @Nested Upstream} 是计划列出的上游用例，
 * {@code @Nested Admin} 是计划的 admin 用例加控制者补充 B/D 的两条钉子。期望值全部取自上游源码（或用真实 Dify 体
 * ＋真实计划 3 Java 类实跑得到，事实表 §4.3），没有一条凭记忆。
 *
 * <p>
 * <b>未移植清单</b>（控制者补充 D；计划 :674 的"上游都直接调用 {@code _reconcile_variable_references} /
 * {@code _ordered_refs} / {@code _collect_unresolved_refs}"是假的——28 条里 0 条直接调 {@code _ordered_refs}）：
 * <ul>
 * <li><b>4244</b> {@code test_rejects_undeclared_code_reference_even_with_one_output}——端到端假模型
 * （{@code generate_workflow_graph} + {@code _GraphFixtureModel}），不是逐函数用例。</li>
 * <li><b>6413</b> {@code test_every_walk_order_produces_the_same_repair}——靠 {@code patch.object} 覆盖
 * {@code _ordered_refs} 来驱动遍历顺序，Java 没有 {@code patch}；由 {@link Admin#referencesAreRepairedTheSameWayInEitherWalkOrder}
 * （admin 侧、同一张图两种顺序结果一致）代替。</li>
 * <li><b>6164</b> {@code test_a_structured_output_selector_on_a_drifted_llm_is_repaired_like_the_placeholder} 与
 * <b>6636</b> {@code test_a_padded_three_element_structured_selector_is_repaired}——断言的是
 * {@code ["node2","structured_output","answer"] → ["node2","text"]} 这种 <b>Dify 值选择器列表</b>的改写；admin 的
 * 引用语法是 {@code ${…}} 表达式、没有这个形态，且那道改写闸门 {@code target_is_llm}（runner.py:2390）需要目标节点
 * 的类型，而 {@code WorkflowEngine.rewriteVariable(Object, String, String, String)} 传不了（计划 §4.5(3) 记的签名
 * 缺口）。按控制者补充 B-1 记入未移植清单、不扩接口：这两条的完整形态归任务 7（{@code _collect_unresolved_refs} ＋
 * Dify 选择器形态）。admin 侧的等价能力由 {@link Admin#aThreeSegmentStructuredSelectorIsRepairedThroughTheExpressionSyntax}
 * 钉住（{@code ${node2.structured_output.answer}} → {@code ${node2.output}}）。</li>
 * <li><b>6425 / 6470 / 6503</b> 不属本任务：6425 只调 {@code _collect_unresolved_refs}（任务 7），6470 / 6503 只调
 * {@code _declares_variable}（任务 2 已移植）。</li>
 * </ul>
 *
 * <p>
 * <b>本任务只钉调和本身</b>：上游这些用例里凡以 {@code _collect_unresolved_refs} 断言错误清单的那一半（那是任务 7
 * 的产物，随 {@code StructureValidator} 落地），本任务<b>不</b>移植；21 条上游用例里 18 条带这一半，其中只有 5 条
 * （4313、6124、6308、6565、6864）在各方法注释里逐条注明"错误清单断言归任务 7"，其余 13 条（4345、4370、4401、
 * 6062、6180、6209、6358、6483、6512、6532、6547、6611、6853）不加逐条注记、由本节统一覆盖。21 条都只保留对
 * {@code reconcile} 结果（节点树 / 引用文本 / 输入声明）的断言，这些断言的期望值逐字来自上游。
 *
 * <p>
 * <b>接口的两处接缝（控制者补充 B/E，实测裁定）</b>：
 * <ol>
 * <li>{@code allow_selector=false} 的闸门（{@code _NON_SELECTOR_LIST_KEYS}，runner.py:2193-2205 的 9 个成员）活在
 * 引擎里：Dify 在那 9 个键的子树下只收割、不改写。<b>上游 6124</b> 的 {@code tags}
 * （{@code ["n2","structured_output","x"]}）因此保持原样——它的另一半断言要 {@code _collect_unresolved_refs}（任务
 * 7），本任务只钉 {@code reconcile} 之后 {@code tags} 逐字不动；闸门本身另由
 * {@link Upstream#test_a_non_selector_key_subtree_is_never_rewritten_even_when_the_same_list_elsewhere_is}
 * 钉住（同一份二元选择器写在 {@code default} 下与写在普通键下，结果相反）。</li>
 * <li>{@code WorkflowEngine.Ref} 只有 {@code (nodeId, variable)} 两段，{@code AdminEngine.collectRefs}
 * （AdminEngine.java:176-182）在接缝上丢掉 {@code AdminReferenceSyntax.Ref} 的 {@code projected}（事实表 §4.4(2)）：
 * 同一对 {@code (节点, 变量)} 的 ${@code Child.output}} 与 {@code ${Child.[output]}} 会<b>折叠成同一条引用</b>。对
 * PASS 2 无影响（两者改写值相同，{@code AdminReferenceSyntax.rewriteVariable} 也按同一对键匹配、改写时保留投影
 * 写法），但这是接口的既成事实，在这里写明。两段的选择器/投影差别只体现在 {@code orderedRefs} 之外的地方。</li>
 * </ol>
 *
 * <p>
 * 控制者补充 D 的用例计数对不上：它小结说"移植这 22 条"，列出的行号区间只有 <b>21</b> 条（24 条调用
 * {@code _reconcile_variable_references} 的用例减去 4244、6413、6164、6636 四条）。本类按<b>列出的名字</b>移植，共
 * 21 条。
 */
class VariableReconcilerTest {

	/** 计划的五条 admin 用例（照计划写，事实表 §4.3 用真实 Dify 体 ＋ 真实计划 3 Java 类实跑证实了七条期望值）。 */
	@Nested
	class Admin {

		private final WorkflowEngine admin = new AdminEngine();

		/** 计划的 {@code start()}。 */
		private static Map<String, Object> start() {
			return Graphs.node("Start_a1b2", "Start",
					"{\"output_params\":[{\"key\":\"city\",\"type\":\"String\",\"desc\":\"City\"}]}");
		}

		/** 计划的 {@code param(nodes, i, field)}。 */
		private static Object param(List<Map<String, Object>> nodes, int i, String field) {
			return ((Map<?, ?>) Graphs.data(nodes.get(i)).get("node_param")).get(field);
		}

		/** 按 id 找节点（顺序无关的钉子要换着顺序放节点）。 */
		private static Map<String, Object> nodeWithId(List<Map<String, Object>> nodes, String id) {
			for (Map<String, Object> node : nodes) {
				if (id.equals(node.get("id"))) {
					return node;
				}
			}
			throw new AssertionError("node not found: " + id);
		}

		@Test
		void missingStartInputsAreInjectedOnceAsDeclaredInputs() {
			String prompt = "${Start_a1b2.city} ${Start_a1b2.town} ${Start_a1b2.town}";
			List<Map<String, Object>> nodes = new ArrayList<>(
					List.of(start(), Graphs.node("LLM_c3d4", "LLM", "{\"node_param\":{\"prompt_content\":\"" + prompt + "\"}}")));
			VariableReconciler.reconcile(nodes, admin);
			assertEquals(Json.read(
					"[{\"key\":\"city\",\"type\":\"String\",\"desc\":\"City\"},{\"key\":\"town\",\"type\":\"String\",\"desc\":\"Town\"}]"),
					Graphs.data(nodes.get(0)).get("output_params"));
			assertEquals(prompt, param(nodes, 1, "prompt_content")); // 提示词原样不动
		}

		@Test
		void aliasesAndSoleOutputsRepairInventedNames() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(start(), Graphs.node("LLM_c3d4", "LLM", "{}"),
					Graphs.node("Retrieval_e5f6", "Retrieval", "{}"),
					Graphs.node("End_g7h8", "End",
							"{\"node_param\":{\"output_type\":\"text\",\"text_template\":\"${LLM_c3d4.text} | ${Retrieval_e5f6.result}\",\"json_params\":[]}}")));
			VariableReconciler.reconcile(nodes, admin);
			assertEquals("${LLM_c3d4.output} | ${Retrieval_e5f6.chunk_list}", param(nodes, 3, "text_template"));
		}

		@Test
		void declaredOutputsAreNeverGuessedForScript() {
			List<Map<String, Object>> nodes = new ArrayList<>(
					List.of(Graphs.node("Script_e5f6", "Script", "{\"output_params\":[{\"key\":\"output\",\"type\":\"String\"}]}"),
							Graphs.node("End_g7h8", "End",
									"{\"node_param\":{\"output_type\":\"text\",\"text_template\":\"${Script_e5f6.summary}\",\"json_params\":[]}}")));
			VariableReconciler.reconcile(nodes, admin);
			assertEquals("${Script_e5f6.summary}", param(nodes, 1, "text_template")); // 留给校验器
		}

		@Test
		void sysIsAlwaysResolvedAndConversationIsNeverInjected() {
			String prompt = "${sys.query} ${conversation.dest}";
			List<Map<String, Object>> nodes = new ArrayList<>(
					List.of(start(), Graphs.node("LLM_c3d4", "LLM", "{\"node_param\":{\"prompt_content\":\"" + prompt + "\"}}")));
			VariableReconciler.reconcile(nodes, admin);
			assertEquals(1, ((List<?>) Graphs.data(nodes.get(0)).get("output_params")).size());
			assertEquals(prompt, param(nodes, 1, "prompt_content"));
		}

		@Test
		void refsAreOrderedAndUnique() {
			List<Map<String, Object>> nodes = List.of(start(),
					Graphs.node("LLM_c3d4", "LLM",
							"{\"node_param\":{\"prompt_content\":\"${Start_a1b2.town} ${Start_a1b2.city} ${sys.query}\"}}"));
			assertEquals(
					List.of(new WorkflowEngine.Ref("Start_a1b2", "city"), new WorkflowEngine.Ref("Start_a1b2", "town"),
							new WorkflowEngine.Ref("sys", "query")),
					VariableReconciler.orderedRefs(nodes, admin));
		}

		/**
		 * 控制者补充 B-3 在 admin 侧的钉子：3 段（点号）选择器在 admin 的引用语法下本来就<b>能</b>改写出
		 * （{@code ${LLM_c3d4.structured_output.answer}} 是一整段变量名 {@code structured_output.answer}，
		 * {@code rewriteVariable} 按整段匹配），所以计划 §4.5(3) 说的"不可表达"只针对 Dify 的值选择器列表形态。
		 * 期望值 ${@code LLM_c3d4.output} 由真实 {@code AdminReferenceSyntax} 实跑得到（事实表 §4.3 的方法同款）。
		 */
		@Test
		void aThreeSegmentStructuredSelectorIsRepairedThroughTheExpressionSyntax() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(Graphs.node("LLM_c3d4", "LLM", "{}"),
					Graphs.node("End_g7h8", "End",
							"{\"node_param\":{\"text_template\":\"${LLM_c3d4.structured_output.answer}\"}}")));
			VariableReconciler.reconcile(nodes, admin);
			assertEquals("${LLM_c3d4.output}", param(nodes, 1, "text_template"));
		}

		/**
		 * 同一个 start 节点同时被引用成 {@code ${Start_a1b2.docs}}（不带点）与
		 * {@code ${Start_a1b2.docs.url}}（带点）、而 {@code docs} 一个都没声明时的<b>结果</b>：
		 * {@code docs} 被补进 {@code output_params}，带点的那条修回根。这就是 Dify 注释
		 * （runner.py:2235-2247）要消灭的那种"同一张图跑两次结果不一样"的抛硬币在 admin 语义下的应然结果。
		 *
		 * <p>
		 * <b>它钉的是结果，不是"分成两遍"这件事</b>。三种变异各自实测的结果：
		 * <ul>
		 * <li>把两遍<b>合并</b>成一个循环（注入就地做）→ <b>通过本用例</b>：{@link VariableReconciler#orderedRefs}
		 * 已排序，扁平引用恒在带点引用之前，合并后仍是"先注入、后修带点"。</li>
		 * <li>把两遍的<b>先后对调</b>（先修后补）→ <b>本用例失败</b>（连 {@link Admin#referencesAreRepairedTheSameWayInEitherWalkOrder}
		 * 一起挂，共 3 条）：带点那条在 {@code docs} 未声明时就被处理，正是 Dify 注释（runner.py:2235-2247）要
		 * 消灭的那种结果。</li>
		 * </ul>
		 * 合起来说：<b>排序决定遍历次序，两遍的先后决定"先声明、后修"</b>；本用例钉住的是后者与前者的合力在
		 * admin 语义下的产物。
		 *
		 * <p>
		 * 期望值由真实 {@code AdminEngine} 实跑 {@link VariableReconciler#reconcile} 与
		 * {@link VariableReconciler#orderedRefs} 得到（本类 Admin 用例的通行做法）。
		 */
		@Test
		void passOneDeclaresBeforePassTwoReadsTheDeclarations() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(Graphs.node("Start_a1b2", "Start", "{}"),
					Graphs.node("LLM_c3d4", "LLM",
							"{\"node_param\":{\"prompt_content\":\"${Start_a1b2.docs} then ${Start_a1b2.docs.url}\"}}")));
			// 证据：排序后不带点的引用在前，所以"先修后补"的实现一定在 docs 未声明时就处理带点的那条
			assertEquals(List.of(new WorkflowEngine.Ref("Start_a1b2", "docs"), new WorkflowEngine.Ref("Start_a1b2", "docs.url")),
					VariableReconciler.orderedRefs(nodes, admin));
			VariableReconciler.reconcile(nodes, admin);
			assertEquals(List.of(Json.readMap("{\"key\":\"docs\",\"type\":\"String\",\"desc\":\"Docs\"}")),
					Graphs.data(nodes.get(0)).get("output_params"));
			assertEquals("${Start_a1b2.docs} then ${Start_a1b2.docs}",
					((Map<?, ?>) Graphs.data(nodes.get(1)).get("node_param")).get("prompt_content"));
		}

		/**
		 * 审查 F-2(a)：两遍走的是<b>同一份排好序</b>的引用列表（{@link VariableReconciler#orderedRefs}），
		 * 这才是"同一张图的结果不抛硬币"的承重处（Dify 那边的集合顺序是 {@code PYTHONHASHSEED}，正是要根除的
		 * 东西，runner.py:2235-2247）。这里钉住"节点列表顺序不影响输出"：同一张图、节点顺序反过来，
		 * {@code orderedRefs} 的输出逐条相同（扁平那条永远排在带点那条之前），{@code reconcile} 的结果也相同。
		 *
		 * <p>
		 * 实测过的变异说明（写在这里免得后人误判覆盖率）：把两遍合并成一个循环（注入就地做、start 分支放开）
		 * 在<b>全部</b>用例下也能通过——排序已经让"先扁平、后带点"成为定局，合并后顺序不变、结果相同。所以
		 * {@code PASS 1}/{@code PASS 2} 的分离在本实现里是<b>忠实源码与可读性</b>的选择，真正承重的是排序；
		 * "删掉最终排序"的变异由 {@link Admin#refsAreOrderedAndUnique} 拦住（本用例<b>拦不住</b>：它的两条引用同在
		 * 一个节点上，节点顺序反过来也换不动它们的先后）。同理，删掉收割的去重
		 * 无法造成可观察差异——{@code collectRefs} 的契约本身就收 {@code Set<Ref>}（{@code WorkflowEngine.java:170}），
		 * 每对 {@code (节点, 变量)} 天然只有一条。
		 */
		@Test
		void referenceOrderDoesNotDependOnTheNodeListOrder() {
			String prompt = "${Start_a1b2.docs} then ${Start_a1b2.docs.url}";
			List<WorkflowEngine.Ref> expected = List.of(new WorkflowEngine.Ref("Start_a1b2", "docs"),
					new WorkflowEngine.Ref("Start_a1b2", "docs.url"));

			List<Map<String, Object>> startFirst = new ArrayList<>(List.of(Graphs.node("Start_a1b2", "Start", "{}"),
					Graphs.node("LLM_c3d4", "LLM", "{\"node_param\":{\"prompt_content\":\"" + prompt + "\"}}")));
			List<Map<String, Object>> llmFirst = new ArrayList<>(
					List.of(Graphs.node("LLM_c3d4", "LLM", "{\"node_param\":{\"prompt_content\":\"" + prompt + "\"}}"),
							Graphs.node("Start_a1b2", "Start", "{}")));

			assertEquals(expected, VariableReconciler.orderedRefs(startFirst, admin));
			assertEquals(expected, VariableReconciler.orderedRefs(llmFirst, admin));

			VariableReconciler.reconcile(startFirst, admin);
			VariableReconciler.reconcile(llmFirst, admin);
			for (List<Map<String, Object>> nodes : List.of(startFirst, llmFirst)) {
				assertEquals("${Start_a1b2.docs} then ${Start_a1b2.docs}",
						((Map<?, ?>) Graphs.data(nodeWithId(nodes, "LLM_c3d4")).get("node_param")).get("prompt_content"));
			}
		}

		/**
		 * 同一对 {@code (节点, 变量)} 重复出现时只产生一条引用：{@code collectRefs} 收的是 {@code Set<Ref>}
		 * （{@code WorkflowEngine.java:170} 的契约写明"去重由 out 自己决定"），所以这是接口层面强制的可观察
		 * 结果。声明顺序上的证据（不加重复项）由 {@link Admin#missingStartInputsAreInjectedOnceAsDeclaredInputs}
		 * 钉住：三个引用里 {@code town} 只出现两次、只补一条声明。
		 */
		@Test
		void repeatedReferencesCollapseToOneEntry() {
			List<Map<String, Object>> nodes = List.of(start(),
					Graphs.node("LLM_c3d4", "LLM",
							"{\"node_param\":{\"prompt_content\":\"${Start_a1b2.city} ${Start_a1b2.city}\"}}"));
			assertEquals(List.of(new WorkflowEngine.Ref("Start_a1b2", "city")), VariableReconciler.orderedRefs(nodes, admin));
		}

		/** 同一条引用的另一半：目标声明了这个根（Script 的 {@code output_params}）时，它已经被寻址，不许改写。 */
		@Test
		void aDeclaredStructuredOutputRootIsAddressedNotRepaired() {
			List<Map<String, Object>> nodes = new ArrayList<>(
					List.of(Graphs.node("Script_e5f6", "Script",
							"{\"output_params\":[{\"key\":\"structured_output\",\"type\":\"Object\"}]}"),
							Graphs.node("End_g7h8", "End",
									"{\"node_param\":{\"text_template\":\"${Script_e5f6.structured_output.headline}\"}}")));
			VariableReconciler.reconcile(nodes, admin);
			assertEquals("${Script_e5f6.structured_output.headline}", param(nodes, 1, "text_template"));
		}

		/**
		 * 控制者补充 D：上游 6413 靠 {@code patch.object(_ordered_refs)} 驱动两种遍历顺序，Java 没有 {@code patch}。
		 * 这里改为同一张图、两种顺序（节点列表顺序与文本里两条引用的先后都反过来），断言调和结果一致。节点列表顺序
		 * 无关性由 {@link VariableReconciler#orderedRefs} 的<b>排序</b>保证（收割顺序只影响去重，不影响结果）；
		 * "先声明、后修"这一层由 PASS 1 在两遍里排在 PASS 2 前面保证——把两遍对调会挂（实测 3 条失败，
		 * 见 {@link Admin#passOneDeclaresBeforePassTwoReadsTheDeclarations} 的注释）。
		 * 期望值取上游 6413 的断言（{@code Read {{#node1.docs#}} and {{#node1.docs#}}}、输入只有 {@code docs}），
		 * 引用语法换成 admin 的 {@code ${…}}。
		 */
		@Test
		void referencesAreRepairedTheSameWayInEitherWalkOrder() {
			List<Map<String, Object>> startFirst = new ArrayList<>(List.of(Graphs.node("Start_a1b2", "Start", "{}"),
					Graphs.node("LLM_c3d4", "LLM",
							"{\"node_param\":{\"prompt_content\":\"Read ${Start_a1b2.docs.url} and ${Start_a1b2.docs}\"}}")));
			VariableReconciler.reconcile(startFirst, admin);

			List<Map<String, Object>> dottedFirst = new ArrayList<>(List.of(Graphs.node("LLM_c3d4", "LLM",
					"{\"node_param\":{\"prompt_content\":\"Read ${Start_a1b2.docs.url} and ${Start_a1b2.docs}\"}}"),
					Graphs.node("Start_a1b2", "Start", "{}")));
			VariableReconciler.reconcile(dottedFirst, admin);

			for (List<Map<String, Object>> nodes : List.of(startFirst, dottedFirst)) {
				assertEquals(List.of(Json.readMap("{\"key\":\"docs\",\"type\":\"String\",\"desc\":\"Docs\"}")),
						Graphs.data(nodeWithId(nodes, "Start_a1b2")).get("output_params"));
				assertEquals("Read ${Start_a1b2.docs} and ${Start_a1b2.docs}",
						((Map<?, ?>) Graphs.data(nodeWithId(nodes, "LLM_c3d4")).get("node_param")).get("prompt_content"));
			}
		}

	}

	/**
	 * 计划列出的上游用例（{@code TestWorkflowGeneratorStructuredErrors}、{@code TestLlmNodeDeclaresTheEngineOutputs}、
	 * {@code TestAnIterationPublishesItemAndIndex}、{@code TestDottedReferencesResolveByTheirRoot}、
	 * {@code TestNativeHttpResponseReferences}），断言照搬；引擎是 {@link DifyTestEngine}。凡上游以
	 * {@code _collect_unresolved_refs} 断言错误清单的那一半，归任务 7（见类注释的"未移植清单"）。
	 */
	@Nested
	class Upstream {

		private final DifyTestEngine engine = new DifyTestEngine();

		/** 保持键序的 Python dict 字面量替身。 */
		private static Map<String, Object> mapOf(Object... keyValues) {
			Map<String, Object> map = new LinkedHashMap<>();
			for (int i = 0; i < keyValues.length; i += 2) {
				map.put((String) keyValues[i], keyValues[i + 1]);
			}
			return map;
		}

		/** 上游 {@code {"id": ..., "data": {...}}} 的原始节点字面量（JSON 文本，与上游 dict 同形）。 */
		private static Map<String, Object> node(String json) {
			return Json.readMap(json);
		}

		/** 上游 {@code _start(**variables)}（test_runner.py:6460-6468）；这里每个用例只声明一个输入。 */
		private static Map<String, Object> start(String variable, String type) {
			List<Object> declared = new ArrayList<>();
			declared.add(mapOf("variable", variable, "label", variable, "type", type));
			return mapOf("id", "node1", "data", mapOf("type", "start", "title", "Start", "variables", declared));
		}

		/** 上游 {@code _llm_node(...)}（test_runner.py:5969-5982）：{@code enabled}/{@code schema} 为 {@code null} 表示键整个省略。 */
		private static Map<String, Object> llmNode(String nodeId, Boolean enabled, Map<String, Object> schemaProperties) {
			Map<String, Object> data = new LinkedHashMap<>(mapOf("type", "llm", "title", "LLM", "prompt_template",
					new ArrayList<>(List.of(mapOf("role", "user", "text", "hi")))));
			if (enabled != null) {
				data.put("structured_output_enabled", enabled);
			}
			if (schemaProperties != null) {
				data.put("structured_output", mapOf("schema", mapOf("properties", schemaProperties)));
			}
			return mapOf("id", nodeId, "data", data);
		}

		/** 上游 6030 的 {@code _SCHEMA}。 */
		private static Map<String, Object> schema() {
			return mapOf("answer", mapOf("type", "string"));
		}

		/** 上游 {@code TestAnIterationPublishesItemAndIndex._iteration_graph}（test_runner.py:6268-6289）。 */
		private static List<Map<String, Object>> iterationGraph(String reference) {
			return new ArrayList<>(List.of(
					node("{\"id\":\"node1\",\"data\":{\"type\":\"start\",\"title\":\"Start\","
							+ "\"variables\":[{\"variable\":\"slides\",\"label\":\"Slides\",\"type\":\"paragraph\"}]}}"),
					node("{\"id\":\"node4\",\"data\":{\"type\":\"iteration\",\"title\":\"Per Slide\","
							+ "\"iterator_selector\":[\"node1\",\"slides\"],\"output_selector\":[\"node5\",\"text\"],"
							+ "\"start_node_id\":\"node4start\"}}"),
					node("{\"id\":\"node5\",\"parentId\":\"node4\",\"data\":{\"type\":\"llm\",\"title\":\"Writer\","
							+ "\"prompt_template\":[{\"role\":\"user\",\"text\":\"Write " + reference + "\"}]}}")));
		}

		/** 上游 {@code TestAnIterationPublishesItemAndIndex._loop_graph}（test_runner.py:6321-6345）。 */
		private static List<Map<String, Object>> loopGraph(String reference) {
			return new ArrayList<>(List.of(
					node("{\"id\":\"node1\",\"data\":{\"type\":\"start\",\"title\":\"Start\",\"variables\":[]}}"),
					node("{\"id\":\"node5\",\"data\":{\"type\":\"loop\",\"title\":\"Until Done\",\"loop_count\":5,"
							+ "\"loop_variables\":[{\"label\":\"tally\",\"var_type\":\"number\",\"value_type\":\"constant\",\"value\":0}],"
							+ "\"outputs\":{\"summary\":null},\"start_node_id\":\"node5start\"}}"),
					node("{\"id\":\"node6\",\"parentId\":\"node5\",\"data\":{\"type\":\"llm\",\"title\":\"Step\","
							+ "\"prompt_template\":[{\"role\":\"user\",\"text\":\"Use " + reference + "\"}]}}")));
		}

		/** 上游 {@code TestNativeHttpResponseReferences._nodes}（test_runner.py:6828-6849）。 */
		private static List<Map<String, Object>> httpNodes(String variable, String referenceForm) {
			Map<String, Object> consumer = "placeholder".equals(referenceForm)
					? node("{\"id\":\"consumer\",\"data\":{\"type\":\"llm\",\"prompt_template\":"
							+ "[{\"role\":\"user\",\"text\":\"Read {{#http." + variable + "#}}.\"}]}}")
					: node("{\"id\":\"consumer\",\"data\":{\"type\":\"end\",\"outputs\":"
							+ "[{\"variable\":\"result\",\"value_selector\":[\"http\",\"" + variable + "\"]}]}}");
			return new ArrayList<>(List.of(node("{\"id\":\"http\",\"data\":{\"type\":\"http-request\",\"version\":\"1\","
					+ "\"title\":\"HTTP\",\"method\":\"get\",\"url\":\"https://example.com\"}}"), consumer));
		}

		/** 上游 4313：单一输出不establish意图，含糊的输出名不许猜。（错误清单断言归任务 7。） */
		@Test
		void test_keeps_unresolved_reference_when_source_outputs_are_ambiguous() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(
					node("{\"id\":\"node2\",\"data\":{\"type\":\"code\",\"outputs\":"
							+ "{\"summary\":{\"type\":\"string\"},\"details\":{\"type\":\"string\"}}}}"),
					node("{\"id\":\"node3\",\"data\":{\"type\":\"llm\",\"prompt_template\":"
							+ "[{\"role\":\"user\",\"text\":\"Look at {{#node2.mystery#}}.\"}]}}")));
			List<Map<String, Object>> original = Json.copy(nodes);
			VariableReconciler.reconcile(nodes, engine);
			assertEquals(original, nodes);
		}

		/** 上游 4345：{@code response} → {@code body}。 */
		@Test
		void test_repairs_http_request_response_reference_to_body() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(
					node("{\"id\":\"node2\",\"data\":{\"type\":\"http-request\",\"title\":\"HTTP\",\"method\":\"get\","
							+ "\"url\":\"https://example.com\"}}"),
					node("{\"id\":\"node3\",\"data\":{\"type\":\"llm\",\"prompt_template\":"
							+ "[{\"role\":\"user\",\"text\":\"Summarize {{#node2.response#}}.\"}]}}")));
			VariableReconciler.reconcile(nodes, engine);
			assertEquals("Summarize {{#node2.body#}}.", promptTextOf(nodes.get(1)));
		}

		/** 上游 4370：schema-less 的 llm 上，编造的 structured-output 家族名 → {@code text}。 */
		@Test
		void test_repairs_invented_structured_output_reference_to_text_on_a_schemaless_llm() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(
					node("{\"id\":\"node2\",\"data\":{\"type\":\"llm\",\"title\":\"LLM\","
							+ "\"prompt_template\":[{\"role\":\"user\",\"text\":\"hi\"}],"
							+ "\"structured_output\":{\"schema\":{\"properties\":{\"answer\":{\"type\":\"string\"}}}}}}"),
					node("{\"id\":\"node3\",\"data\":{\"type\":\"llm\",\"prompt_template\":"
							+ "[{\"role\":\"user\",\"text\":\"Summarize {{#node2.__structured_output__#}}.\"}]}}")));
			VariableReconciler.reconcile(nodes, engine);
			assertEquals("Summarize {{#node2.text#}}.",
					((Map<?, ?>) ((List<?>) ((Map<?, ?>) nodes.get(1).get("data")).get("prompt_template")).get(0)).get("text"));
		}

		/** 上游 4401：真开了结构化输出的 llm 上，同一条引用不许被猜掉。 */
		@Test
		void test_keeps_structured_output_reference_unresolved_on_a_real_structured_output_llm() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(
					node("{\"id\":\"node2\",\"data\":{\"type\":\"llm\",\"title\":\"LLM\","
							+ "\"prompt_template\":[{\"role\":\"user\",\"text\":\"hi\"}],\"structured_output_enabled\":true,"
							+ "\"structured_output\":{\"schema\":{\"properties\":{\"answer\":{\"type\":\"string\"}}}}}}"),
					node("{\"id\":\"node3\",\"data\":{\"type\":\"llm\",\"prompt_template\":"
							+ "[{\"role\":\"user\",\"text\":\"Summarize {{#node2.output#}}.\"}]}}")));
			VariableReconciler.reconcile(nodes, engine);
			assertEquals("Summarize {{#node2.output#}}.",
					((Map<?, ?>) ((List<?>) ((Map<?, ?>) nodes.get(1).get("data")).get("prompt_template")).get(0)).get("text"));
		}

		/** 上游 6062：drift 过的节点上编造的名字走完整修复路（名字叫"end to end"，体里只有两次调用）。 */
		@Test
		void test_an_invented_name_on_a_drifted_node_is_repaired_end_to_end() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(llmNode("node2", null, schema()),
					node("{\"id\":\"node3\",\"data\":{\"type\":\"llm\",\"prompt_template\":"
							+ "[{\"role\":\"user\",\"text\":\"Use {{#node2.presentation#}}.\"}]}}")));
			VariableReconciler.reconcile(nodes, engine);
			assertEquals("Use {{#node2.text#}}.",
					((Map<?, ?>) ((List<?>) ((Map<?, ?>) nodes.get(1).get("data")).get("prompt_template")).get(0)).get("text"));
		}

		/**
		 * 上游 6124（只到 6139）：把 3 段字符串标签当选择器读会<b>改坏数据</b>，那道 {@code llm} 闸门挡的是改写而不是
		 * 报告——code 节点的唯一输出 {@code a} 不许吞掉 {@code ["n2","structured_output","x"]}。上游 6140-6141 的
		 * 错误清单断言归任务 7。
		 */
		@Test
		void test_a_structured_output_shaped_tag_on_a_code_node_is_not_rewritten() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(
					node("{\"id\":\"n2\",\"data\":{\"type\":\"code\",\"title\":\"Code\",\"outputs\":{\"a\":{\"type\":\"string\"}}}}"),
					node("{\"id\":\"n3\",\"data\":{\"type\":\"end\",\"title\":\"End\",\"tags\":[\"n2\",\"structured_output\",\"x\"],"
							+ "\"outputs\":[]}}")));
			VariableReconciler.reconcile(nodes, engine);
			assertEquals(Json.readList("[\"n2\",\"structured_output\",\"x\"]"), ((Map<?, ?>) nodes.get(1).get("data")).get("tags"));
		}

		/**
		 * 控制者补充 B-2 的钉子（上游没有这一条，是为 {@code allow_selector=false} 闸门补的）：{@code _NON_SELECTOR_LIST_KEYS}
		 * 之下的子树只收割、不改写。同一份二元选择器写在 {@code default}（非选择器键）下保持原样，写在普通键下被改写成
		 * 节点真实的唯一输出 {@code text}。闸门实现见 DifyTestEngine（{@code NON_SELECTOR_LIST_KEYS}，runner.py:2193-2205
		 * 的 9 个成员）。
		 */
		@Test
		void test_a_non_selector_key_subtree_is_never_rewritten_even_when_the_same_list_elsewhere_is() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(
					node("{\"id\":\"node2\",\"data\":{\"type\":\"llm\",\"prompt_template\":[{\"role\":\"user\",\"text\":\"hi\"}]}}"),
					node("{\"id\":\"node3\",\"data\":{\"type\":\"end\",\"default\":[\"node2\",\"invented\"],"
							+ "\"value_selector\":[\"node2\",\"invented\"]}}")));
			VariableReconciler.reconcile(nodes, engine);
			Map<?, ?> data = (Map<?, ?>) nodes.get(1).get("data");
			assertEquals(Json.readList("[\"node2\",\"invented\"]"), data.get("default"));
			assertEquals(Json.readList("[\"node2\",\"text\"]"), data.get("value_selector"));
		}

		/** 上游 6180：入口节点不可能有叫 {@code structured_output.answer} 的变量（运行时语法一段没有点），不注入。 */
		@Test
		void test_a_dotted_reference_to_the_start_node_is_never_injected_as_an_input() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(
					node("{\"id\":\"node1\",\"data\":{\"type\":\"start\",\"title\":\"Start\",\"variables\":[]}}"),
					node("{\"id\":\"node2\",\"data\":{\"type\":\"end\",\"outputs\":"
							+ "[{\"variable\":\"out\",\"value_selector\":[\"node1\",\"structured_output\",\"answer\"]}]}}")));
			VariableReconciler.reconcile(nodes, engine);
			assertEquals(List.of(), ((Map<?, ?>) nodes.get(0).get("data")).get("variables"));
			assertEquals(Json.readList("[\"node1\",\"structured_output\",\"answer\"]"),
					((Map<?, ?>) ((List<?>) ((Map<?, ?>) nodes.get(1).get("data")).get("outputs")).get(0)).get("value_selector"));
		}

		/** 上游 6209：上面那条引用的占位符写法走同一条路，落在同一个判定上。 */
		@Test
		void test_the_placeholder_form_of_that_start_reference_is_reported_too() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(
					node("{\"id\":\"node1\",\"data\":{\"type\":\"start\",\"title\":\"Start\",\"variables\":[]}}"),
					node("{\"id\":\"node2\",\"data\":{\"type\":\"llm\",\"prompt_template\":"
							+ "[{\"role\":\"user\",\"text\":\"Use {{#node1.structured_output.answer#}}\"}]}}")));
			VariableReconciler.reconcile(nodes, engine);
			assertEquals(List.of(), ((Map<?, ?>) nodes.get(0).get("data")).get("variables"));
		}

		/** 上游 6300（{@code @parametrize("published", ["item","index","output"])}）。 */
		@ParameterizedTest
		@ValueSource(strings = {"item", "index", "output"})
		void test_a_real_iteration_output_survives_the_repair_path_untouched(String published) {
			List<Map<String, Object>> nodes = iterationGraph("{{#node4." + published + "#}}");

			VariableReconciler.reconcile(nodes, engine);

			assertEquals("Write {{#node4." + published + "#}}",
					((Map<?, ?>) ((List<?>) ((Map<?, ?>) nodes.get(2).get("data")).get("prompt_template")).get(0)).get("text"));
			assertTrue(engine.declaresVariable(nodes.get(1), published));
		}

		/** 上游 6308：iteration 有三个名字，没有"唯一输出"可退——编造的名字原样报出来。（错误清单断言归任务 7。） */
		@Test
		void test_an_invented_name_on_an_iteration_is_reported_not_guessed() {
			List<Map<String, Object>> nodes = iterationGraph("{{#node4.slide#}}");

			VariableReconciler.reconcile(nodes, engine);

			assertEquals("Write {{#node4.slide#}}",
					((Map<?, ?>) ((List<?>) ((Map<?, ?>) nodes.get(2).get("data")).get("prompt_template")).get(0)).get("text"));
		}

		/** 上游 6348（{@code @parametrize("published", ["tally","loop_round","summary"])}）。 */
		@ParameterizedTest
		@ValueSource(strings = {"tally", "loop_round", "summary"})
		void test_a_real_loop_output_survives_the_repair_path_untouched(String published) {
			List<Map<String, Object>> nodes = loopGraph("{{#node5." + published + "#}}");

			VariableReconciler.reconcile(nodes, engine);

			assertEquals("Use {{#node5." + published + "#}}",
					((Map<?, ?>) ((List<?>) ((Map<?, ?>) nodes.get(2).get("data")).get("prompt_template")).get(0)).get("text"));
			assertTrue(engine.declaresVariable(nodes.get(1), published));
		}

		/** 上游 6358：容器类型被移出唯一输出表之后的回归保护——别的单输出类型照旧修复。 */
		@Test
		void test_a_non_container_node_still_has_its_invented_name_repaired() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(
					node("{\"id\":\"node1\",\"data\":{\"type\":\"template-transform\",\"title\":\"T\",\"template\":\"hi\"}}"),
					node("{\"id\":\"node2\",\"data\":{\"type\":\"llm\",\"title\":\"Writer\",\"prompt_template\":"
							+ "[{\"role\":\"user\",\"text\":\"Use {{#node1.rendered#}}\"}]}}")));
			VariableReconciler.reconcile(nodes, engine);
			assertEquals("Use {{#node1.output#}}",
					((Map<?, ?>) ((List<?>) ((Map<?, ?>) nodes.get(1).get("data")).get("prompt_template")).get(0)).get("text"));
		}

		/** 上游 6483：file-list 的根声明了、只是深一层寻不到——修回根，不是生成失败。 */
		@Test
		void test_a_file_list_attribute_reference_is_repaired_to_its_root() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(start("docs", "file-list"), node(
					"{\"id\":\"node2\",\"data\":{\"type\":\"llm\",\"prompt_template\":[{\"role\":\"user\",\"text\":\"Read {{#node1.docs.url#}}\"}]}}")));
			VariableReconciler.reconcile(nodes, engine);
			assertEquals(List.of("docs"), variablesOf(nodes.get(0)));
			assertEquals("Read {{#node1.docs#}}", promptTextOf(nodes.get(1)));
		}

		/** 上游 6512：{@code file} 与 {@code json_object} 是池子能穿的两类，带点引用原样保留。 */
		@Test
		void test_a_file_attribute_reference_survives_reconciliation_untouched() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(start("doc", "file"), node(
					"{\"id\":\"node2\",\"data\":{\"type\":\"llm\",\"prompt_template\":[{\"role\":\"user\",\"text\":\"Read {{#node1.doc.url#}} named {{#node1.doc.name#}}\"}]}}")));
			VariableReconciler.reconcile(nodes, engine);
			assertEquals(List.of("doc"), variablesOf(nodes.get(0)));
			assertEquals("Read {{#node1.doc.url#}} named {{#node1.doc.name#}}", promptTextOf(nodes.get(1)));
		}

		/** 上游 6532：标量输入（text-input）寻不到深一层，修回根。 */
		@Test
		void test_a_dotted_reference_to_a_scalar_start_variable_is_repaired_to_its_root() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(start("topic", "text-input"), node(
					"{\"id\":\"node2\",\"data\":{\"type\":\"llm\",\"prompt_template\":[{\"role\":\"user\",\"text\":\"Use {{#node1.topic.url#}}\"}]}}")));
			VariableReconciler.reconcile(nodes, engine);
			assertEquals(List.of("topic"), variablesOf(nodes.get(0)));
			assertEquals("Use {{#node1.topic#}}", promptTextOf(nodes.get(1)));
		}

		/** 上游 6547：{@code json_object} 的带点引用本来就有效，原样保留。 */
		@Test
		void test_a_json_object_attribute_reference_survives_reconciliation_untouched() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(start("payload", "json_object"), node(
					"{\"id\":\"node2\",\"data\":{\"type\":\"llm\",\"prompt_template\":[{\"role\":\"user\",\"text\":\"Use {{#node1.payload.id#}}\"}]}}")));
			VariableReconciler.reconcile(nodes, engine);
			assertEquals(List.of("payload"), variablesOf(nodes.get(0)));
			assertEquals("Use {{#node1.payload.id#}}", promptTextOf(nodes.get(1)));
		}

		/** 上游 6565：根什么都不指的是编造出来的引用，没有可退的值——原样留着报出来。（错误清单断言归任务 7。） */
		@Test
		void test_a_dotted_root_that_names_nothing_is_still_reported() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(start("topic", "text-input"), node(
					"{\"id\":\"node2\",\"data\":{\"type\":\"llm\",\"prompt_template\":[{\"role\":\"user\",\"text\":\"Use {{#node1.missing.url#}}\"}]}}")));
			VariableReconciler.reconcile(nodes, engine);
			assertEquals(List.of("topic"), variablesOf(nodes.get(0)));
			assertEquals("Use {{#node1.missing.url#}}", promptTextOf(nodes.get(1)));
		}

		/** 上游 6594（5 个 {@code @parametrize} 组合）：无论修好、原样还是报出来，带点的名字永不进输入声明。 */
		@ParameterizedTest
		@CsvSource({"docs, file-list, {{#node1.docs.url#}}", "topic, text-input, {{#node1.topic.url#}}",
				"doc, file, {{#node1.doc.url#}}", "payload, json_object, {{#node1.payload.id#}}",
				"topic, text-input, {{#node1.missing.url#}}"})
		void test_no_dotted_start_reference_ever_injects_a_form_input(String declared, String type, String reference) {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(start(declared, type), node(
					"{\"id\":\"node2\",\"data\":{\"type\":\"llm\",\"prompt_template\":[{\"role\":\"user\",\"text\":\"Use " + reference
							+ "\"}]}}")));

			VariableReconciler.reconcile(nodes, engine);

			assertEquals(List.of(declared), variablesOf(nodes.get(0)));
		}

		/** 上游 6611：code 节点声明的输出<b>就是</b>叫 {@code structured_output} 的对象，选择器是寻址不是修复。 */
		@Test
		void test_an_object_output_named_structured_output_is_addressed_not_repaired() {
			List<Map<String, Object>> nodes = new ArrayList<>(List.of(
					node("{\"id\":\"node2\",\"data\":{\"type\":\"code\",\"outputs\":"
							+ "{\"structured_output\":{\"type\":\"object\",\"children\":null}}}}"),
					node("{\"id\":\"node3\",\"data\":{\"type\":\"end\",\"outputs\":"
							+ "[{\"variable\":\"out\",\"value_selector\":[\"node2\",\"structured_output\",\"headline\"]}]}}")));
			VariableReconciler.reconcile(nodes, engine);
			assertEquals(Json.readList("[\"node2\",\"structured_output\",\"headline\"]"),
					((Map<?, ?>) ((List<?>) ((Map<?, ?>) nodes.get(1).get("data")).get("outputs")).get(0)).get("value_selector"));
		}

		/** 上游 6853（{@code variable} ×{@code reference_form} 四个组合）：声明的 http 输出原样通过。 */
		@ParameterizedTest
		@CsvSource({"body, placeholder", "body, selector", "status_code, placeholder", "status_code, selector"})
		void test_declared_http_output_survives_reconciliation(String variable, String referenceForm) {
			List<Map<String, Object>> nodes = httpNodes(variable, referenceForm);
			List<Map<String, Object>> original = Json.copy(nodes);

			VariableReconciler.reconcile(nodes, engine);

			assertEquals(original, nodes);
		}

		/** 上游 6864（{@code variable} ×{@code reference_form} 六个组合）：未知或更深的别名保持未解析。（错误清单断言归任务 7。） */
		@ParameterizedTest
		@CsvSource({"payload, placeholder", "payload, selector", "result, placeholder", "result, selector",
				"http_response_body.item, placeholder", "http_response_body.item, selector"})
		void test_unknown_or_nested_http_alias_remains_unresolved(String variable, String referenceForm) {
			List<Map<String, Object>> nodes = httpNodes(variable, referenceForm);
			List<Map<String, Object>> original = Json.copy(nodes);

			VariableReconciler.reconcile(nodes, engine);

			assertEquals(original, nodes);
		}

		/** start 节点声明的输入名，按声明顺序（上游 {@code [v["variable"] for v in nodes[0]["data"]["variables"]]}）。 */
		private static List<String> variablesOf(Map<String, Object> node) {
			List<String> names = new ArrayList<>();
			for (Object item : (List<?>) ((Map<?, ?>) node.get("data")).get("variables")) {
				names.add((String) ((Map<?, ?>) item).get("variable"));
			}
			return names;
		}

		/** 节点 {@code prompt_template[0].text}（上游 {@code nodes[i]["data"]["prompt_template"][0]["text"]}）。 */
		private static Object promptTextOf(Map<String, Object> node) {
			return ((Map<?, ?>) ((List<?>) ((Map<?, ?>) node.get("data")).get("prompt_template")).get(0)).get("text");
		}

	}

}
