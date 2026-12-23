package com.alibaba.cloud.ai.studio.generator.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * {@link AdminNodeChecks}：逐节点发布校验镜像与 {@code node_param} 允许键表。
 *
 * <p>
 * 两条互相独立的断言：
 * <ul>
 * <li><b>黄金测试</b>：13 份完整、手工绘制且能在 admin 里运行的真实样例，<b>每个节点</b>都要通过 {@code check}
 * 且 {@code unknownNodeParamKeys} 为空。这一条同时钉住"镜像不过严"（真实数据不被误判）与"允许键表不漏"
 * （真实出现的键都在表内）；</li>
 * <li><b>反用例</b>：逐条改动真实样例，断言镜像报出的正是 admin 源码里那句原文（{@code rejects} 会先断言
 * 改动前基线本就通过）。</li>
 * </ul>
 *
 * <p>
 * 期望值取自计划 3·任务 6；文案逐字来自 admin 的处理器的 {@code checkNodeParam} / {@code checkInputParams}。
 */
class AdminNodeChecksTest {

	@ParameterizedTest
	@MethodSource("completeSnapshots")
	void everyNodeOfEveryCompleteSamplePasses(long versionId) {
		Map<String, Object> graph = AdminSnapshots.load(versionId);
		List<Map<String, Object>> edges = AdminSnapshots.edges(graph);
		for (Map<String, Object> node : AdminSnapshots.nodes(graph)) {
			assertTrue(AdminNodeChecks.check(node, edges).isEmpty(),
					() -> "snapshot " + versionId + " node " + node.get("id") + ": " + AdminNodeChecks.check(node, edges));
			Map<String, Object> nodeParam = nodeParam(node);
			assertTrue(AdminNodeChecks.unknownNodeParamKeys(type(node), nodeParam).isEmpty(),
					() -> "snapshot " + versionId + " node " + node.get("id"));
		}
	}

	static Stream<Long> completeSnapshots() {
		return AdminSnapshots.COMPLETE.stream();
	}

