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
package com.alibaba.cloud.ai.studio.generator.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

import com.alibaba.cloud.ai.studio.generator.generator.ErrorCode;
import com.alibaba.cloud.ai.studio.generator.generator.GenerateError;
import com.alibaba.cloud.ai.studio.generator.generator.graph.GraphPostprocessor;
import com.alibaba.cloud.ai.studio.generator.generator.graph.StructureValidator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 黄金测试：数据库导出的真实样例过一遍后处理 + 校验 + 序列化之后，必须能<b>往返</b>回原样。
 *
 * <p>
 * 这是计划 4a 唯一能证明"整条链子接通"的验证：每个样例由 {@link AdminSnapshots#loadGraph} 转成内部形状，
 * 过 {@link GraphPostprocessor#postprocess} 与 {@link StructureValidator#validate}，再由
 * {@link AdminEngine#serialize} 转回 admin 的最终形状，最后与样例文件逐字段比对（
 * {@link #assertSameWorkflow}）。位置与宽高不比较（生成器自己的布局与样例的手工摆放不同）。
 *
 * <p>
 * 10020 单独一条：它自身带一个悬空引用（设计稿 §9.3 记过的"样例自身的小瑕疵"，引用工作流里不存在的
 * {@code Script_kAXJ}），所以它<b>不该</b>过校验，而要报且只报那一条。
 */
class AdminGoldenTest {

	/** 13 份完整样例里除了 10020 之外的那些（10020 的错误是它自己的，单列）。 */
	static Stream<Long> completeSamples() {
		return AdminSnapshots.COMPLETE.stream().filter(id -> id != 10020L);
	}

	@ParameterizedTest
	@MethodSource("completeSamples")
	void realSamplesSurvivePostprocessValidationAndRoundTrip(long versionId) {
		Map<String, Object> graph = AdminSnapshots.loadGraph(versionId);
		GraphPostprocessor.postprocess(graph, new AdminEngine());
		List<GenerateError> errors = StructureValidator.validate(graph, new AdminEngine(), null);
		assertTrue(errors.isEmpty(), () -> "sample " + versionId + ": " + errors);
		assertSameWorkflow(AdminSnapshots.raw(versionId), new AdminEngine().serialize(graph), versionId);
	}

	@Test
	void llmSampleWithDanglingReferenceIsReportedExactly() {
		Map<String, Object> graph = AdminSnapshots.loadGraph(10020L);
		GraphPostprocessor.postprocess(graph, new AdminEngine());
		List<GenerateError> errors = StructureValidator.validate(graph, new AdminEngine(), null);
		assertEquals(1, errors.size(), () -> "sample 10020: " + errors);
		assertEquals(ErrorCode.UNKNOWN_NODE_REFERENCE, errors.get(0).code());
		assertEquals("Script_kAXJ", errors.get(0).nodeId());
		assertEquals("Reference ${Script_kAXJ.output} points at unknown node 'Script_kAXJ'", errors.get(0).detail());
		assertSameWorkflow(AdminSnapshots.raw(10020L), new AdminEngine().serialize(graph), 10020L);
	}

	/**
	 * 两边"同一张工作流"的判定：节点集合（按 id）相同，每个节点的 {@code type} / {@code name} / {@code config}
	 * 深相等；边集合（按 id）相同，每条边的 {@code source} / {@code source_handle} / {@code target} /
	 * {@code target_handle} 相等；{@code global_config} 深相等。<b>位置与宽高不比较</b>（生成器自己的布局）。
	 * 容器：容器的子节点收在 {@code node_param.block} 里，逐节点按同一个规则递归比较。
	 */
	private static void assertSameWorkflow(Map<String, Object> raw, Map<String, Object> serialized, long versionId) {
		List<Map<String, Object>> rawNodes = AdminSnapshots.nodes(raw);
		List<Map<String, Object>> outNodes = AdminSnapshots.nodes(serialized);
		assertEquals(rawNodes.size(), outNodes.size(), () -> "sample " + versionId + ": top-level node count");
		for (Map<String, Object> rawNode : rawNodes) {
			Map<String, Object> outNode = byId(outNodes, string(rawNode.get("id")));
			assertSameNode(rawNode, outNode, versionId);
		}
		List<Map<String, Object>> rawEdges = AdminSnapshots.edges(raw);
		List<Map<String, Object>> outEdges = AdminSnapshots.edges(serialized);
		assertEquals(rawEdges.size(), outEdges.size(), () -> "sample " + versionId + ": top-level edge count");
		for (Map<String, Object> rawEdge : rawEdges) {
			Map<String, Object> outEdge = byId(outEdges, string(rawEdge.get("id")));
			for (String field : List.of("source", "target", "source_handle", "target_handle")) {
				assertEquals(rawEdge.get(field), outEdge.get(field), () -> "sample " + versionId + ": edge "
						+ rawEdge.get("id") + " field " + field);
			}
		}
		assertEquals(raw.get("global_config"), serialized.get("global_config"),
				() -> "sample " + versionId + ": global_config");
	}

	@SuppressWarnings("unchecked")
	private static void assertSameNode(Map<String, Object> rawNode, Map<String, Object> outNode, long versionId) {
		String id = string(rawNode.get("id"));
		for (String field : List.of("type", "name")) {
			assertEquals(rawNode.get(field), outNode.get(field), () -> "sample " + versionId + ": node " + id + " " + field);
		}
		assertEquals(rawNode.get("config"), outNode.get("config"), () -> "sample " + versionId + ": node " + id + " config");
		// 容器：递归比 block 里的子节点与内部边
		Map<String, Object> rawBlock = blockOf(rawNode);
		Map<String, Object> outBlock = blockOf(outNode);
		if (rawBlock == null) {
			assertEquals(null, outBlock, () -> "sample " + versionId + ": node " + id + " unexpected block");
			return;
		}
		Objects.requireNonNull(outBlock, "missing block on node " + id);
		List<Map<String, Object>> rawChildren = (List<Map<String, Object>>) rawBlock.get("nodes");
		List<Map<String, Object>> outChildren = (List<Map<String, Object>>) outBlock.get("nodes");
		assertEquals(rawChildren.size(), outChildren.size(), () -> "sample " + versionId + ": node " + id + " children");
		for (Map<String, Object> rawChild : rawChildren) {
			assertSameNode(rawChild, byId(outChildren, string(rawChild.get("id"))), versionId);
		}
		List<Map<String, Object>> rawInner = (List<Map<String, Object>>) rawBlock.get("edges");
		List<Map<String, Object>> outInner = (List<Map<String, Object>>) outBlock.get("edges");
		assertEquals(rawInner.size(), outInner.size(), () -> "sample " + versionId + ": node " + id + " inner edges");
		for (Map<String, Object> rawEdge : rawInner) {
			Map<String, Object> outEdge = byId(outInner, string(rawEdge.get("id")));
			for (String field : List.of("source", "target", "source_handle", "target_handle")) {
				assertEquals(rawEdge.get(field), outEdge.get(field),
						() -> "sample " + versionId + ": inner edge " + rawEdge.get("id") + " field " + field);
			}
		}
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> blockOf(Map<String, Object> node) {
		Map<String, Object> config = (Map<String, Object>) node.get("config");
		if (config == null) {
			return null;
		}
		Map<String, Object> nodeParam = (Map<String, Object>) config.get("node_param");
		if (nodeParam == null) {
			return null;
		}
		Object block = nodeParam.get("block");
		return block instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
	}

	private static Map<String, Object> byId(List<Map<String, Object>> nodes, String id) {
		for (Map<String, Object> node : nodes) {
			if (id.equals(string(node.get("id")))) {
				return node;
			}
		}
		throw new AssertionError("node not found in the serialized graph: " + id);
	}

	private static String string(Object value) {
		return value instanceof String text ? text : "";
	}

}
