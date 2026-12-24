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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.studio.generator.generator.Json;
import org.junit.jupiter.api.Test;

/**
 * {@code AdminEngine.serialize}（内部形状 → admin 最终形状）的用例，夹具与断言照计划 4a·任务 8 的 Step 1。
 */
class AdminSerializeTest {

	@Test
	void flatGraphBecomesTheAdminEnvelope() {
		Map<String, Object> graph = Json.readMap("{\"nodes\":[{\"id\":\"Start_a1b2\",\"type\":\"custom\",\"position\":{\"x\":12,\"y\":12},\"width\":320,"
				+ "\"data\":{\"type\":\"Start\",\"title\":\"开始\",\"desc\":\"d\",\"selected\":false,\"input_params\":[],\"output_params\":[{\"key\":\"city\",\"type\":\"String\"}],\"node_param\":{}}}],"
				+ "\"edges\":[{\"id\":\"Start_a1b2-Start_a1b2-End_g7h8-End_g7h8\",\"source\":\"Start_a1b2\",\"sourceHandle\":\"Start_a1b2\",\"target\":\"End_g7h8\",\"targetHandle\":\"End_g7h8\"}],"
				+ "\"global_config\":{\"history_config\":{\"history_switch\":false,\"history_max_round\":5},\"variable_config\":{\"conversation_params\":[]}}}");
		Map<String, Object> out = new AdminEngine().serialize(graph);
		assertEquals(Json.readMap("{\"nodes\":[{\"id\":\"Start_a1b2\",\"name\":\"开始\",\"type\":\"Start\",\"desc\":\"d\",\"config\":{\"input_params\":[],"
				+ "\"output_params\":[{\"key\":\"city\",\"type\":\"String\"}],\"node_param\":{}},\"position\":{\"x\":12,\"y\":12},\"width\":320}],"
				+ "\"edges\":[{\"id\":\"Start_a1b2-Start_a1b2-End_g7h8-End_g7h8\",\"source\":\"Start_a1b2\",\"target\":\"End_g7h8\",\"source_handle\":\"Start_a1b2\",\"target_handle\":\"End_g7h8\"}],"
				+ "\"global_config\":{\"history_config\":{\"history_switch\":false,\"history_max_round\":5},\"variable_config\":{\"conversation_params\":[]}}}"),
				out);
	}

	@Test
	@SuppressWarnings("unchecked")
	void containerChildrenAreNestedIntoTheBlock() {
		Map<String, Object> graph = Json.readMap("{\"nodes\":[{\"id\":\"Iterator_107n\",\"type\":\"custom\",\"position\":{\"x\":12,\"y\":12},\"width\":1495,\"height\":400,"
				+ "\"data\":{\"type\":\"Iterator\",\"title\":\"Loop\",\"desc\":\"\",\"selected\":false,\"input_params\":[],\"output_params\":[],\"node_param\":{\"iterator_type\":\"byArray\"}}},"
				+ "{\"id\":\"IteratorStart_107n\",\"type\":\"custom\",\"parentId\":\"Iterator_107n\",\"position\":{\"x\":50,\"y\":152},\"width\":200,"
				+ "\"data\":{\"type\":\"IteratorStart\",\"title\":\"\",\"desc\":\"\",\"selected\":false,\"input_params\":[],\"output_params\":[],\"node_param\":{}}},"
				+ "{\"id\":\"LLM_9V8G\",\"type\":\"custom\",\"parentId\":\"Iterator_107n\",\"position\":{\"x\":805,\"y\":152},\"width\":320,"
				+ "\"data\":{\"type\":\"LLM\",\"title\":\"LLM\",\"desc\":\"\",\"selected\":false,\"input_params\":[],\"output_params\":[],\"node_param\":{}}}],"
				+ "\"edges\":[{\"id\":\"a\",\"source\":\"IteratorStart_107n\",\"sourceHandle\":\"IteratorStart_107n\",\"target\":\"LLM_9V8G\",\"targetHandle\":\"LLM_9V8G\"}],\"global_config\":{}}");
		Map<String, Object> out = new AdminEngine().serialize(graph);
		assertEquals(1, com.alibaba.cloud.ai.studio.generator.generator.Graphs.nodes(out).size());
		Map<String, Object> iterator = com.alibaba.cloud.ai.studio.generator.generator.Graphs.nodes(out).get(0);
		assertEquals(Json.read("[\"id\",\"name\",\"config\",\"position\",\"width\",\"height\",\"type\"]"),
				new ArrayList<>(iterator.keySet()));
		Map<String, Object> block = (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) iterator
			.get("config")).get("node_param")).get("block");
		assertEquals(List.of("IteratorStart_107n", "LLM_9V8G"),
				com.alibaba.cloud.ai.studio.generator.generator.Graphs.ids(
						com.alibaba.cloud.ai.studio.generator.generator.Graphs.nodes(block)));
		assertEquals("Iterator_107n",
				com.alibaba.cloud.ai.studio.generator.generator.Graphs.nodes(block).get(1).get("parent_id"));
		assertEquals(List.of("id", "name", "parent_id", "config", "position", "width", "type"),
				new ArrayList<>(com.alibaba.cloud.ai.studio.generator.generator.Graphs.nodes(block).get(1).keySet()));
		assertEquals(1, com.alibaba.cloud.ai.studio.generator.generator.Graphs.edges(block).size());
		assertTrue(com.alibaba.cloud.ai.studio.generator.generator.Graphs.edges(out).isEmpty());
	}

	@Test
	void aNullGraphSerializesToNull() {
		assertNull(new AdminEngine().serialize(null));
	}

}
