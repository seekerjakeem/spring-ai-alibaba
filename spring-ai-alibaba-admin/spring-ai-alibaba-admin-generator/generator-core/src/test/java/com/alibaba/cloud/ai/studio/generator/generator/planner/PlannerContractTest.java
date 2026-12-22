package com.alibaba.cloud.ai.studio.generator.generator.planner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.alibaba.cloud.ai.studio.generator.generator.invoke.StageSchemaException;
import com.alibaba.cloud.ai.studio.generator.jsonrepair.JsonRepair;

/**
 * {@link PlannerContract}：逐句对应 Dify {@code _validate_planner_schema}（{@code runner.py:1318-1352}），
 * 唯一的有意差别是生成器拥有的四个标记类型。期望的 detail 是原版抛出的文案去掉
 * {@code "Planner schema invalid: "} 前缀之后的部分（前缀由 {@link StageSchemaException} 的构造器拼），
 * 全部由控制者用真实 Python 实跑得到，一个字都不改。
 */
class PlannerContractTest {

	private static Map<String, Object> plan(String json) {
		@SuppressWarnings("unchecked")
		Map<String, Object> parsed = (Map<String, Object>) JsonRepair.loads(json);
		return parsed;
	}

	private static Stream<Arguments> plans() {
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
					{\"nodes\": [{\"id\": \"n1\", \"node_type\": \"IteratorStart\"}], \"edges\": []}""", "container start markers are owned by the generator"),
				Arguments.of("""
					{\"nodes\": [{\"id\": \"n1\", \"node_type\": \"ParallelEnd\"}], \"edges\": []}""", "container start markers are owned by the generator"),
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
					{\"nodes\": [{\"id\": \"\u00a0\", \"node_type\": \"LLM\"}], \"edges\": []}""", "node missing non-empty id: {'id': '\\xa0', 'node_type': 'LLM'}"),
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
					{\"nodes\": [{\"id\": \"n1\", \"node_type\": \"LLM\"}], \"edges\": [{\"source\": \"n1\", \"target\": \"ghost\"}]}""", "edge references unknown node: {'source': 'n1', 'target': 'ghost'}"),
				Arguments.of("""
					{\"nodes\": [{\"node_type\": \"IteratorStart\"}], \"edges\": []}""", "container start markers are owned by the generator")
		);
	}

	@ParameterizedTest
	@MethodSource("plans")
	void plannerSchemaValidationMatchesDify(String planJson, String expectedDetail) {
		Map<String, Object> parsed = plan(planJson);
		if (expectedDetail == null) {
			// 合法：原样返回同一个对象
			assertSame(parsed, PlannerContract.validatePlannerSchema(parsed));
			return;
		}
		StageSchemaException error = assertThrows(StageSchemaException.class,
				() -> PlannerContract.validatePlannerSchema(parsed));
		assertEquals("Planner schema invalid: " + expectedDetail, error.getMessage());
	}

	@Test
	void returnsTheSameObjectWhenValid() {
		Map<String, Object> parsed = plan("{\"nodes\": [{\"id\": \"n1\", \"node_type\": \"Start\"}],"
				+ " \"edges\": [{\"source\": \"n1\", \"target\": \"n1\"}]}");
		assertSame(parsed, PlannerContract.validatePlannerSchema(parsed));
	}

	@Test
	void errorMessageCarriesTheStage() {
		Map<String, Object> parsed = plan("{\"edges\": []}");
		StageSchemaException error = assertThrows(StageSchemaException.class,
				() -> PlannerContract.validatePlannerSchema(parsed));
		assertTrue(error.getMessage().startsWith("Planner schema invalid: "), error.getMessage());
		assertEquals("Planner", error.stage);
	}

	/** 另外两个容器标记同样由生成器拥有（表里只钉了 IteratorStart 与 ParallelEnd）。 */
	@Test
	void allFourGeneratorOwnedMarkersAreRejected() {
		for (String marker : new String[] {"IteratorStart", "IteratorEnd", "ParallelStart", "ParallelEnd"}) {
			StageSchemaException e = assertThrows(StageSchemaException.class,
					() -> PlannerContract.validatePlannerSchema(plan("{\"nodes\": [{\"id\": \"n1\", \"node_type\": \"" + marker + "\"}], \"edges\": []}")));
			assertTrue(e.getMessage().endsWith("container start markers are owned by the generator"), e.getMessage());
		}
	}
	/** 空 nodes 提前返回：连不合法的 edges 都不看（Dify 的顺序就是这样）。 */
	@Test
	void emptyNodesReturnsEarlyEvenWithMalformedEdges() {
		Map<String, Object> emptyNodes = plan("{\"nodes\": [], \"edges\": [7]}");
		assertSame(emptyNodes, PlannerContract.validatePlannerSchema(emptyNodes));
	}
	/** NaN 在 Python 里是真值，所以它就是合法的 node_type（只判真值、不查类型）。 */
	@Test
	void nanNodeTypeIsAcceptedLikePythonTruthiness() {
		assertNotNull(PlannerContract.validatePlannerSchema(plan("{\"nodes\": [{\"id\": \"n1\", \"node_type\": NaN}], \"edges\": [{\"source\": \"n1\", \"target\": \"n1\"}]}")));
	}
}
