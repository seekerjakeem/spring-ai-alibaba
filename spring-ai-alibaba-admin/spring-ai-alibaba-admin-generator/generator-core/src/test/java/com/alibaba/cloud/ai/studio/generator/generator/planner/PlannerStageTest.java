package com.alibaba.cloud.ai.studio.generator.generator.planner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.alibaba.cloud.ai.studio.generator.admin.AdminEngine;
import com.alibaba.cloud.ai.studio.generator.admin.AdminPromptTemplates;
import com.alibaba.cloud.ai.studio.generator.generator.Json;
import com.alibaba.cloud.ai.studio.generator.generator.engine.DifyTestEngine;
import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.Sleeper;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.StageSchemaException;
import com.alibaba.cloud.ai.studio.generator.jsonrepair.JsonRepair;
import com.alibaba.cloud.ai.studio.generator.llm.LlmClient;

/**
 * {@link PlannerStage} 的测试。两个嵌套类：
 * <ul>
 * <li>{@code Upstream}——Dify 上游测试的直调移植（{@code DifyTestEngine} + {@code JsonRepair}）：
 * {@code TestPlannerSchemaValidation}（test_runner.py:1933-1953）的 5 条直调
 * {@code _validate_planner_schema}，外加原 {@code PlannerContractTest} 并入的期望表（控制者用真实 Python
 * 实跑得到的 detail，一个字不改；与 PlannerContract 一并搬进 {@link PlannerStage}）。</li>
 * <li>{@code Admin}——admin 引擎下的计划钉子：消息版式、schema 契约、生成器拥有的标记类型。</li>
 * </ul>
 */
class PlannerStageTest {

	private static final WorkflowEngine DIFY = new DifyTestEngine();

	private static final WorkflowEngine ADMIN = new AdminEngine();

	/** 用 {@link JsonRepair} 解析（它接受 Python 的 {@code NaN} 等扩展，与流水线解析行为一致）。 */
	private static Map<String, Object> plan(String json) {
		@SuppressWarnings("unchecked")
		Map<String, Object> parsed = (Map<String, Object>) JsonRepair.loads(json);
		return parsed;
	}

	/**
	 * {@code AdminFixtures.input} 的本任务本地版（只拼提示词的用例不需要模型，{@code llm} 为 {@code null}）。
	 * 等任务 5 的 {@code BuilderInput} / {@code GenerationRequest} 落地后再建共享的 {@code AdminFixtures}。
	 */
	private static PlannerStage.PlannerInput input(String instruction, String idealOutput, String toolCatalogueText,
			List<Map<String, Object>> knowledgeBases) {
		return new PlannerStage.PlannerInput(instruction, idealOutput, toolCatalogueText, knowledgeBases, null, null,
				Map.of(), null, new AdminEngine(), new AdminPromptTemplates(), Sleeper.DEFAULT);
	}

	@Nested
	class Upstream {

		// —— TestPlannerSchemaValidation（test_runner.py:1933-1953，直调 _validate_planner_schema）——

		/** :1933-1935 {@code test_non_list_nodes_value_is_rejected}。 */
		@Test
		void nonListNodesValueIsRejected() {
			StageSchemaException error = assertThrows(StageSchemaException.class, () -> PlannerStage
				.validatePlannerSchema(plan("{\"nodes\": \"start,llm,end\"}"), DIFY));
			assertEquals("Planner schema invalid: missing 'nodes' array", error.getMessage());
		}

		/** :1937-1939 {@code test_node_entry_without_node_type_is_rejected}。 */
		@Test
		void nodeEntryWithoutNodeTypeIsRejected() {
			StageSchemaException error = assertThrows(StageSchemaException.class, () -> PlannerStage
				.validatePlannerSchema(plan("{\"nodes\": [{\"id\": \"node1\", \"label\": \"Start\"}]}"), DIFY));
			assertEquals("Planner schema invalid: malformed node entry: {'id': 'node1', 'label': 'Start'}",
					error.getMessage());
		}

		/** :1941-1943 {@code test_missing_edges_array_is_rejected}。 */
		@Test
		void missingEdgesArrayIsRejected() {
			StageSchemaException error = assertThrows(StageSchemaException.class, () -> PlannerStage
				.validatePlannerSchema(
					plan("{\"nodes\": [{\"id\": \"node1\", \"label\": \"Start\", \"node_type\": \"start\", "
						+ "\"purpose\": \"x\"}], \"edges\": []}"),
					DIFY));
			assertEquals("Planner schema invalid: missing non-empty 'edges' array", error.getMessage());
		}

