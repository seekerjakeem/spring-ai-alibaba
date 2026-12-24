package com.alibaba.cloud.ai.studio.generator.generator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * {@link Json} 与 {@link Graphs} 的辅助契约（计划 4a「测试辅助」一节）：后续每个任务的测试都靠它们搭图，所以形状在这里钉死。
 */
class TestHelpersTest {

	@Test
	void helpersBuildTheInternalShape() {
		// 节点：键只有 id / type / position / data，位置是 {0, 0}，不带 width
		Map<String, Object> node = Graphs.node("n1", "LLM", "{\"a\":1}");
		assertEquals(List.of("id", "type", "position", "data"), new ArrayList<>(node.keySet()));
		assertEquals("custom", node.get("type"));
		assertEquals(Json.read("{\"x\":0,\"y\":0}"), node.get("position"));
		assertEquals(Json.readMap("{\"type\":\"LLM\",\"a\":1}"), Graphs.data(node));
		assertFalse(node.containsKey("width"));
		assertEquals("n1", Graphs.id(node));

		// 边：sourceHandle 非 null 才写，targetHandle 恒为 target
		Map<String, Object> plain = Graphs.edge("a", "b", null);
		assertEquals("a", plain.get("source"));
		assertEquals("b", plain.get("target"));
		assertFalse(plain.containsKey("sourceHandle"));
		assertEquals("b", plain.get("targetHandle"));
		Map<String, Object> keyed = Graphs.edge("a", "b", "true");
		assertEquals("true", keyed.get("sourceHandle"));
		assertEquals("b", keyed.get("targetHandle"));

		// 端点三元组：sourceHandle 缺失时写 null
		assertEquals("a|null|b", Graphs.endpoint(plain));
		assertEquals("a|true|b", Graphs.endpoint(keyed));
		assertEquals(List.of("a|null|b", "a|true|b"), Graphs.endpoints(List.of(plain, keyed)));

		// 图：nodes / edges 给的就是传入的列表本身
		List<Map<String, Object>> nodes = new ArrayList<>(List.of(node));
		List<Map<String, Object>> edges = new ArrayList<>(List.of(plain));
		Map<String, Object> graph = Graphs.graph(nodes, edges);
		assertSame(nodes, Graphs.nodes(graph));
		assertSame(edges, Graphs.edges(graph));
		assertEquals(List.of("n1"), Graphs.ids(Graphs.nodes(graph)));
		assertEquals(List.of("a|null|b"), Graphs.endpoints(Graphs.edges(graph)));

		// 写出紧凑、保持键序；写出再读回按值相等
		String json = "{\"b\":[1,2],\"a\":\"x\"}";
		Object value = Json.read(json);
		assertEquals(json, Json.write(value));
		assertEquals(value, Json.read(Json.write(value)));
		assertEquals(Json.readMap(json), value);
		assertEquals(Json.readList("[1,2]"), ((Map<?, ?>) value).get("b"));

		// 深拷贝：按值相等、不是同一个对象、不共享可变子容器
		Map<String, Object> original = Json.readMap("{\"a\":{\"b\":[1]},\"c\":\"s\"}");
		Map<String, Object> copy = Json.copy(original);
		assertEquals(original, copy);
		assertNotSame(original, copy);
		@SuppressWarnings("unchecked")
		Map<String, Object> originalInner = (Map<String, Object>) original.get("a");
		@SuppressWarnings("unchecked")
		Map<String, Object> copyInner = (Map<String, Object>) copy.get("a");
		assertNotSame(originalInner, copyInner);
		assertNotSame(originalInner.get("b"), copyInner.get("b"));
		// 改拷贝里的子容器，原对象不受影响
		@SuppressWarnings("unchecked")
		List<Object> copyList = (List<Object>) copyInner.get("b");
		copyList.add(2);
		copyInner.put("x", true);
		assertEquals(Json.readMap("{\"a\":{\"b\":[1]},\"c\":\"s\"}"), original);
		assertEquals(Json.readMap("{\"a\":{\"b\":[1,2],\"x\":true},\"c\":\"s\"}"), copy);
	}

}
