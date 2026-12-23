package com.alibaba.cloud.ai.studio.generator.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * {@link AdminNodeSnippets}：基础/输出类、控制流与数据/工具类节点的 builder 速查片段。
 *
 * <p>
 * 每条速查片段都过两道关：示例 JSON 是严格 JSON 且只含 {@code input_params} / {@code output_params} /
 * {@code node_param} 三键；把示例包成内部形状的节点后能通过 {@link AdminNodeChecks#check}、它的
 * {@code node_param} 键都在 {@link AdminNodeChecks#unknownNodeParamKeys} 的允许表内、且不含 {@code block}
 * （运行时不认识的键会被静默忽略，等于用户的配置丢了）。规则正文必须写全计划 §3 的硬规则。
 *
 * <p>
 * 期望值取自计划 3·任务 8（六类基础/输出）、任务 9（Judge / Classifier / Iterator / Parallel 四类控制流）与
 * 任务 10（VariableHandle / VariableAssign / ParameterExtractor / MCP / API / Plugin / AppComponent / Input
 * 八类数据与工具）：五个参数化用例各跑 {@code basicTypes()} ∪ {@code controlFlowTypes()} ∪
 * {@code dataAndToolTypes()} 共 18 类（即 {@link AdminNodeTypes#plannerVocabulary()} 的全部成员），控制流的
 * Judge 出边在用例里按 {@link AdminBranchHandles} 连上。
 */
class AdminNodeSnippetsTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	/** admin {@code JudgeOperator} 的 17 个算子拼写（规则正文与示例须逐个覆盖）。 */
	private static final List<String> JUDGE_OPERATORS = List.of("equals", "notEquals", "isNull", "isNotNull", "greater",
			"greaterAndEqual", "less", "lessAndEqual", "isTrue", "isFalse", "lengthEquals", "lengthGreater",
			"lengthGreaterAndEqual", "lengthLess", "lengthLessAndEqual", "contains", "notContains");

	static Stream<String> basicTypes() {
		return Stream.of("Start", "LLM", "Retrieval", "Script", "End", "Output");
	}

	static Stream<String> controlFlowTypes() {
		return Stream.of("Judge", "Classifier", "Iterator", "Parallel");
	}

	/** 任务 10 新增的八类：变量、参数抽取与工具类节点。 */
	static Stream<String> dataAndToolTypes() {
		return Stream.of("VariableHandle", "VariableAssign", "ParameterExtractor", "MCP", "API", "Plugin", "AppComponent",
				"Input");
	}

	/** 任务 8 的六类 + 任务 9 的四类 + 任务 10 的八类：四个参数化用例统一跑这 18 类。 */
	static Stream<String> allTypes() {
		return Stream.concat(basicTypes(), Stream.concat(controlFlowTypes(), dataAndToolTypes()));
	}

	@ParameterizedTest
	@MethodSource("allTypes")
	void exampleIsStrictJsonWithOnlyTheThreeConfigKeys(String type) throws Exception {
		JsonNode example = MAPPER.readTree(AdminNodeSnippets.exampleConfig(type));
		assertEquals(List.of("input_params", "output_params", "node_param"), fieldNames(example));
		for (JsonNode p : example.get("input_params")) {
			assertTrue(p.hasNonNull("key"), type);
			assertTrue(p.hasNonNull("value_from"), type);
		}
		for (JsonNode p : example.get("output_params")) {
			assertTrue(p.hasNonNull("key"), type + " output_params");
		}
	}

	@ParameterizedTest
	@MethodSource("allTypes")
	void examplePassesTheAdminPublishChecks(String type) throws Exception {
		Map<String, Object> node = wrap(type, AdminNodeSnippets.exampleConfig(type));
		List<Map<String, Object>> edges = "End".equals(type) ? List.of() : outgoingEdges(node);
		assertTrue(AdminNodeChecks.check(node, edges).isEmpty(),
				() -> type + ": " + AdminNodeChecks.check(node, edges));
		assertTrue(AdminNodeChecks.unknownNodeParamKeys(type, nodeParam(node)).isEmpty(), type);
		assertFalse(nodeParam(node).containsKey("block"), type);
		if ("Judge".equals(type)) {
			// Judge 的每个声明分支都要有出边，否则报 "no subsequent nodes" / "does not have a subsequent node"。
			// 注：任务简报/计划要求对 Judge 与 Classifier 都做这条断言，但镜像与源码一致——只有
			// JudgeExecuteProcessor 检查分支出边，ClassifierExecuteProcessor 不检查（它只做输入检查 +
			// model_config + conditions[].subject）。故此处只对 Judge 断言，Classifier 不连边时本就无错可断。
			List<String> errors = AdminNodeChecks.check(node, List.of());
			assertFalse(errors.isEmpty(), type);
			String joined = String.join("\n", errors);
			assertTrue(joined.contains("no subsequent nodes") || joined.contains("does not have a subsequent node"),
					() -> type + ": " + joined);
		}
	}

	@ParameterizedTest
	@MethodSource("allTypes")
	void everyInputParamCarriesAnExplicitValueFrom(String type) throws Exception {
		JsonNode example = MAPPER.readTree(AdminNodeSnippets.exampleConfig(type));
		walkInputParams(example.get("node_param"), p -> assertTrue(p.hasNonNull("value_from"), type + " " + p));
	}

	/**
	 * 版式：规则正文整段进提示词，项目符号必须在第 0 列（文本块里多缩进一个空格，整行就悄悄变成了续行），
	 * 不许有制表符和行尾空格；唯一的缩行是有意的两空格子行（Judge、VariableHandle 各有几行）。
	 * <p>
	 * 收尾复审实测：项目符号前多一个空格时没有任何测试会失败。
	 * <p>
	 * 行尾空格那条断言针对的是拼接进来的文本：文本块里的行尾空格 javac 会直接去掉（实测，JDK 17.0.18），
	 * 在文本块里写了也到不了输出。
	 */
	@ParameterizedTest
	@MethodSource("allTypes")
	void everyRuleLineIsAColumnZeroBulletOrATwoSpaceSubLine(String type) {
		String rules = AdminNodeSnippets.rules(type);
		assertFalse(rules.contains("\t"), () -> type + ": a rule line contains a tab");
		assertFalse(rules.contains("\r"), type);
		for (String line : rules.split("\n", -1)) {
			assertFalse(!line.isEmpty() && !line.equals(line.stripTrailing()),
					() -> type + ": trailing whitespace in: [" + line + "]");
			if (line.isEmpty()) {
				continue;
			}
			assertTrue(line.startsWith("- ") || line.startsWith("  ") && !line.startsWith("   "),
					() -> type + ": neither a column-0 bullet nor a two-space sub-line: [" + line + "]");
		}
	}

	@ParameterizedTest
	@MethodSource("allTypes")
	void rulesStateTheHardRules(String type) {
		String rules = AdminNodeSnippets.rules(type);
		assertTrue(rules.contains("${"), type); // 引用写法
		switch (type) {
			case "LLM" -> {
				assertTrue(rules.contains("prompt_content") && rules.contains("sys_prompt_content")
						&& rules.contains("model_config"));
				assertTrue(rules.toLowerCase().contains("example")); // "示例输出块里不要写占位符"
			}
			case "Retrieval" -> assertTrue(rules.contains("knowledge_base_ids") && rules.contains("${sys.query}"));
			case "Script" -> {
				assertTrue(rules.contains("main()"));
				assertTrue(rules.contains("output_params"));
			}
			case "End" -> assertTrue(
					rules.contains("text_template") && rules.contains("json_params") && rules.contains("output_type"));
			case "Output" -> assertTrue(rules.contains("successor")); // Output 之后必须有后继节点
			case "Start" -> assertTrue(rules.contains("output_params") && rules.contains("Array<String>"));
			case "Judge" -> {
				assertTrue(rules.contains("\"default\"")); // 必须含 default 分支
				assertTrue(rules.contains("source_handle")); // HANDLE CONTRACT
				assertTrue(rules.contains("17")); // 必须提到 17 个算子
				for (String op : JUDGE_OPERATORS) {
					assertTrue(rules.contains(op), op);
				}
			}
			case "Classifier" -> assertTrue(rules.contains("conditions[0]") && rules.contains("default")
					&& rules.contains("subject"));
			case "Iterator" -> assertTrue(rules.contains("${") && rules.contains("index"));
			case "Parallel" -> assertTrue(rules.contains("concurrent_size"));
			case "VariableHandle" -> assertTrue(rules.contains("template") && rules.contains("json") && rules.contains("group")
					&& rules.contains("group_strategy"));
			case "VariableAssign" -> assertTrue(rules.contains("conversation.") && rules.contains("value_from"));
			case "ParameterExtractor" -> assertTrue(rules.contains("extract_params") && rules.contains("model_config"));
			case "MCP" -> assertTrue(rules.contains("server_code") && rules.contains("tool_name")
					&& rules.contains("input_params"));
			case "API" -> assertTrue(rules.contains("authorization") && rules.contains("NoAuth") && rules.contains("placeholder"));
			case "Plugin" -> assertTrue(rules.contains("plugin_id") && rules.contains("tool_id") && rules.contains("tool_name"));
			case "AppComponent" -> assertTrue(rules.contains("code") && rules.contains("type"));
			case "Input" -> assertTrue(rules.contains("pause") && rules.contains("output_params"));
			default -> fail("unexpected type " + type);
		}
	}

	@Test
	void snippetLooksLikeDifySnippets() throws Exception {
		String s = AdminNodeSnippets.snippet("LLM");
		assertTrue(s.startsWith("- LLM:\n"));
		String firstJsonLine = s.split("\n")[1];
		assertEquals(AdminNodeSnippets.exampleConfig("LLM"), firstJsonLine); // 第二行是紧凑 JSON
		assertEquals("- LLM: emit the minimum valid config fields.", AdminNodeSnippets.fallbackSnippet("LLM"));
	}

	@Test
	void unknownTypesAreRejected() {
		assertThrows(IllegalArgumentException.class, () -> AdminNodeSnippets.exampleConfig("AppCustom"));
		assertThrows(IllegalArgumentException.class, () -> AdminNodeSnippets.rules("IteratorStart")); // 生成器拥有的标记类型没有片段
	}

	@Test
	void branchSnippetsCarryTheHandleContract() {
		String judge = AdminNodeSnippets.rules("Judge");
		String classifier = AdminNodeSnippets.rules("Classifier");
		assertTrue(judge.contains("\"default\"") && judge.contains("source_handle") && judge.contains("17")); // 必须提到 17 个算子
		for (String op : JUDGE_OPERATORS) {
			assertTrue(judge.contains(op), op);
		}
		assertTrue(classifier.contains("conditions[0]") && classifier.contains("default")
				&& classifier.contains("subject"));
		assertTrue(AdminNodeSnippets.rules("Iterator").contains("${")
				&& AdminNodeSnippets.rules("Iterator").contains("index"));
		assertTrue(AdminNodeSnippets.rules("Parallel").contains("concurrent_size"));
	}
	/** 运行时会静默钳制的两个上限必须写进规则（否则生成的配置被悄悄改小）。 */
	@Test
	void iteratorAndParallelStateTheEngineCaps() {
		// 钉住"上限"的措辞本身，而不是只钉出现过的数字：把 500/200 改成 5000/2000 也必须失败
		assertTrue(AdminNodeSnippets.rules("Iterator").contains("within 500"), AdminNodeSnippets.rules("Iterator"));
		assertTrue(AdminNodeSnippets.rules("Parallel").contains("within 200"), AdminNodeSnippets.rules("Parallel"));
	}

	/** 任务 10 的八类规则必须点名各自的硬字段（计划 Step 1 原文）。 */
	@Test
	void dataAndToolSnippetsStateTheirContracts() {
		String vh = AdminNodeSnippets.rules("VariableHandle"), pe = AdminNodeSnippets.rules("ParameterExtractor"),
				api = AdminNodeSnippets.rules("API");
		assertTrue(vh.contains("template") && vh.contains("json") && vh.contains("group") && vh.contains("firstNotNull"));
		assertTrue(pe.contains("extract_params") && pe.contains("_is_completed"));
		// 占位 URL 必须改成引用 start 变量
		assertTrue(api.contains("get") && api.contains("post") && api.contains("NoAuth") && api.contains("placeholder"));
		assertTrue(AdminNodeSnippets.rules("MCP").contains("server_code")
				&& AdminNodeSnippets.rules("MCP").contains("tool_name"));
		assertTrue(AdminNodeSnippets.rules("Plugin").contains("plugin_id")
				&& AdminNodeSnippets.rules("Plugin").contains("tool_id"));
		assertTrue(AdminNodeSnippets.rules("VariableAssign").contains("conversation."));
	}

	/** 至此 18 个可选类型全部有片段；其余类型（含四个容器标记与未收的码）一律拒绝。 */
	@Test
	void everyPlannerSelectableTypeHasASnippetAndNothingElseDoes() {
		for (String type : AdminNodeTypes.plannerVocabulary()) {
			assertTrue(AdminNodeSnippets.exampleConfig(type).startsWith("{")); // 有示例
			assertFalse(AdminNodeSnippets.rules(type).isEmpty()); // 有规则
		}
		for (String type : List.of("AppCustom", "AgentGroup", "IteratorStart", "IteratorEnd", "ParallelStart",
				"ParallelEnd", "KnowledgeBase")) {
			assertThrows(IllegalArgumentException.class, () -> AdminNodeSnippets.exampleConfig(type), type);
			assertThrows(IllegalArgumentException.class, () -> AdminNodeSnippets.rules(type), type);
		}
	}

	/** 节点的 id 约定：{@code <Type>_a1b2}。 */
	private static String nodeId(String type) {
		return type + "_a1b2";
	}

	/** 把 {@code exampleConfig} 的 JSON 包成内部形状节点（三键原样进 {@code data}）。 */
	@SuppressWarnings("unchecked")
	private static Map<String, Object> wrap(String type, String configJson) throws Exception {
		Map<String, Object> node = new LinkedHashMap<>();
		node.put("id", nodeId(type));
		node.put("type", "custom");
		node.put("position", Map.of("x", 0, "y", 0));
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("type", type);
		data.putAll(MAPPER.readValue(configJson, Map.class));
		node.put("data", data);
		return node;
	}

	/** 内部形状的边：admin 的 handle 就是源节点 id（非分支节点）。 */
	private static Map<String, Object> edge(String source, String target) {
		Map<String, Object> edge = new LinkedHashMap<>();
		edge.put("source", source);
		edge.put("target", target);
		edge.put("sourceHandle", source);
		edge.put("targetHandle", target);
		return edge;
	}

	/**
	 * 节点的出边：分支类型（Judge / Classifier）按 {@link AdminBranchHandles#declaredKeys} 逐个声明键连一条边，
	 * handle 用 {@link AdminBranchHandles#qualify}（{@code Judge_a1b2_condition1} / {@code Judge_a1b2_default}）；
	 * 非分支类型只连一条默认出边。
	 */
	private static List<Map<String, Object>> outgoingEdges(Map<String, Object> node) {
		String nodeId = (String) node.get("id");
		AdminNodeTypes type = AdminNodeTypes.fromCode(stringOf(dataOf(node).get("type"))).orElseThrow();
		if (!type.branchNode()) {
			return List.of(edge(nodeId, "End_a1b2"));
		}
		List<Map<String, Object>> edges = new ArrayList<>();
		for (String key : declaredKeys(node)) {
			Map<String, Object> e = edge(nodeId, "End_a1b2");
			e.put("sourceHandle", AdminBranchHandles.qualify(nodeId, key));
			edges.add(e);
		}
		return edges;
	}

	/** 分支节点声明的键（Judge 读 {@code branches}，Classifier 读 {@code conditions}）；非分支节点返回空表。 */
	@SuppressWarnings("unchecked")
	private static List<String> declaredKeys(Map<String, Object> node) {
		Map<String, Object> nodeParam = nodeParam(node);
		String type = stringOf(dataOf(node).get("type"));
		Object entries = "Judge".equals(type) ? nodeParam.get("branches") : nodeParam.get("conditions");
		if (!(entries instanceof List<?> list)) {
			return List.of();
		}
		List<String> keys = new ArrayList<>();
		for (Object item : list) {
			if (item instanceof Map<?, ?> entry) {
				String id = stringOf(((Map<String, Object>) entry).get("id"));
				if (id != null && !id.isEmpty() && !"default".equals(id)) {
					keys.add(id);
				}
			}
		}
		for (Object item : list) {
			if (item instanceof Map<?, ?> entry && "default".equals(stringOf(((Map<String, Object>) entry).get("id")))) {
				keys.add("default");
				break;
			}
		}
		return keys;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> dataOf(Map<String, Object> node) {
		return (Map<String, Object>) node.get("data");
	}

	private static String stringOf(Object value) {
		return value instanceof String text ? text : null;
	}

	/** 节点的 {@code data.node_param}。 */
	@SuppressWarnings("unchecked")
	private static Map<String, Object> nodeParam(Map<String, Object> node) {
		return (Map<String, Object>) ((Map<String, Object>) node.get("data")).get("node_param");
	}

	/** 递归 {@code node_param} 下所有数组里的对象，对每个含 {@code key} 的对象调用 {@code consumer}。 */
	private static void walkInputParams(JsonNode node, Consumer<JsonNode> consumer) {
		if (node == null) {
			return;
		}
		if (node.isArray()) {
			for (JsonNode item : node) {
				if (item.isObject() && item.hasNonNull("key")) {
					consumer.accept(item);
				}
				walkInputParams(item, consumer);
			}
			return;
		}
		if (node.isObject()) {
			node.forEach(child -> walkInputParams(child, consumer));
		}
	}

	/** JSON 对象的顶层字段名（按出现顺序）。 */
	private static List<String> fieldNames(JsonNode node) {
		List<String> names = new ArrayList<>();
		node.fieldNames().forEachRemaining(names::add);
		return names;
	}
	/**
	 * 任务 10 审查发现的两句与 admin 源码相悖的规则（"整个对象经 ext 引用"、"firstNotNull 取第一个有值的分组"）、
	 * 随之改正的几处措辞，以及修复复审指出的过头说法（"每个分组都会产出自己的键"）。
	 * <p>
	 * 每条都钉<b>整句</b>并配反向断言。修复复审实测过：只查片段在不在时，把句子改回错误说法、甚至改成与原意
	 * 相反（"fill authorization.auth_config only for NoAuth"、"there is no input timeout at all"）都照样能过。
	 * 文本块里的反斜杠续行渲染后是单个空格，所以这里断言的是{@code rules(...)} 渲染后的文本。
	 */
	@Test
	void rulesCorrectedAgainstTheProcessorSourceStayCorrected() {
		// VariableHandle：策略作用在每个分组内部（:130-133 的 break 在分组循环里）；put 在 valueFromContext != null
		// 里面（:128-129），所以变量全解析为 null 的分组不产出键
		String vh = AdminNodeSnippets.rules("VariableHandle");
		assertTrue(vh.contains("(only meaningful in group mode). The strategy acts within each group, across that group's "
				+ "variables: firstNotNull takes the first non-null variable, lastNotNull the last non-null one."), vh);
		assertTrue(vh.contains("Each group is evaluated on its own: it yields its group_name as an output key only when at "
				+ "least one of its variables resolves to a non-null value; a group whose variables all resolve to null "
				+ "yields no key."), vh);
		assertTrue(vh.contains("variables: [{id, value_from, type, value}]}. The runner ignores an id."), vh);
		assertTrue(vh.contains("- Keep input_params empty: no mode reads them."), vh);
		assertFalse(vh.contains("first group"), vh);
		assertFalse(vh.contains("template mode"), vh);
		assertFalse(vh.contains("lastNotNull also"), vh);
		assertFalse(vh.contains("always yields"), vh);
		assertFalse(vh.contains("reads only input_params"), vh);

		// ParameterExtractor：输出就是模型那段 JSON（:200-201），没有任何 ext 键
		String pe = AdminNodeSnippets.rules("ParameterExtractor");
		assertTrue(pe.contains("There is no other output key."), pe);
		assertFalse(pe.contains("via ext"), pe);
		assertFalse(pe.contains("whole object"), pe);
		assertFalse(pe.contains("${node_id.}"), pe);

		// VariableAssign：Pair 只有 left / right（:198-206）；id 是 admin 前端按行识别用的（VariableAssign/panel.tsx:134/170/201）
		String va = AdminNodeSnippets.rules("VariableAssign");
		assertTrue(va.contains("each entry is {id, left, right}."), va);
		assertTrue(va.contains("id is a short string, different for each entry, that the admin UI uses to tell rows apart "
				+ "(the runner ignores it)."), va);
		assertTrue(va.contains("node_param.inputs[i].left.value is ${conversation.<key>}"), va);
		assertFalse(va.contains("node_param.left.value"), va);
		assertFalse(va.contains("and an id"), va);

		// API：BearerAuth 读 value（:179）；ApiKeyAuth 读 add_to（缺省 Header，:189-190）、key 与 value；auth_config 缺失即空指针
		String api = AdminNodeSnippets.rules("API");
		// 整条项目符号都钉住。复审实测：只从 "NoAuth needs no auth_config" 开始钉时，把类型列表改成
		// "…or BasicAuth" 照样能过。逐句对过源码：缺 auth_config 只在 BearerAuth / ApiKeyAuth 下空指针
		// （:179 / :189），NoAuth 或缺 authorization 时照发；auth_type 拼错按 NoAuth 处理（:176-177）；add_to 只认
		// Header / QueryParams 两个精确拼写，缺失或空白才回落到 Header，其它非空取值两个分支都不进、不加任何
		// 凭证（:189-201）；headers / params 两个列表缺失时 buildParams / buildHeaders 返回 null（:234 / :356，都是
		// return null 那一行），往里加凭证的那条路径就空指针（:182、:195、:210）
		assertTrue(api.contains("- node_param.authorization.auth_type is NoAuth, ApiKeyAuth or BearerAuth. NoAuth needs no "
				+ "auth_config. BearerAuth reads auth_config.value (the token); ApiKeyAuth reads auth_config.key and "
				+ "auth_config.value, with auth_config.add_to set to exactly Header (the default when omitted or "
				+ "blank) or QueryParams; any other non-blank add_to value adds no credential. With BearerAuth or "
				+ "ApiKeyAuth, a missing auth_config makes the node fail at run time. No check rejects a misspelt "
				+ "field name: a misspelt auth_type acts as NoAuth, a misspelt key or value sends no usable "
				+ "credential, and a misspelt add_to field name falls back to Header. Keep node_param.headers and "
				+ "node_param.params present as lists, even when empty: BearerAuth and header-mode ApiKeyAuth add "
				+ "to headers, query-mode ApiKeyAuth adds to params, and when the list a mode adds to is missing "
				+ "the node fails at run time."), api);
		// 不说没核实过的后果："带 null 令牌发出去"对拼错 key 的情况不成立（令牌挂在一个名字为 null 的请求头上）
		assertFalse(api.contains("null token"), api);
		assertTrue(api.contains("- Every params / headers entry must carry a non-null value."), api);
		assertFalse(api.contains("only for NoAuth"), api);
		assertFalse(api.contains("null entries are skipped"), api);

		// AppComponent：outputStream 是引擎放进去的一个普通键（:148），声明并引用它在两侧校验里都过得去，所以只能叮嘱
		String ac = AdminNodeSnippets.rules("AppComponent");
		assertTrue(ac.contains("Output depends on type: basic always returns the single key output; workflow with "
				+ "output_type json returns the component's own result keys plus an internal key outputStream (the raw "
				+ "streamed text): declare and reference the component's keys, never outputStream; workflow with "
				+ "output_type text returns output."), ac);
		assertFalse(ac.contains("non-referenceable"), ac);
		assertFalse(ac.contains("plus a referenceable"), ac);

		// Input：超时是服务端的 CommonConfig.inputTimeout（5 分钟，:53），不是某一次运行自己的设置
		String input = AdminNodeSnippets.rules("Input");
		assertTrue(input.contains("- This node has no publish rule of its own; if the user does not answer within the "
				+ "server's input timeout (5 minutes by default), the node fails."), input);
		assertFalse(input.contains("run's input timeout"), input);
		assertFalse(input.contains("waiting forever"), input);
	}
}