		/** :1945-1947 {@code test_malformed_edge_entry_is_rejected}。 */
		@Test
		void malformedEdgeEntryIsRejected() {
			StageSchemaException error = assertThrows(StageSchemaException.class, () -> PlannerStage
				.validatePlannerSchema(
					plan("{\"nodes\": [{\"id\": \"node1\", \"label\": \"Start\", \"node_type\": \"start\", "
						+ "\"purpose\": \"x\"}], \"edges\": [\"node1->node2\"]}"),
					DIFY));
			assertEquals("Planner schema invalid: malformed edge entry: 'node1->node2'", error.getMessage());
		}

		/** :1949-1953 {@code test_edge_with_non_string_endpoint_is_rejected}。 */
		@Test
		void edgeWithNonStringEndpointIsRejected() {
			StageSchemaException error = assertThrows(StageSchemaException.class, () -> PlannerStage
				.validatePlannerSchema(
					plan("{\"nodes\": [{\"id\": \"node1\", \"label\": \"Start\", \"node_type\": \"start\", "
						+ "\"purpose\": \"x\"}], \"edges\": [{\"source\": \"node1\", \"target\": 2}]}"),
					DIFY));
			assertEquals("Planner schema invalid: edge missing source or target: {'source': 'node1', 'target': 2}",
					error.getMessage());
		}

		// —— 原 PlannerContractTest 的期望表并入（PlannerContract 并进 PlannerStage，测试随迁）——

		@ParameterizedTest
		@MethodSource("plans")
		void plannerSchemaValidationMatchesDify(String planJson, String expectedDetail) {
			Map<String, Object> parsed = plan(planJson);
			if (expectedDetail == null) {
				// 合法：原样返回同一个对象
				assertSame(parsed, PlannerStage.validatePlannerSchema(parsed, DIFY));
				return;
			}
			StageSchemaException error = assertThrows(StageSchemaException.class,
					() -> PlannerStage.validatePlannerSchema(parsed, DIFY));
			assertEquals("Planner schema invalid: " + expectedDetail, error.getMessage());
		}

		static Stream<Arguments> plans() {
			return Stream.of(
					Arguments.of("""
						{\"nodes\": [{\"id\": \"node1\", \"node_type\": \"Start\", \"label\": \"S\", \"purpose\": \"p\"}], \"edges\": [{\"source\": \"node1\", \"target\": \"node1\"}]}""", null),
					Arguments.of("""
						{\"nodes\": [], \"edges\": []}""", null),
					Arguments.of("""
						{\"edges\": []}""", "missing 'nodes' array"),
					Arguments.of("""
						{\"nodes\": {\"a\": 1}}""", "missing 'nodes' array"),
					Arguments.of("""
						{\"nodes\": [\"node1\"], \"edges\": []}""", "malformed node entry: 'node1'"),
					Arguments.of("""
						{\"nodes\": [[\"x\"]], \"edges\": []}""", "malformed node entry: ['x']"),
					Arguments.of("""
						{\"nodes\": [{\"id\": \"n1\"}], \"edges\": []}""", "malformed node entry: {'id': 'n1'}"),
					Arguments.of("""
						{\"nodes\": [{\"id\": \"n1\", \"node_type\": \"\"}], \"edges\": []}""", "malformed node entry: {'id': 'n1', 'node_type': ''}"),
					Arguments.of("""
						{\"nodes\": [{\"id\": \"n1\", \"node_type\": null}], \"edges\": []}""", "malformed node entry: {'id': 'n1', 'node_type': None}"),
					Arguments.of("""
						{\"nodes\": [{\"id\": \"n1\", \"node_type\": 123}], \"edges\": [{\"source\": \"n1\", \"target\": \"n1\"}]}""", null),
					Arguments.of("""
						{\"nodes\": [{\"id\": \"n1\", \"node_type\": \"   \"}], \"edges\": [{\"source\": \"n1\", \"target\": \"n1\"}]}""", null),
					Arguments.of("""
						{\"nodes\": [{\"node_type\": \"LLM\"}], \"edges\": []}""", "node missing non-empty id: {'node_type': 'LLM'}"),
					Arguments.of("""
						{\"nodes\": [{\"id\": \"\", \"node_type\": \"LLM\"}], \"edges\": []}""", "node missing non-empty id: {'id': '', 'node_type': 'LLM'}"),
					Arguments.of("""
						{\"nodes\": [{\"id\": \"   \", \"node_type\": \"LLM\"}], \"edges\": []}""", "node missing non-empty id: {'id': '   ', 'node_type': 'LLM'}"),
					Arguments.of("""
						{\"nodes\": [{\"id\": 123, \"node_type\": \"LLM\"}], \"edges\": []}""", "node missing non-empty id: {'id': 123, 'node_type': 'LLM'}"),
					Arguments.of("""
						{\"nodes\": [{\"id\": \"n1\", \"node_type\": \"LLM\"}, {\"id\": \"n1\", \"node_type\": \"End\"}], \"edges\": [{\"source\": \"n1\", \"target\": \"n1\"}]}""", "duplicate node id: 'n1'"),
					Arguments.of("""
						{\"nodes\": [{\"id\": \"it's\", \"node_type\": \"LLM\"}, {\"id\": \"it's\", \"node_type\": \"End\"}], \"edges\": []}""", "duplicate node id: \"it's\""),
					Arguments.of("""
						{\"nodes\": [{\"id\": \" \", \"node_type\": \"LLM\"}], \"edges\": []}""", "node missing non-empty id: {'id': '\\xa0', 'node_type': 'LLM'}"),
					Arguments.of("""
						{\"nodes\": [{\"id\": \"n1\", \"node_type\": \"LLM\"}]}""", "missing non-empty 'edges' array"),
					Arguments.of("""
						{\"nodes\": [{\"id\": \"n1\", \"node_type\": \"LLM\"}], \"edges\": []}""", "missing non-empty 'edges' array"),
					Arguments.of("""
						{\"nodes\": [{\"id\": \"n1\", \"node_type\": \"LLM\"}], \"edges\": {\"source\": \"n1\"}}""", "missing non-empty 'edges' array"),
					Arguments.of("""
						{\"nodes\": [{\"id\": \"n1\", \"node_type\": \"LLM\"}], \"edges\": [\"edge1\"]}""", "malformed edge entry: 'edge1'"),
					Arguments.of("""
						{\"nodes\": [{\"id\": \"n1\", \"node_type\": \"LLM\"}], \"edges\": [{\"source\": \"n1\"}]}""", "edge missing source or target: {'source': 'n1'}"),
					Arguments.of("""
						{\"nodes\": [{\"id\": \"n1\", \"node_type\": \"LLM\"}], \"edges\": [{\"source\": 123, \"target\": \"n1\"}]}""", "edge missing source or target: {'source': 123, 'target': 'n1'}"),
					Arguments.of("""
						{\"nodes\": [{\"id\": \"n1\", \"node_type\": \"LLM\"}], \"edges\": [{\"source\": \"n1\", \"target\": \"ghost\"}]}""", "edge references unknown node: {'source': 'n1', 'target': 'ghost'}")
			);
		}

