package com.alibaba.cloud.ai.studio.generator.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import com.alibaba.cloud.ai.studio.generator.generator.ModelSelection;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * {@link AdminNormalizers}：三条共享修复（补 {@code value_from}、Classifier 的 {@code default} 提前、
 * 盖选定模型）与它们的编排。期望值取自计划 3·任务 7；真实样例经 {@link AdminSnapshots} 读取，按规则表补形状的
 * 辅助节点用 {@link LinkedHashMap} 现造。
 *
 * <p>
 * 最重要的一条是第一条：13 份完整样例上三个修复都必须<b>空操作</b>（返回空列表且节点逐字节不变）——它同时证明
 * 修复集不会过度修复真实数据。
 */
class AdminNormalizersTest {

	private static final ModelSelection GLM = new ModelSelection("9ec8c04a", "GLM-5.3-Flash", "chat");

	@ParameterizedTest
	@MethodSource("completeSnapshots")
	void healsAreNoOpsOnEveryCompleteSample(long versionId) {
		Map<String, Object> g = AdminSnapshots.load(versionId);
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> nodes = (List<Map<String, Object>>) g.get("nodes");
		Map<String, Object> before = deepCopy(g);
		assertTrue(AdminNormalizers.healNodesForPreflight(nodes, GLM).isEmpty(), () -> "snapshot " + versionId);
		assertEquals(before, g);
	}

	static Stream<Long> completeSnapshots() {
		return AdminSnapshots.COMPLETE.stream();
	}

	@Test
	void valueFromFollowsTheShapeOfTheValue() {
		Map<String, Object> node = llmWithInputParams(List.of(param("a", null, "${Start_x.city}"),
				param("b", null, "literal words"), param("c", null, "Start_x.city"), param("d", "input", "${Start_x.city}"),
				param("e", null, 42)));
		assertTrue(AdminNormalizers.normalizeValueFrom(node));
		Map<String, String> valueFrom = valueFromByKey(node);
		assertEquals("refer", valueFrom.get("a"));
		assertEquals("input", valueFrom.get("b"));
		assertEquals("refer", valueFrom.get("c"));
		assertEquals("input", valueFrom.get("d"));
		assertEquals("input", valueFrom.get("e"));
		assertFalse(AdminNormalizers.normalizeValueFrom(node));
	}

	/** 「看起来是引用」的三条边界：定界符（哪怕内容不完整）算引用；不带点号的纯词不算；带方括号/连字符的裸表达式算。 */
	@Test
	void referenceDetectionBoundaries() {
		Map<String, Object> node = llmWithInputParams(List.of(param("dangling", null, "price ${"),
				param("word", null, "hello"), param("node", null, "node-1.x"), param("bracket", null, "a[0].b")));
		assertTrue(AdminNormalizers.normalizeValueFrom(node));
		Map<String, String> valueFrom = valueFromByKey(node);
		assertEquals("refer", valueFrom.get("dangling"));
		assertEquals("input", valueFrom.get("word"));
		assertEquals("refer", valueFrom.get("node"));
		assertEquals("refer", valueFrom.get("bracket"));
	}

	@Test
	void jsonParamsAreNormalizedToo() {
		Map<String, Object> node = endNodeWithJsonParams(List.of(param("out", null, "${LLM_x.output}")));
		assertTrue(AdminNormalizers.normalizeValueFrom(node));
		assertEquals("refer", jsonParams(node).get(0).get("value_from"));
		assertFalse(AdminNormalizers.normalizeValueFrom(node));
	}

	@Test
	void classifierDefaultMovesToTheFront() {
		Map<String, Object> node = node(10024L, "Classifier_wDI3");
		List<Map<String, Object>> conditions = conditions(node);
		conditions.add(0, conditions.remove(2));
		assertTrue(AdminNormalizers.normalizeClassifierDefaultFirst(node));
		assertEquals(List.of("default", "IYQ3", "HDEY"), conditions.stream().map(c -> c.get("id")).toList());
		assertFalse(AdminNormalizers.normalizeClassifierDefaultFirst(node));
	}

	@Test
	void classifierWithoutDefaultIsLeftAlone() {
		Map<String, Object> node = node(10024L, "Classifier_wDI3");
		conditions(node).remove(0);
		assertFalse(AdminNormalizers.normalizeClassifierDefaultFirst(node));
		assertEquals(2, conditions(node).size());
	}

