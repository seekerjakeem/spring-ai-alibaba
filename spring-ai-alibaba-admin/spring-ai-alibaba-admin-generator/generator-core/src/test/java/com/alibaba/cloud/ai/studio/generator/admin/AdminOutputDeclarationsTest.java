package com.alibaba.cloud.ai.studio.generator.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

/**
 * {@link AdminOutputDeclarations}：节点声明了哪些输出根、哪些别名映射到 {@code output}、哪一类节点只有一个
 * 唯一输出。期望值取自计划 3·任务 4（与设计文档 §9.3 的输出声明表逐条一致）；真实样例经 {@link AdminSnapshots}
 * 读取，两个按规则表补形状的辅助节点用 Jackson 现造。
 */
class AdminOutputDeclarationsTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	@Test
	void databaseSamplesDeclareWhatDownstreamActuallyReads() {
		assertTrue(d(node(10020L, "LLM_9V8G"), "output"));
		assertTrue(d(node(10020L, "LLM_9V8G"), "reasoning_content"));
		assertFalse(d(node(10020L, "LLM_9V8G"), "text"));
		assertTrue(d(node(10026L, "Retrieval_sjVQ"), "chunk_list"));
		assertTrue(d(node(10026L, "Retrieval_sjVQ"), "chunk_list.title"));
		assertFalse(d(node(10026L, "Retrieval_sjVQ"), "result"));
		assertTrue(d(node(10005L, "Script_Ylz6"), "output"));
		assertFalse(d(node(10005L, "Script_Ylz6"), "result"));
		assertTrue(d(node(10024L, "Classifier_wDI3"), "subject"));
		assertTrue(d(node(10024L, "Classifier_wDI3"), "thought"));
		assertFalse(d(node(10024L, "Classifier_wDI3"), "class_name"));
		assertTrue(d(node(10027L, "ParameterExtractor_PDbI"), "amount"));
		assertTrue(d(node(10027L, "ParameterExtractor_PDbI"), "_is_completed"));
		assertFalse(d(node(10027L, "ParameterExtractor_PDbI"), "nope"));
		assertTrue(d(node(10014L, "VariableHandle_SIIq"), "output"));
		assertTrue(d(node(10007L, "MCP_TnJt"), "output"));
		assertTrue(d(node(10015L, "API_DQrL"), "content"));
		assertTrue(d(node(10021L, "Iterator_NTHb"), "out"));
		assertTrue(d(node(10025L, "Parallel_VypS"), "out1"));
		// 容器入参：循环体内可见
		assertTrue(d(node(10021L, "Iterator_NTHb"), "cities"));
		assertTrue(d(node(10021L, "Iterator_NTHb"), "index"));
		assertFalse(d(node(10021L, "Iterator_NTHb"), "item"));
		assertTrue(d(node(10025L, "Parallel_VypS"), "city"));
		assertTrue(d(node(10025L, "Parallel_VypS"), "index"));
		assertTrue(d(node(10020L, "Start_Rzdf"), "city"));
		assertFalse(d(node(10020L, "Start_Rzdf"), "town"));
		// Start 的带点变量判为未声明（只判根这条对 Start 不适用）
		assertFalse(d(node(10020L, "Start_Rzdf"), "city.name"));
	}

	@Test
	void nodesWithoutUsableOutputsDeclareNothing() {
		for (String id : List.of("Judge_zMrH", "VariableAssign_9JK8")) {
			assertFalse(d(node(10018L, id), "output"), id);
		}
		assertFalse(d(node(10020L, "End_OJNP"), "result"));
	}

	@Test
	void variableHandleDependsOnItsMode() {
		assertTrue(d(variableHandle("json", "{\"json_params\":[{\"key\":\"summary\",\"value_from\":\"refer\"}]}"),
				"summary"));
		assertTrue(d(variableHandle("group", "{\"groups\":[{\"group_name\":\"merged\",\"variables\":[]}]}"), "merged"));
		assertFalse(d(variableHandle("group", "{\"groups\":[{\"group_name\":\"merged\",\"variables\":[]}]}"), "output"));
	}

	@Test
	void apiDependsOnItsOutputType() {
		assertTrue(d(api("primitive"), "output"));
		assertFalse(d(api("json"), "output"));
	}

	@Test
	void aliasesAndSoleOutputs() {
		Map<String, Object> llm = node(10020L, "LLM_9V8G");
		assertEquals("output", AdminOutputDeclarations.aliasedOutput(llm, "text"));
		assertEquals("output", AdminOutputDeclarations.aliasedOutput(llm, "result"));
		assertEquals("output", AdminOutputDeclarations.aliasedOutput(llm, "output_text"));
		assertNull(AdminOutputDeclarations.aliasedOutput(llm, "nope"));
		assertEquals("output", AdminOutputDeclarations.soleDeclaredVariable(llm));
		assertEquals("chunk_list", AdminOutputDeclarations.soleDeclaredVariable(node(10026L, "Retrieval_sjVQ")));
		assertEquals("output", AdminOutputDeclarations.soleDeclaredVariable(node(10007L, "MCP_TnJt")));
		// template 模式
		assertEquals("output", AdminOutputDeclarations.soleDeclaredVariable(node(10014L, "VariableHandle_SIIq")));
		// 输出名承载自身契约，不猜
		assertNull(AdminOutputDeclarations.soleDeclaredVariable(node(10005L, "Script_Ylz6")));
		assertNull(AdminOutputDeclarations.soleDeclaredVariable(node(10027L, "ParameterExtractor_PDbI")));
		assertNull(AdminOutputDeclarations.soleDeclaredVariable(node(10018L, "Judge_zMrH")));
		assertNull(AdminOutputDeclarations.aliasedOutput(node(10005L, "Script_Ylz6"), "text"));
	}

	private static boolean d(Map<String, Object> node, String variable) {
		return AdminOutputDeclarations.declares(node, variable);
	}

	private static Map<String, Object> node(long versionId, String nodeId) {
		return AdminSnapshots.node(versionId, nodeId);
	}

	/** VariableHandle：把 {@code node_param} 的 JSON 文本读成 map，补上它的 {@code type}（模式），包成内部形状节点。 */
	private static Map<String, Object> variableHandle(String mode, String nodeParamJson) {
		Map<String, Object> nodeParam = parse(nodeParamJson);
		nodeParam.put("type", mode);
		return internalNode("VariableHandle", nodeParam);
	}

	/** API：只有 {@code output_type}，{@code output_params} 可空。 */
	private static Map<String, Object> api(String outputType) {
		Map<String, Object> nodeParam = new LinkedHashMap<>();
		nodeParam.put("output_type", outputType);
		return internalNode("API", nodeParam);
	}

	private static Map<String, Object> internalNode(String adminType, Map<String, Object> nodeParam) {
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("type", adminType);
		data.put("input_params", List.of());
		data.put("output_params", List.of());
		data.put("node_param", nodeParam);

		Map<String, Object> node = new LinkedHashMap<>();
		node.put("id", adminType + "_Rk3v");
		node.put("type", "custom");
		node.put("data", data);
		return node;
	}

	private static Map<String, Object> parse(String json) {
		try {
			return MAPPER.readValue(json, new TypeReference<Map<String, Object>>() {
			});
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}


	/** 没有 data、或 data 里没有 type 的节点：什么都不声明，而不是抛 NPE（内部形状之外也要稳）。 */
	@Test
	void nodesWithoutDataTypeDeclareNothingInsteadOfThrowing() {
		assertFalse(AdminOutputDeclarations.declares(Map.of("id", "x"), "x"));
		assertFalse(AdminOutputDeclarations.declares(Map.of("id", "x", "data", Map.of()), "x"));
		assertNull(AdminOutputDeclarations.soleDeclaredVariable(Map.of("id", "x")));
	}
	/** 别名解析要求目标自身可声明：LLM 之外的类型拿不到 "output"（这条钉住那道 guard，别只测 LLM）。 */
	@Test
	void aliasesOnlyResolveWhenTheTargetIsDeclarable() {
		assertNull(AdminOutputDeclarations.aliasedOutput(node(10005L, "Script_Ylz6"), "text"));
		assertNull(AdminOutputDeclarations.aliasedOutput(node(10018L, "Judge_zMrH"), "result"));
		assertNull(AdminOutputDeclarations.aliasedOutput(node(10020L, "LLM_9V8G"), "nope"));
	}
}

