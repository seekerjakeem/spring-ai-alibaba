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
 * {@link AdminNodeSnippets}：六类基础/输出节点的 builder 速查片段。
 *
 * <p>
 * 每条速查片段都过两道关：示例 JSON 是严格 JSON 且只含 {@code input_params} / {@code output_params} /
 * {@code node_param} 三键；把示例包成内部形状的节点后能通过 {@link AdminNodeChecks#check}、它的
 * {@code node_param} 键都在 {@link AdminNodeChecks#unknownNodeParamKeys} 的允许表内、且不含 {@code block}
 * （运行时不认识的键会被静默忽略，等于用户的配置丢了）。规则正文必须写全计划 §3 的硬规则。
 *
 * <p>
 * 期望值取自计划 3·任务 8。
 */
class AdminNodeSnippetsTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	static Stream<String> basicTypes() {
		return Stream.of("Start", "LLM", "Retrieval", "Script", "End", "Output");
	}

	@ParameterizedTest
	@MethodSource("basicTypes")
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
	@MethodSource("basicTypes")
	void examplePassesTheAdminPublishChecks(String type) throws Exception {
		Map<String, Object> node = wrap(type, AdminNodeSnippets.exampleConfig(type));
		List<Map<String, Object>> edges = "End".equals(type) ? List.of()
				: List.of(edge(nodeId(type), "End_a1b2"));
		assertTrue(AdminNodeChecks.check(node, edges).isEmpty(),
				() -> type + ": " + AdminNodeChecks.check(node, edges));
		assertTrue(AdminNodeChecks.unknownNodeParamKeys(type, nodeParam(node)).isEmpty(), type);
		assertFalse(nodeParam(node).containsKey("block"), type);
	}

	@ParameterizedTest
	@MethodSource("basicTypes")
	void everyInputParamCarriesAnExplicitValueFrom(String type) throws Exception {
		JsonNode example = MAPPER.readTree(AdminNodeSnippets.exampleConfig(type));
		walkInputParams(example.get("node_param"), p -> assertTrue(p.hasNonNull("value_from"), type + " " + p));
	}

	@ParameterizedTest
	@MethodSource("basicTypes")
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

}