		@Test
		void returnsTheSameObjectWhenValid() {
			Map<String, Object> parsed = plan("{\"nodes\": [{\"id\": \"n1\", \"node_type\": \"Start\"}],"
					+ " \"edges\": [{\"source\": \"n1\", \"target\": \"n1\"}]}");
			assertSame(parsed, PlannerStage.validatePlannerSchema(parsed, DIFY));
		}

		@Test
		void errorMessageCarriesTheStage() {
			Map<String, Object> parsed = plan("{\"edges\": []}");
			StageSchemaException error = assertThrows(StageSchemaException.class,
					() -> PlannerStage.validatePlannerSchema(parsed, DIFY));
			assertTrue(error.getMessage().startsWith("Planner schema invalid: "), error.getMessage());
			assertEquals("Planner", error.stage);
		}

		/** 空 nodes 提前返回：连不合法的 edges 都不看（Dify 的顺序就是这样）。 */
		@Test
		void emptyNodesReturnsEarlyEvenWithMalformedEdges() {
			Map<String, Object> emptyNodes = plan("{\"nodes\": [], \"edges\": [7]}");
			assertSame(emptyNodes, PlannerStage.validatePlannerSchema(emptyNodes, DIFY));
		}

		/** NaN 在 Python 里是真值，所以它就是合法的 node_type（只判真值、不查类型）。 */
		@Test
		void nanNodeTypeIsAcceptedLikePythonTruthiness() {
			assertNotNull(PlannerStage.validatePlannerSchema(
					plan("{\"nodes\": [{\"id\": \"n1\", \"node_type\": NaN}], \"edges\": [{\"source\": \"n1\", \"target\": \"n1\"}]}"),
					DIFY));
		}
	}

	@Nested
	class Admin {