	@Test
	@SuppressWarnings("unchecked")
	void eachRuleRejectsWhatAdminRejects() {
		rejects(10020L, "LLM_9V8G", node -> param(node).remove("model_config"), "[modelConfig] is missing");
		rejects(10020L, "LLM_9V8G", node -> {
			param(node).put("prompt_content", "");
			param(node).put("sys_prompt_content", "");
		}, "[User Prompt] and [System Prompt] are not empty at the same time");
		// 系统提示词还在，单个用户提示词为空不算错（null 表示"不应有错误"）
		rejects(10020L, "LLM_9V8G", node -> param(node).put("prompt_content", ""), null);
		rejects(10005L, "Script_Ylz6", node -> param(node).put("script_content", " "), "[Script] is empty");
		rejects(10005L, "Script_Ylz6", node -> input(node).get(0).put("value", null),
				"input param [input1] is empty or is illegal");
		// Retrieval 覆写了 checkInputParams（RetrievalExecuteProcessor:157-165），所以它的输入错误是
		// "Input is empty" 而不是基类那句（计划这里写的是基类文案，与源码不符；以源码为准）
		rejects(10026L, "Retrieval_sjVQ", node -> input(node).get(0).put("value", null), "Input is empty");
		rejects(10018L, "Judge_zMrH", node -> branch(node, "qZWF").put("conditions", List.of()),
				"No conditions selected;");
		rejects(10018L, "Judge_zMrH", node -> branch(node, "qZWF").put("id", "other"),
				"There are one or more conditional branches with no subsequent nodes;");
		rejects(10018L, "Judge_zMrH", node -> condition(branch(node, "qZWF"), 0).put("operator", ""),
				"Operator not selected;");
		rejects(10024L, "Classifier_wDI3", node -> param(node).put("conditions", List.of()),
				"[conditions] is missing;");
		rejects(10024L, "Classifier_wDI3",
				node -> ((List<Map<String, Object>>) param(node).get("conditions")).get(1).put("subject", ""),
				"[conditions.1.subject] is missing;");
		rejects(10024L, "Classifier_wDI3", node -> param(node).remove("model_config"), "[modelConfig] is missing");
		rejects(10027L, "ParameterExtractor_PDbI", node -> param(node).put("instruction", ""),
				"[instruction] is empty");
		rejects(10014L, "VariableHandle_SIIq", node -> param(node).put("template_content", ""),
				"Text content is empty");
		rejects(10014L, "VariableHandle_SIIq", node -> {
			param(node).put("type", "json");
			param(node).put("json_params", List.of());
		}, "No variables added");
		rejects(10014L, "VariableHandle_SIIq", node -> {
			param(node).put("type", "group");
			param(node).put("groups", List.of());
		}, "Group content is empty");
		rejects(10016L, "VariableAssign_HM3r", node -> param(node).put("inputs", List.of()), "No variables added");
		// left 有 key 但没有 value（样例的 left 本来连 key 都没有，所以自己放一个带 key 的）
		rejects(10016L, "VariableAssign_HM3r",
				node -> ((Map<String, Object>) ((List<?>) param(node).get("inputs")).get(0)).put("left",
						Map.of("key", "target", "value_from", "refer", "type", "String")), "[target] is empty");
		rejects(10021L, "Iterator_NTHb", node -> data(node).put("input_params", List.of()),
				"input_params is required");
		rejects(10021L, "Iterator_NTHb", node -> {
			param(node).put("iterator_type", "byCount");
			param(node).remove("count_limit");
		}, "count_limit is required");
		rejects(10020L, "End_OJNP", node -> param(node).put("text_template", ""), "[output] is empty");
		rejects(10027L, "End_EOmR", node -> {
			param(node).put("output_type", "json");
			param(node).put("json_params", List.of());
		}, "[output] is empty");
		// 审查者指出这几个分支此前没有 rejects 覆盖：回归里"不再拒绝"也能过全部测试
		rejects(10026L, "Retrieval_sjVQ", node -> param(node).put("knowledge_base_ids", List.of()), "[KnowledgeBase] is null");
		rejects(10015L, "API_DQrL", node -> param(node).put("method", "HEAD"), "only POST/GET/PUT/DELETE/PATCH support");
		// 10015 的 node_param.params 是空数组，所以这里自己放一项再把它置空
		rejects(10015L, "API_DQrL", node -> param(node).put("params",
				new java.util.ArrayList<>(List.of(new java.util.LinkedHashMap<>(Map.of("key", "q", "value_from", "input", "value", "1"))))
				.stream().map(m -> { m.put("value", null); return m; }).toList()), "input param [");
		rejects(10020L, "End_OJNP", node -> data(node).put("node_param", null), "[nodeParam] is null");
		rejects(10018L, "Judge_zMrH", node -> condition(branch(node, "qZWF"), 0).put("left",
				Map.of("value_from", "input", "type", "String")), "The left value is empty");
	}

	@Test
	void judgeDefaultBranchWithoutEdgeIsRejected() {
		Map<String, Object> graph = AdminSnapshots.load(10018L);
		List<Map<String, Object>> edges = new ArrayList<>(AdminSnapshots.edges(graph));
		edges.removeIf(edge -> "Judge_zMrH_default".equals(edge.get("sourceHandle")));
		String text = String.join("\n", AdminNodeChecks.check(AdminSnapshots.node(graph, "Judge_zMrH"), edges));
		assertTrue(text.contains("[default] The conditional branch does not have a subsequent node;"), text);
	}

	@Test
	void inputStartAndMarkersOnlyHaveTheBaseCheck() {
		for (long versionId : AdminSnapshots.COMPLETE) {
			for (Map<String, Object> node : AdminSnapshots.nodes(AdminSnapshots.load(versionId))) {
				// 传空边列表也要恒通过：这几类在 admin 里只有基类的 checkNodeParam（无输入检查、无出边检查）
				if (List.of("Start", "IteratorStart", "IteratorEnd", "ParallelStart", "ParallelEnd").contains(type(node))) {
					assertTrue(AdminNodeChecks.check(node, List.of()).isEmpty(),
							() -> "snapshot " + versionId + " " + node.get("id"));
				}
			}
		}
	}