	@Test
	void selectedModelIsStampedOntoModelNodes() {
		Map<String, Object> node = node(10020L, "LLM_9V8G");
		Map<String, Object> config = new LinkedHashMap<>(Map.of("model_id", "old-model", "params", List.of("temperature=0.3")));
		param(node).put("model_config", config);
		assertTrue(AdminNormalizers.stampSelectedModel(node, GLM));
		assertEquals(Map.of("model_id", "GLM-5.3-Flash", "provider", "9ec8c04a", "mode", "chat", "params",
				List.of("temperature=0.3"), "vision_config", Map.of("enable", false, "params", List.of())),
				param(node).get("model_config"));
		assertFalse(AdminNormalizers.stampSelectedModel(node, GLM));
	}

	@Test
	void nonModelNodesAreUntouched() {
		Map<String, Object> node = node(10005L, "Script_Ylz6");
		assertFalse(AdminNormalizers.stampSelectedModel(node, GLM));
		assertTrue(AdminNormalizers.healNodesForPreflight(List.of(node), GLM).isEmpty());
	}

	/** 用模型的节点在没有 {@code node_param} 容器时：为它建一个再盖模型。 */
	@Test
	void modelNodesWithoutNodeParamGetTheContainerCreated() {
		Map<String, Object> node = internalNode("ParameterExtractor_zzzz", "ParameterExtractor", new LinkedHashMap<>(),
				new ArrayList<>());
		assertTrue(AdminNormalizers.stampSelectedModel(node, GLM));
		assertEquals(stampedModelConfig(), param(node).get("model_config"));
		// 模式为空串时补默认的 chat
		Map<String, Object> second = internalNode("LLM_wwww", "LLM", new LinkedHashMap<>(), new ArrayList<>());
		assertTrue(AdminNormalizers.stampSelectedModel(second, new ModelSelection("p", "m", "  ")));
		assertEquals(Map.of("model_id", "m", "provider", "p", "mode", "chat", "params", List.of(), "vision_config",
				Map.of("enable", false, "params", List.of())), param(second).get("model_config"));
	}

	/** {@code selection} 为 {@code null} 时不盖模型：不是模型节点的节点 list 返回空；模型节点也一动不动。 */
	@Test
	void nullSelectionStampsNothing() {
		Map<String, Object> node = node(10020L, "LLM_9V8G");
		Map<String, Object> before = deepCopy(node);
		assertFalse(AdminNormalizers.stampSelectedModel(node, null));
		assertEquals(before, node);
		assertTrue(AdminNormalizers.healNodesForPreflight(List.of(node), null).isEmpty());
	}

	/** 容器子节点也平铺在列表里：被修复时同样要计入返回值。 */
	@Test
	void flattenedContainerChildrenAreHealedToo() {
		Map<String, Object> child = llmWithInputParams(List.of(param("q", null, "${Start_x.city}")));
		param(child).put("model_config", new LinkedHashMap<>(Map.of("model_id", "old-model")));
		Map<String, Object> graph = AdminSnapshots.load(10021L);
		AdminSnapshots.nodes(graph).add(child);
		assertEquals(List.of(nodeId(child)), AdminNormalizers.healNodesForPreflight(AdminSnapshots.nodes(graph), GLM));
	}

	/** 一个节点被两个修复同时改动 → 列表里只出现一次；返回值按节点在入参列表里的顺序排列。 */
	@Test
	void reportsChangedNodeIdsOnce() {
		Map<String, Object> healed = llmWithInputParams(List.of(param("q", null, "${Start_x.city}")));
		param(healed).put("model_config", new LinkedHashMap<>(Map.of("model_id", "old-model")));
		Map<String, Object> untouched = internalNode("Script_yyyy", "Script", new LinkedHashMap<>(), new ArrayList<>());
		assertEquals(List.of(nodeId(healed)), AdminNormalizers.healNodesForPreflight(List.of(healed, untouched), GLM));
	}

	/** 用模型的节点（无 {@code data} 容器）经 GLM 盖上模型后的 {@code model_config}：模型三元组 + 三个缺省补出的字段。 */
	private static Map<String, Object> stampedModelConfig() {
		Map<String, Object> config = new LinkedHashMap<>();
		config.put("model_id", "GLM-5.3-Flash");
		config.put("provider", "9ec8c04a");
		config.put("mode", "chat");
		config.put("params", List.of());
		config.put("vision_config", Map.of("enable", false, "params", List.of()));
		return config;
	}

	private static <T> T deepCopy(Object value) {
		return AdminSnapshots.deepCopy(value);
	}