		/** 计划给的钉子：system + user 两条消息，user 的段落顺序与 Dify 版式一致、没有空段。 */
		@Test
		void plannerMessagesFollowTheDifyLayout() {
			PlannerStage.PlannerInput in = input("Summarize text", "", "", List.of());
			List<LlmClient.Message> messages = PlannerStage.plannerMessages(in);
			assertEquals(2, messages.size());
			assertEquals("system", messages.get(0).role());
			assertTrue(messages.get(0).content().startsWith("You are a"));
			assertTrue(messages.get(0).content().contains("workflow planner"));
			assertEquals("user", messages.get(1).role());
			String user = messages.get(1).content();
			assertTrue(user.indexOf("# User instruction") < user.indexOf("Summarize text"));
			assertTrue(user.trim().endsWith("Return the JSON plan now."));
			assertFalse(user.contains("# Ideal output"));

			PlannerStage.PlannerInput full = input("x", "理想的输出", "- p/t [provider_id=\"p\"; tool_name=\"t\"]",
					List.of(Map.of("kb_id", "k1", "name", "KB", "description", "d")));
			String u2 = PlannerStage.plannerMessages(full).get(1).content();
			assertTrue(u2.contains("# Ideal output") && u2.contains("理想的输出"));
			assertTrue(u2.contains("- p/t") && u2.contains("k1") && u2.contains("KB"));
			assertTrue(u2.indexOf("# User instruction") < u2.indexOf("# Ideal output"));
			assertTrue(u2.indexOf("# Ideal output") < u2.indexOf("- p/t"));
			assertTrue(u2.indexOf("- p/t") < u2.indexOf("k1"));
		}

		/** 计划给的钉子：admin 契约（标记类型换成 admin 的四个）。 */
		@Test
		void plannerSchemaIsTheDifyContract() {
			Map<String, Object> ok = Json.readMap(
					"{\"nodes\":[{\"id\":\"node1\",\"node_type\":\"Start\"},{\"id\":\"node2\",\"node_type\":\"End\"}],\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"}]}");
			assertEquals(ok, PlannerStage.validatePlannerSchema(ok, ADMIN));
			StageSchemaException e = assertThrows(StageSchemaException.class,
					() -> PlannerStage.validatePlannerSchema(Json.readMap("{\"nodes\":{}}"), ADMIN));
			assertEquals("Planner schema invalid: missing 'nodes' array", e.getMessage());
			assertThrows(StageSchemaException.class, () -> PlannerStage.validatePlannerSchema(
					Json.readMap("{\"nodes\":[{\"node_type\":\"IteratorStart\",\"id\":\"n\"}],\"edges\":[]}"), ADMIN));
			assertThrows(StageSchemaException.class, () -> PlannerStage.validatePlannerSchema(
					Json.readMap("{\"nodes\":[{\"node_type\":\"LLM\",\"id\":\"a\"},{\"node_type\":\"LLM\",\"id\":\"a\"}],\"edges\":[]}"), ADMIN));
			assertThrows(StageSchemaException.class, () -> PlannerStage.validatePlannerSchema(
					Json.readMap("{\"nodes\":[{\"node_type\":\"LLM\",\"id\":\"a\"}],\"edges\":[{\"source\":\"a\",\"target\":\"zz\"}]}"), ADMIN));
			assertThrows(StageSchemaException.class, () -> PlannerStage.validatePlannerSchema(
					Json.readMap("{\"nodes\":[{\"node_type\":\"LLM\",\"id\":\"a\"}],\"edges\":[]}"), ADMIN));
			// 空计划放行，上层报 EMPTY_PLAN
			assertEquals(Json.readMap("{\"nodes\":[]}"),
					PlannerStage.validatePlannerSchema(Json.readMap("{\"nodes\":[]}"), ADMIN));
		}

		/** 原 PlannerContractTest 并入：四个生成器拥有的标记一律拒绝（engine 的词表决定，不写死在实现里）。 */
		@ParameterizedTest
		@ValueSource(strings = { "IteratorStart", "IteratorEnd", "ParallelStart", "ParallelEnd" })
		void generatorOwnedMarkersAreRejected(String marker) {
			StageSchemaException e = assertThrows(StageSchemaException.class, () -> PlannerStage.validatePlannerSchema(
					plan("{\"nodes\": [{\"id\": \"n1\", \"node_type\": \"" + marker + "\"}], \"edges\": []}"), ADMIN));
			assertEquals("Planner schema invalid: container start markers are owned by the generator", e.getMessage());
		}

		/** 标记检查在 id 检查之前：没有 id 的标记节点先吃到标记文案（Dify 的分支顺序）。 */
		@Test
		void containerMarkerCheckComesBeforeTheIdCheck() {
			StageSchemaException e = assertThrows(StageSchemaException.class, () -> PlannerStage
				.validatePlannerSchema(plan("{\"nodes\": [{\"node_type\": \"ParallelStart\"}], \"edges\": []}"), ADMIN));
			assertEquals("Planner schema invalid: container start markers are owned by the generator", e.getMessage());
		}

	}

}