	@Test
	void unknownNodeParamKeysAreReported() {
		assertEquals(List.of("prompt_template"),
				AdminNodeChecks.unknownNodeParamKeys("LLM", Map.of("prompt_template", "x", "prompt_content", "y")));
		assertTrue(AdminNodeChecks.unknownNodeParamKeys("Start", Map.of()).isEmpty());
	}

	/**
	 * 加载样例 → 深拷贝目标节点 → 先断言改动前基线本就通过 → 执行改动 → 断言镜像的拼接文本包含期望片段
	 * （{@code expectedFragment} 为 {@code null} 表示"改动后仍不应有错误"）。
	 *
	 * <p>
	 * 边直接从样例传入（Judge / Classifier 的出边检查依赖它）；节点深拷贝后再改，避免污染同一次加载出来的图。
	 * @param versionId 样例版本号
	 * @param nodeId 目标节点 id
	 * @param mutation 对节点副本的改动
	 * @param expectedFragment 期望出现在错误文本里的原文片段；{@code null} 表示期望无错误
	 */
	private static void rejects(long versionId, String nodeId, Consumer<Map<String, Object>> mutation,
			String expectedFragment) {
		Map<String, Object> graph = AdminSnapshots.load(versionId);
		List<Map<String, Object>> edges = AdminSnapshots.edges(graph);
		Map<String, Object> node = AdminSnapshots.deepCopy(AdminSnapshots.node(graph, nodeId));
		assertTrue(AdminNodeChecks.check(node, edges).isEmpty(),
				() -> "baseline must be clean: " + nodeId + " " + AdminNodeChecks.check(node, edges));
		mutation.accept(node);
		List<String> errors = AdminNodeChecks.check(node, edges);
		if (expectedFragment == null) {
			assertTrue(errors.isEmpty(), () -> nodeId + " should stay valid but got: " + errors);
		}
		else {
			assertTrue(String.join("\n", errors).contains(expectedFragment),
					() -> nodeId + " expected [" + expectedFragment + "] in " + errors);
		}
	}

	/** 节点的 {@code data} 子树。 */
	@SuppressWarnings("unchecked")
	private static Map<String, Object> data(Map<String, Object> node) {
		return (Map<String, Object>) node.get("data");
	}

	/** 节点的 {@code data.type}。 */
	private static String type(Map<String, Object> node) {
		return (String) data(node).get("type");
	}

	/** 节点的 {@code data.node_param}（可写）。 */
	@SuppressWarnings("unchecked")
	private static Map<String, Object> param(Map<String, Object> node) {
		return (Map<String, Object>) data(node).get("node_param");
	}

	/** 节点的 {@code data.input_params}（可写）。 */
	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> input(Map<String, Object> node) {
		return (List<Map<String, Object>>) data(node).get("input_params");
	}

	/** {@code node_param} 或 {@code data.node_param} 里 {@code id} 相同的那一项分支。 */
	@SuppressWarnings("unchecked")
	private static Map<String, Object> branch(Map<String, Object> node, String branchId) {
		for (Map<String, Object> candidate : (List<Map<String, Object>>) param(node).get("branches")) {
			if (branchId.equals(candidate.get("id"))) {
				return candidate;
			}
		}
		throw new IllegalArgumentException("branch not found: " + branchId);
	}

	/** 分支里下标为 {@code index} 的那条条件。 */
	@SuppressWarnings("unchecked")
	private static Map<String, Object> condition(Map<String, Object> branch, int index) {
		return ((List<Map<String, Object>>) branch.get("conditions")).get(index);
	}

	/** 节点的 {@code data.node_param}（只读取用）。 */
	private static Map<String, Object> nodeParam(Map<String, Object> node) {
		return (Map<String, Object>) data(node).get("node_param");
	}

}
