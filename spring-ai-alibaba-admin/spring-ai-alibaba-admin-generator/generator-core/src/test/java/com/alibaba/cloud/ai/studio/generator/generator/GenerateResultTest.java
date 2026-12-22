package com.alibaba.cloud.ai.studio.generator.generator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.alibaba.cloud.ai.studio.generator.generator.invoke.StageJsonException;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.StageSchemaException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class GenerateResultTest {

	private static final ObjectMapper JSON = new ObjectMapper();

	/** 键序断言用：LinkedHashMap 的键集取成 List（LinkedHashMap 没有吃 Set 的构造器）。 */
	private static List<String> keys(Map<String, Object> map) {
		return new ArrayList<>(map.keySet());
	}

	private static JsonNode json(String text) {
		try {
			return JSON.readTree(text);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	@Test void emptyResultCarriesTheAdminSkeleton() {
		GenerateResult r = GenerateResult.empty();
		assertEquals("", r.appName()); assertEquals("", r.icon()); assertEquals("", r.message());
		assertEquals("", r.error()); assertTrue(r.errors().isEmpty());
		assertEquals(json("{\"nodes\":[],\"edges\":[],\"global_config\":{\"history_config\":{\"history_switch\":false,\"history_max_round\":5},"
				+ "\"variable_config\":{\"conversation_params\":[]}}}"), JSON.valueToTree(r.config()));
	}
	@Test void withErrorsJoinsDetailsWithSemicolons() {
		GenerateResult r = GenerateResult.empty().withErrors(List.of(
				GenerateError.of(ErrorCode.MISSING_START, "a"), GenerateError.of(ErrorCode.GRAPH_CYCLE, "b", "n1")));
		assertEquals("a; b", r.error()); assertEquals(2, r.errors().size());
		assertFalse(r.errors().get(0).toMap().containsKey("node_id"));
		assertEquals("n1", r.errors().get(1).toMap().get("node_id"));
		assertEquals("GRAPH_CYCLE", r.errors().get(1).toMap().get("code"));
		assertNull(GenerateError.of(ErrorCode.EMPTY_PLAN, "x", "").nodeId());
	}
	@Test void toMapUsesTheEnvelopeKeys() {
		assertEquals(List.of("config", "app_name", "icon", "message", "error", "errors"),
				keys(GenerateResult.empty().toMap()));
		assertEquals(List.of("title", "description", "app_name", "icon", "nodes", "start_inputs"),
				keys(new PlanEvent("t", "d", "n", "📦", List.of(), List.of()).toMap()));
	}
	@Test void errorCodeHasTheDifyCodesPlusTheAdminAdditionsInOrder() {
		assertEquals("INVALID_JSON,INVALID_SCHEMA,EMPTY_INSTRUCTION,INSTRUCTION_TOO_LONG,DUPLICATE_NODE_ID,GRAPH_CYCLE,EMPTY_PLAN,"
				+ "UNKNOWN_NODE_REFERENCE,INVALID_CONTAINER,UNRESOLVED_REFERENCE,UNKNOWN_TOOL,MISSING_TERMINAL,MISSING_START,DANGLING_EDGE,"
				+ "INVALID_BRANCH_HANDLE,INVALID_HTTP_BODY,MODEL_ERROR,MISSING_SUCCESSOR,MULTIPLE_TERMINAL,INVALID_NODE_ID,"
				+ "MISSING_DEFAULT_BRANCH,UNWIRED_BRANCH,UNKNOWN_RESOURCE",
				String.join(",", Arrays.stream(ErrorCode.values()).map(Enum::name).toList()));
	}
	@Test void stageExceptionsCarryTheStageAndDifyWording() {
		assertEquals("Planner JSON invalid: Non-object JSON: list", new StageJsonException("Planner", "Non-object JSON: list").getMessage());
		assertEquals("Builder node2 schema invalid: missing 'config' object",
				new StageSchemaException("Builder node2", "missing 'config' object").getMessage());
		assertEquals("Builder node2", new StageSchemaException("Builder node2", "x").stage);
	}
	/** Dify 的 _err 里键序是 code、detail、node_id；JsonNode 相等不看键序，所以这里必须逐字比对。 */
	@Test void generateErrorToMapKeepsTheDifyKeyOrder() {
		assertEquals(List.of("code", "detail"), keys(GenerateError.of(ErrorCode.EMPTY_PLAN, "x").toMap()));
		GenerateError withNode = GenerateError.of(ErrorCode.MISSING_START, "y", "n1");
		assertEquals(List.of("code", "detail", "node_id"), keys(withNode.toMap()));
		Map<String, Object> m = withNode.toMap();
		assertEquals("MISSING_START", m.get("code")); assertEquals("y", m.get("detail")); assertEquals("n1", m.get("node_id"));
	}
	/** nodes/edges/global_config 的顺序与内层结构是接口的一部分：值对了但顺序错了，下游序列化就变样。 */
	@Test void emptySkeletonKeepsItsKeyOrder() {
		GenerateResult r = GenerateResult.empty();
		assertEquals(List.of("nodes", "edges", "global_config"), keys(r.config()));
		assertEquals(List.of("history_config", "variable_config"), keys(GenerateResult.defaultGlobalConfig()));
		@SuppressWarnings("unchecked")
		Map<String, Object> history = (Map<String, Object>) GenerateResult.defaultGlobalConfig().get("history_config");
		assertEquals(List.of("history_switch", "history_max_round"), keys(history));
	}
	/** 每次调用都要给新的可变 Map：共用同一个静态实例的话，调用方往里塞东西就会污染下一次的骨架。 */
	@Test void everySkeletonCallReturnsAFreshMutableMap() {
		Map<String, Object> first = GenerateResult.emptyConfig();
		first.put("planted", true);
		@SuppressWarnings("unchecked")
		Map<String, Object> inner = (Map<String, Object>) first.get("global_config");
		inner.put("planted", true);
		assertFalse(GenerateResult.emptyConfig().containsKey("planted"), "emptyConfig() 复用了同一个 Map");
		assertFalse(GenerateResult.defaultGlobalConfig().containsKey("planted"), "defaultGlobalConfig() 复用了同一个 Map");
		@SuppressWarnings("unchecked")
		List<Object> nodes = (List<Object>) first.get("nodes");
		nodes.add("planted");
		@SuppressWarnings("unchecked")
		List<Object> nodes2 = (List<Object>) GenerateResult.emptyConfig().get("nodes");
		assertTrue(nodes2.isEmpty(), "emptyConfig() 复用了同一个 nodes 列表");
	}
	/** withErrors 返回新实例、原实例不动；error 与 errors 不会各自被改而失同步。 */
	@Test void withErrorsLeavesTheBaseUntouchedAndGuardsItsList() {
		GenerateResult base = GenerateResult.empty();
		GenerateResult fixed = base.withErrors(List.of(GenerateError.of(ErrorCode.GRAPH_CYCLE, "a")));
		assertEquals("", base.error()); assertTrue(base.errors().isEmpty());
		assertEquals("a", fixed.error()); assertEquals(1, fixed.errors().size());
		assertSame(base.config(), fixed.config());
		try {
			fixed.errors().add(GenerateError.of(ErrorCode.EMPTY_PLAN, "b"));
			throw new AssertionError("errors() 返回的列表应当不可变");
		}
		catch (UnsupportedOperationException expected) {
			// 符合预期：List.copyOf 的不可变视图
		}
	}
}
