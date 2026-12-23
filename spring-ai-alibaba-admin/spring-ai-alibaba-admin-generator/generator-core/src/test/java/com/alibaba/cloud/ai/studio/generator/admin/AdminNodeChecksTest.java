package com.alibaba.cloud.ai.studio.generator.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
		// Judge / Classifier 的这几条是拼接文本：admin 把整段作为一个元素放进错误列表，所以期望值是整段（含换行）
		rejects(10018L, "Judge_zMrH", node -> branch(node, "qZWF").put("conditions", List.of()),
				"No.1Branch configuration error：\nNo conditions selected;\n");
		rejects(10018L, "Judge_zMrH", node -> branch(node, "qZWF").put("id", "other"),
				"No.1Branch configuration error：\nThere are one or more conditional branches with no subsequent nodes;\n");
		rejects(10018L, "Judge_zMrH", node -> condition(branch(node, "qZWF"), 0).put("operator", ""),
				"No.1Condition configuration error：\nOperator not selected;\n");
		rejects(10024L, "Classifier_wDI3", node -> param(node).put("conditions", List.of()),
				"[conditions] is missing;\n");
		rejects(10024L, "Classifier_wDI3",
				node -> ((List<Map<String, Object>>) param(node).get("conditions")).get(1).put("subject", ""),
				"[conditions.1.subject] is missing;\n");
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
				.stream().map(m -> { m.put("value", null); return m; }).toList()), "input param [q] is empty or is illegal");
		rejects(10020L, "End_OJNP", node -> data(node).put("node_param", null), "[nodeParam] is null");
		rejects(10018L, "Judge_zMrH", node -> condition(branch(node, "qZWF"), 0).put("left",
				Map.of("value_from", "input", "type", "String")),
				"No.1Condition configuration error：\nThe left value is empty;\n");
	}

	@Test
	void judgeDefaultBranchWithoutEdgeIsRejected() {
		Map<String, Object> graph = AdminSnapshots.load(10018L);
		List<Map<String, Object>> edges = new ArrayList<>(AdminSnapshots.edges(graph));
		edges.removeIf(edge -> "Judge_zMrH_default".equals(edge.get("sourceHandle")));
		String text = String.join("\n", AdminNodeChecks.check(AdminSnapshots.node(graph, "Judge_zMrH"), edges));
		assertTrue(text.contains("[default] The conditional branch does not have a subsequent node;"), text);
	}

	/**
	 * 补审发现的覆盖缺口（任务 6 的修复提交当时没有再复审，2026-12-23 补审时查出）：下面每一条对应的"停掉拒绝"的
	 * 变异，此前都能过全部用例。每条断言的都是<b>完整列表</b>而不是"包含某句"，所以"短路后只报这一句"也一并钉住。
	 */
	@Test
	void everyRejectionBranchStopsPassingWhenItIsSwitchedOff() {
		String base = "input param [%s] is empty or is illegal";
		// 基类输入检查是各类型各自调用一次的，逐类钉住（此前只有 Script 的被钉住）
		assertEquals(List.of(base.formatted("city")),
				checkAfter(10025L, "Parallel_VypS", node -> input(node).get(0).put("value", null)));
		assertEquals(List.of(base.formatted("query")),
				checkAfter(10007L, "MCP_TnJt", node -> input(node).get(0).put("value", null)));
		assertEquals(List.of(base.formatted("encode")),
				checkAfter(10011L, "Plugin_VgX0", node -> input(node).get(0).put("value", null)));
		assertEquals(List.of(base.formatted("input")),
				checkAfter(10024L, "Classifier_wDI3", node -> input(node).get(0).put("value", null)));
		assertEquals(List.of(base.formatted("cities")),
				checkAfter(10021L, "Iterator_NTHb", node -> input(node).get(0).put("value", null)));
		// 10018 的 Judge 没有 input_params，自己放一项（值缺失）
		assertEquals(List.of(base.formatted("input1")),
				checkAfter(10018L, "Judge_zMrH", node -> data(node).put("input_params", List.of(nullValued("input1")))));
		// AppComponent 不在样例里，用合成节点
		Map<String, Object> component = syntheticNode("AppComponent", List.of(nullValued("input1")),
				Map.of("code", "c", "type", "basic", "output_type", "text"));
		assertEquals(List.of(base.formatted("input1")), AdminNodeChecks.check(component, List.of()));
		// ParameterExtractor 的模型配置
		assertEquals(List.of("[modelConfig] is missing"),
				checkAfter(10027L, "ParameterExtractor_PDbI", node -> param(node).remove("model_config")));
		// API：params 与 headers 各自跑一遍输入检查，断言整句
		assertEquals(List.of(base.formatted("q")),
				checkAfter(10015L, "API_DQrL", node -> param(node).put("params", List.of(nullValued("q")))));
		assertEquals(List.of(base.formatted("h")),
				checkAfter(10015L, "API_DQrL", node -> param(node).put("headers", List.of(nullValued("h")))));
		// Output 不在样例里：两条规则，以及 node_param 为 null 时的短路
		Map<String, Object> output = syntheticNode("Output", List.of(), Map.of("output", "${LLM_9V8G.output}"));
		assertTrue(AdminNodeChecks.check(output, List.of()).isEmpty());
		data(output).put("node_param", new LinkedHashMap<>(Map.of("output", "")));
		assertEquals(List.of("[output] is empty"), AdminNodeChecks.check(output, List.of()));
		data(output).put("node_param", null);
		assertEquals(List.of("[nodeParam] is null"), AdminNodeChecks.check(output, List.of()));
		// End：node_param 为 null 时只报这一句（去掉 return 会再多报一句 [output] is empty）
		assertEquals(List.of("[nodeParam] is null"),
				checkAfter(10020L, "End_OJNP", node -> data(node).put("node_param", null)));
		// Judge：条件缺 left 时走的是补上的空值保护，报文案而不是空指针。right 必须在场，否则第三处判定会先短路
		assertEquals(List.of("No.1Condition configuration error：\nThe left value is empty;\n"), checkAfter(10018L, "Judge_zMrH", node -> {
			Map<String, Object> c = condition(branch(node, "qZWF"), 0);
			c.put("left", null);
			c.put("right", Map.of("value_from", "input", "type", "String", "value", "x"));
		}));
	}

	/**
	 * Judge 的第三处判定是类注释里点名"要照源码来"的那一处：源码写的是 {@code right == null || left.getValue() == null}
	 * ——判的其实是<b>左值</b>，所以左值为空时同一句 {@code The left value is empty;} 会出现两遍；右值缺失、算子又需要
	 * 右值时，报的也是这一句。此前没有任何用例走到这里：把这一处删掉、改文案、或者"修好"成判右值，都能过全部测试。
	 * 期望值照 {@code JudgeExecuteProcessor#checkNodeParam} 的算法推导。
	 */
	@Test
	void judgeThirdSiteKeepsTheSourceJudgement() {
		String prefix = "No.1Condition configuration error：\n";
		String line = "The left value is empty;\n";
		Map<String, Object> right = Map.of("value_from", "input", "type", "String", "value", "x");
		// 左值为空、算子需要右值、右值完好：同一句出现两遍（"修好"成判右值的话只有一遍）
		assertEquals(List.of(prefix + line + line), checkAfter(10018L, "Judge_zMrH", node -> {
			Map<String, Object> c = condition(branch(node, "qZWF"), 0);
			c.put("left", Map.of("value_from", "refer", "type", "String"));
			c.put("operator", "eq");
			c.put("right", right);
		}));
		// 左值完好、算子不需要右值、right 缺失：什么都不报（那四个算子豁免）
		assertEquals(List.of(),
				checkAfter(10018L, "Judge_zMrH", node -> condition(branch(node, "qZWF"), 0).put("right", null)));
		// 这个豁免不区分大小写（源码用的是 equalsIgnoreCase）：算子写成 IsNotNull、right 缺失，同样什么都不报
		assertEquals(List.of(), checkAfter(10018L, "Judge_zMrH", node -> {
			Map<String, Object> c = condition(branch(node, "qZWF"), 0);
			c.put("operator", "IsNotNull");
			c.put("right", null);
		}));
		// 左值为空、算子没选：只报左值和算子两句，第三处不再重复（算子空白时它不触发）
		assertEquals(List.of(prefix + line + "Operator not selected;\n"), checkAfter(10018L, "Judge_zMrH", node -> {
			Map<String, Object> c = condition(branch(node, "qZWF"), 0);
			c.put("left", Map.of("value_from", "refer", "type", "String"));
			c.put("operator", "");
			c.put("right", right);
		}));
		// 左值完好、算子需要右值、right 缺失：报的是"左值为空"这一句——源码的疏忽，照抄
		assertEquals(List.of(prefix + line), checkAfter(10018L, "Judge_zMrH", node -> {
			Map<String, Object> c = condition(branch(node, "qZWF"), 0);
			c.put("operator", "eq");
			c.put("right", null);
		}));
	}

	/**
	 * Judge 的拼接文本整串钉住。此前每一句都只被"包含某句"断言过，前缀怎么插、序号怎么排没有测试。源码里：
	 * [1] 非 default 分支出了错，{@code "No.<序号>Branch configuration error："} 被插在整段最前面，序号从 1 起、
	 * 按非 default 分支的次序；[2] 条件段里 {@code needSubPrefix} 一旦为真，后面每个条件都会再插一遍前缀，哪怕那个
	 * 条件自己没有错。这两处是照源码来的，不是可以"修好"的毛病——用户在 admin 里看到的就是这段文字。
	 * <p>
	 * 期望值是照着 {@code JudgeExecuteProcessor#checkNodeParam}（:620-717）的算法推出来的，不是照着镜像的输出抄的。
	 */
	@Test
	@SuppressWarnings("unchecked")
	void judgeComposedTextMatchesAdminByteForByte() {
		Map<String, Object> graph = AdminSnapshots.load(10018L);
		List<Map<String, Object>> edges = AdminSnapshots.edges(graph);
		// [1] 一条出边都没有：非 default 分支的前缀在最前面，后面是默认分支那一句
		assertEquals(
				List.of("No.1Branch configuration error：\nThere are one or more conditional branches with no subsequent nodes;\n"
						+ "[default] The conditional branch does not have a subsequent node;"),
				AdminNodeChecks.check(AdminSnapshots.deepCopy(AdminSnapshots.node(graph, "Judge_zMrH")), List.of()));
		// [2] 第一个条件没选算子、第二个条件完全正常：第二个条件前面也被插了一遍前缀
		Map<String, Object> two = AdminSnapshots.deepCopy(AdminSnapshots.node(graph, "Judge_zMrH"));
		List<Map<String, Object>> conditions = new ArrayList<>((List<Map<String, Object>>) branch(two, "qZWF").get("conditions"));
		Map<String, Object> broken = AdminSnapshots.deepCopy(conditions.get(0));
		broken.put("operator", "");
		conditions.add(0, broken);
		branch(two, "qZWF").put("conditions", conditions);
		assertEquals(List.of("No.2Condition configuration error：\nNo.1Condition configuration error：\nOperator not selected;\n"),
				AdminNodeChecks.check(two, edges));
		// [1] 的序号按非 default 分支的次序从 1 起：多加一个既没有出边也没有条件的分支，它是第 2 个
		Map<String, Object> three = AdminSnapshots.deepCopy(AdminSnapshots.node(graph, "Judge_zMrH"));
		List<Map<String, Object>> branches = new ArrayList<>((List<Map<String, Object>>) param(three).get("branches"));
		branches.add(new LinkedHashMap<>(Map.of("id", "other")));
		param(three).put("branches", branches);
		assertEquals(
				List.of("No.2Branch configuration error：\nThere are one or more conditional branches with no subsequent nodes;\n"
						+ "No conditions selected;\n"),
				AdminNodeChecks.check(three, edges));
	}

	/**
	 * admin 的 {@code checkNodeParam} 在三处会空指针——发布直接失败，而且没有任何文案：VariableHandle 缺
	 * {@code type}（{@code :250}）、Judge 缺 {@code branches}（{@code :628-629}）、Iterator 整个 {@code node_param}
	 * 缺失（{@code :1126}）。镜像不抛，但 {@code paramOf} 的文档承诺"缺 {@code node_param} 必报出错误"，而这三处
	 * 按各自的规则一条都不会报，所以必须显式补一条（文案是镜像自拟的，admin 没有）。
	 * <p>
	 * 任务 10 的审查者发现了第一处，另外两处是顺着同一条承诺把十类处理器逐个读一遍扫出来的。每条都同时钉住
	 * "不崩的边界"，防止补过了头、变得比 admin 更严。
	 */
	@Test
	void nodesThatCrashAdminsCheckAreRejectedInsteadOfPassed() {
		// VariableHandle：三个 else if 在 type 缺失时一条都不命中；整个 node_param 缺失同理
		assertEquals(List.of("[type] is missing"),
				checkAfter(10014L, "VariableHandle_SIIq", node -> param(node).remove("type")));
		assertEquals(List.of("[type] is missing"),
				checkAfter(10014L, "VariableHandle_SIIq", node -> data(node).remove("node_param")));
		// 边界：admin 判的是 type == null（"".equals(...) 不抛），空串它不拦，镜像也不拦
		rejects(10014L, "VariableHandle_SIIq", node -> param(node).put("type", ""), null);
		// Judge：两段循环都以 branches 为准；整个 node_param 缺失同理
		assertEquals(List.of("[branches] is missing"),
				checkAfter(10018L, "Judge_zMrH", node -> param(node).remove("branches")));
		assertEquals(List.of("[branches] is missing"),
				checkAfter(10018L, "Judge_zMrH", node -> data(node).remove("node_param")));
		// 边界：空数组不抛也不拦（非 default 列表为空、也找不到 default 分支），镜像同样放行
		rejects(10018L, "Judge_zMrH", node -> param(node).put("branches", List.of()), null);
		// Iterator：node_param 缺失但输入齐全时，唯一可报的规则（byArray 且输入为空）不会报
		assertEquals(List.of("[nodeParam] is null"),
				checkAfter(10021L, "Iterator_NTHb", node -> data(node).remove("node_param")));
		// 边界：已经报出 admin 那句时不叠加
		assertEquals(List.of("input_params is required"), checkAfter(10021L, "Iterator_NTHb", node -> {
			data(node).remove("node_param");
			data(node).put("input_params", List.of());
		}));
		// 实测（用 admin 自己的 JsonUtils 与 NodeParam 类）：iterator_type 显式为 null 时 Jackson 仍保留字段默认值
		// byArray，admin 不崩；镜像把非字符串一律按 byArray 处理，与此一致
		rejects(10021L, "Iterator_NTHb", node -> param(node).put("iterator_type", null), null);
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
	 * 加载样例 → 深拷贝目标节点 → 先断言改动前基线本就通过 → 执行改动 → 断言镜像的<b>整个错误列表恰好是</b>
	 * {@code expectedError} 这一个元素（{@code expectedError} 为 {@code null} 表示"改动后仍不应有错误"）。
	 * <p>
	 * 判的是整个列表，不是"包含某句"：句尾多一个字符、或者多报一句，都过不了。Judge / Classifier 的拼接文本在 admin 里
	 * 是作为一个元素放进错误列表的，所以这里的期望值写整段，含换行。边直接从样例传入（Judge / Classifier 的出边检查
	 * 依赖它）；节点深拷贝后再改，避免污染同一次加载出来的图。
	 * @param versionId 样例版本号
	 * @param nodeId 目标节点 id
	 * @param mutation 对节点副本的改动
	 * @param expectedError 期望的唯一一条错误原文；{@code null} 表示期望无错误
	 */
	private static void rejects(long versionId, String nodeId, Consumer<Map<String, Object>> mutation,
			String expectedError) {
		List<String> errors = checkAfter(versionId, nodeId, mutation);
		if (expectedError == null) {
			assertTrue(errors.isEmpty(), () -> nodeId + " should stay valid but got: " + errors);
		}
		else {
			assertEquals(List.of(expectedError), errors, () -> nodeId + " after the mutation");
		}
	}

	/**
	 * 加载样例 → 深拷贝目标节点 → 断言改动前基线本就通过 → 执行改动 → 返回镜像的<b>完整</b>错误列表。
	 * <p>
	 * 给需要断言精确列表（而不只是"包含某句"）的用例用；{@link #rejects} 也是经它取结果的。
	 * @param versionId 样例版本号
	 * @param nodeId 目标节点 id
	 * @param mutation 对节点副本的改动
	 * @return 改动后 {@code AdminNodeChecks.check} 的错误列表
	 */
	private static List<String> checkAfter(long versionId, String nodeId, Consumer<Map<String, Object>> mutation) {
		Map<String, Object> graph = AdminSnapshots.load(versionId);
		List<Map<String, Object>> edges = AdminSnapshots.edges(graph);
		Map<String, Object> node = AdminSnapshots.deepCopy(AdminSnapshots.node(graph, nodeId));
		assertTrue(AdminNodeChecks.check(node, edges).isEmpty(),
				() -> "baseline must be clean: " + nodeId + " " + AdminNodeChecks.check(node, edges));
		mutation.accept(node);
		return AdminNodeChecks.check(node, edges);
	}

	/** 一项 {@code input_params} 条目，值为 {@code null}（只带 key / value_from / type）。 */
	private static Map<String, Object> nullValued(String key) {
		Map<String, Object> entry = new LinkedHashMap<>();
		entry.put("key", key);
		entry.put("value_from", "input");
		entry.put("type", "String");
		return entry;
	}

	/**
	 * 流水线内部形状的合成节点，给样例里没有的类型（AppComponent、Output）用：
	 * {@code {id, type: "custom", data: {type, input_params, output_params, node_param}}}。
	 */
	private static Map<String, Object> syntheticNode(String type, List<Map<String, Object>> inputParams,
			Map<String, Object> nodeParam) {
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("type", type);
		data.put("input_params", new ArrayList<>(inputParams));
		data.put("output_params", new ArrayList<>());
		data.put("node_param", new LinkedHashMap<>(nodeParam));
		Map<String, Object> node = new LinkedHashMap<>();
		node.put("id", type + "_K3mP");
		node.put("type", "custom");
		node.put("data", data);
		return node;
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

	/**
	 * MCP 的 NodeParam 没声明 retry_config / try_catch_config，但运行时按原始 Map 读它们且支持集含 MCP
	 * （AbstractExecuteProcessor:247、:312；CommonConfig:96-103）。生成器给 MCP 节点配重试或 failBranch
	 * 是合法的，镜像不能把它们当未知键。样例里的 MCP 节点不带这两键，所以样例扫描盖不到。
	 */
	@Test
	void mcpAcceptsTheRetryAndTryCatchKeysTheRuntimeHonours() {
		// 钉住精确集合：只查"这几个键在表里"拦不住表里多塞一个键，而多塞的键同样会让无效配置被放行
		assertEquals(Set.of("server_code", "server_name", "tool_name", "retry_config", "try_catch_config"),
				AdminNodeChecks.NODE_PARAM_KEYS.get("MCP"));
		Map<String, Object> nodeParam = new java.util.LinkedHashMap<>();
		nodeParam.put("server_code", "s");
		nodeParam.put("server_name", "n");
		nodeParam.put("tool_name", "t");
		nodeParam.put("retry_config", Map.of("retry_enabled", false));
		nodeParam.put("try_catch_config", Map.of("strategy", "failBranch"));
		assertTrue(AdminNodeChecks.unknownNodeParamKeys("MCP", nodeParam).isEmpty());
		nodeParam.put("not_a_real_key", 1);
		assertEquals(List.of("not_a_real_key"), AdminNodeChecks.unknownNodeParamKeys("MCP", nodeParam));
	}
}