	private static Map<String, Object> node(long versionId, String nodeId) {
		return AdminSnapshots.node(versionId, nodeId);
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> data(Map<String, Object> node) {
		return (Map<String, Object>) node.get("data");
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> param(Map<String, Object> node) {
		return (Map<String, Object>) data(node).get("node_param");
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> inputParams(Map<String, Object> node) {
		return (List<Map<String, Object>>) data(node).get("input_params");
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> conditions(Map<String, Object> node) {
		return (List<Map<String, Object>>) param(node).get("conditions");
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> jsonParams(Map<String, Object> node) {
		return (List<Map<String, Object>>) param(node).get("json_params");
	}

	private static String nodeId(Map<String, Object> node) {
		return (String) node.get("id");
	}

	/** input_params 摊成 {@code key → value_from} 的映射。 */
	private static Map<String, String> valueFromByKey(Map<String, Object> node) {
		Map<String, String> out = new LinkedHashMap<>();
		for (Map<String, Object> entry : inputParams(node)) {
			out.put((String) entry.get("key"), (String) entry.get("value_from"));
		}
		return out;
	}

	/** 造一个参数项；{@code value} 可以是 {@code null}，所以用 {@link LinkedHashMap} 而不是 {@code Map.of}。 */
	private static Map<String, Object> param(String key, String valueFrom, Object value) {
		Map<String, Object> param = new LinkedHashMap<>();
		param.put("key", key);
		param.put("value_from", valueFrom);
		param.put("value", value);
		return param;
	}

	private static Map<String, Object> llmWithInputParams(List<Map<String, Object>> params) {
		return internalNode("LLM_zzzz", "LLM", new LinkedHashMap<>(), params);
	}

	private static Map<String, Object> endNodeWithJsonParams(List<Map<String, Object>> params) {
		Map<String, Object> nodeParam = new LinkedHashMap<>();
		nodeParam.put("json_params", params);
		return internalNode("End_zzzz", "End", nodeParam, new ArrayList<>());
	}

	/** 流水线内部形状的节点：{@code {"id", "type":"custom", "data":{type, node_param, input_params}}}。 */
	private static Map<String, Object> internalNode(String id, String adminType, Map<String, Object> nodeParam,
			List<Map<String, Object>> inputParams) {
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("type", adminType);
		data.put("node_param", nodeParam);
		data.put("input_params", inputParams);

		Map<String, Object> node = new LinkedHashMap<>();
		node.put("id", id);
		node.put("type", "custom");
		node.put("data", data);
		return node;
	}

	/** 裸表达式的字符集那一半同样要钉住：不在 admin 字符集里的带点字符串不算引用（否则 `a b.c` 也会被当引用）。 */
	@Test
	void bareDetectionRequiresTheAdminCharsetNotJustADot() {
		Map<String, Object> node = llmWithInputParams(List.of(param("ws", null, "a b.c"), param("semi", null, "x.y;z"),
				param("ok", null, "Start_x.city"), param("num", null, "1.5")));
		assertTrue(AdminNormalizers.normalizeValueFrom(node));
		Map<String, String> vf = valueFromByKey(node);
		assertEquals("input", vf.get("ws"));
		assertEquals("input", vf.get("semi"));
		assertEquals("refer", vf.get("ok")); assertEquals("refer", vf.get("num"));
	}

	/** 返回的被改动 id 列表按"节点在入参列表里的顺序"排列，而不是按修复次序。 */
	@Test
	void changedIdsFollowTheNodeListOrder() {
		// 两个节点都要真的被改到，否则"顺序"这条根本测不出来（第一次写的时候 Node_b 选了 10024，
		// 它的 default 已经在 0 位、模型也已经等于 GLM 夹具，两个修复都没动它 → 断言拿到的是 [Node_a]）
		Map<String, Object> a = llmWithInputParams(List.of(param("x", null, "${A.b}")));
		Map<String, Object> b = llmWithInputParams(List.of(param("y", null, "literal")));
		a.put("id", "Node_a");
		b.put("id", "Node_b");
		List<String> changed = AdminNormalizers.healNodesForPreflight(List.of(b, a), GLM);
		assertEquals(List.of("Node_b", "Node_a"), changed);
		// 上面两个节点都被第一个修复改动，所以"按修复轮次收集 id"也能过。下面让排在前的节点只被第三个修复
		// （模型盖章）改动、排在后的只被第一个修复改动：按轮次收集会得到 [Node_fill, Node_stamp]，与节点顺序不同
		Map<String, Object> stamped = llmWithInputParams(List.of(param("x", "input", "literal")));
		Map<String, Object> modelConfig = stampedModelConfig();
		modelConfig.put("model_id", "old-model");
		param(stamped).put("model_config", modelConfig);
		Map<String, Object> filled = llmWithInputParams(List.of(param("y", null, "literal")));
		stamped.put("id", "Node_stamp");
		filled.put("id", "Node_fill");
		assertEquals(List.of("Node_stamp", "Node_fill"),
				AdminNormalizers.healNodesForPreflight(List.of(stamped, filled), GLM));
	}
}
