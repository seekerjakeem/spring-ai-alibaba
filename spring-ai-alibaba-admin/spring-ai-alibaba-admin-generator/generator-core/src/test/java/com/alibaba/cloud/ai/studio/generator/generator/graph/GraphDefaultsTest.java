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
package com.alibaba.cloud.ai.studio.generator.generator.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.alibaba.cloud.ai.studio.generator.generator.Graphs;
import com.alibaba.cloud.ai.studio.generator.generator.Json;
import com.alibaba.cloud.ai.studio.generator.admin.AdminEngine;
import com.alibaba.cloud.ai.studio.generator.generator.engine.DifyTestEngine;

/**
 * {@link GraphDefaults} 的转调壳：字段名与默认值由引擎给，这里钉 Dify 侧的取值（{@link DifyTestEngine}）与
 * admin 侧的端点 handle 规则（{@link AdminEngine}）。
 *
 * <p>
 * {@link GraphDefaults#decorateEdge} 没有上游测试覆盖（控制者裁决 F），保持纯转调，不在此测试。
 */
class GraphDefaultsTest {

	private final DifyTestEngine dify = new DifyTestEngine();

	private final AdminEngine admin = new AdminEngine();

	/** @see runner.py:3247-3268、1898-1914 */
	@Test
	void difyDefaultsAreUnchanged() {
		List<Map<String, Object>> nodes = new ArrayList<>(
				List.of(Graphs.node("n1", "start", "{}"), Graphs.node("n2start", "iteration-start", "{}")));
		nodes.get(1).put("parentId", "n1");
		GraphDefaults.fillNodes(nodes, dify);
		Map<String, Object> n1 = nodes.get(0), marker = nodes.get(1);
		assertEquals("custom", n1.get("type"));
		assertEquals("n1", Graphs.data(n1).get("title"));
		assertEquals("", Graphs.data(n1).get("desc"));
		assertEquals(false, Graphs.data(n1).get("selected"));
		assertEquals(244, n1.get("width"));
		assertEquals(100, n1.get("height"));
		assertEquals("right", n1.get("sourcePosition"));
		assertEquals("left", n1.get("targetPosition"));
		assertEquals(Json.read("{\"x\":0,\"y\":0}"), n1.get("positionAbsolute"));
		assertEquals("custom-iteration-start", marker.get("type"));
		assertEquals(1002, marker.get("zIndex"));
		assertEquals("parent", marker.get("extent"));
		Map<String, Object> edge = Json.readMap("{\"source\":\"n1\",\"target\":\"n2\"}");
		GraphDefaults.fillEdge(edge, dify);
		assertEquals("custom", edge.get("type"));
		assertEquals("source", edge.get("sourceHandle"));
		assertEquals("target", edge.get("targetHandle"));
	}

	@Test
	void adminEdgesGetEndpointHandles() {
		Map<String, Object> edge = Graphs.edge("Start_a1b2", "End_g7h8", null);
		edge.remove("targetHandle");
		GraphDefaults.fillEdge(edge, admin);
		assertEquals("Start_a1b2", edge.get("sourceHandle"));
		assertEquals("End_g7h8", edge.get("targetHandle"));
	}

}
