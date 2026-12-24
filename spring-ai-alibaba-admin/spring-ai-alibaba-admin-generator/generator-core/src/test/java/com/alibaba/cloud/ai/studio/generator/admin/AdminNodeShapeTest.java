package com.alibaba.cloud.ai.studio.generator.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.alibaba.cloud.ai.studio.generator.generator.Graphs;
import com.alibaba.cloud.ai.studio.generator.generator.Json;

/**
 * {@link AdminEngine} 的形状方法（委托 {@code AdminNodeShape}）：画布上的默认值、容器子节点的槽位、标记节点与
 * 边的装配。期望值取自计划 4a·任务 1；Dify 只提供前五项包装默认值（{@code _fill_node_defaults}、{@code _fill_edge_defaults}），
 * 其余形状与布局常量来自设计稿 §9.5。
 */
class AdminNodeShapeTest {

	private final AdminEngine engine = new AdminEngine();

	@Test void layoutConstantsMatchTheDesign() {
		assertEquals(12.0, engine.layoutXOffset());
		assertEquals(470.0, engine.layoutXStep());
		assertEquals(12.0, engine.layoutYOffset());
		assertEquals(340.0, engine.layoutYStep());
	}

	@Test void markerNodesHaveTheAdminShape() {
		Map<String, Object> start = engine.newMarkerNode("Iterator_107n", "IteratorStart", 2);
		Map<String, Object> end = engine.newMarkerNode("Iterator_107n", "IteratorEnd", 2);
		assertEquals(Json.readMap("{\"type\":\"custom\",\"parentId\":\"Iterator_107n\",\"position\":{\"x\":50,\"y\":152},\"width\":200,"
				+ "\"data\":{\"type\":\"IteratorStart\",\"title\":\"\",\"desc\":\"\",\"selected\":false,"
				+ "\"input_params\":[],\"output_params\":[],\"node_param\":{}}}"), start);
		assertEquals("IteratorEnd", Graphs.data(end).get("type"));
		assertEquals(Json.read("{\"x\":1235,\"y\":152}"), end.get("position"));
	}

	@Test void containerChildrenGetRelativeSlots() {
		Map<String, Object> child = Graphs.node("LLM_ab12", "LLM", "{}");
		engine.stampContainerChild(child, "Iterator_107n", "Iterator", 1);
		assertEquals("Iterator_107n", child.get("parentId"));
		assertEquals(Json.read("{\"x\":805,\"y\":152}"), child.get("position"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void nodeDefaultsFillTheAdminEnvelope() {
		List<Map<String, Object>> nodes = new ArrayList<>(List.of(
				Graphs.node("LLM_9V8G", "LLM", "{\"node_param\":{\"prompt_content\":\"x\"}}"), Graphs.node("End_OJNP", "End", "{}")));
		nodes.get(0).remove("type");
		nodes.get(0).remove("position");
		((Map<String, Object>) nodes.get(0).get("data")).remove("title");
		nodes.forEach(n -> engine.fillNodeDefaults(n, nodes));
		Map<String, Object> llm = nodes.get(0);
		assertEquals("custom", llm.get("type"));
		assertEquals(Json.read("{\"x\":0,\"y\":0}"), llm.get("position"));
		assertEquals(320, llm.get("width"));
		assertEquals(Json.readMap("{\"type\":\"LLM\",\"title\":\"LLM_9V8G\",\"desc\":\"\",\"selected\":false,"
				+ "\"input_params\":[],\"output_params\":[],\"node_param\":{\"prompt_content\":\"x\"}}"), Graphs.data(llm));
		assertEquals(320, nodes.get(1).get("width"));
		assertEquals("End_OJNP", Graphs.data(nodes.get(1)).get("title"));
	}

	@Test void containersAreSizedByTheirRealChildren() {
		List<Map<String, Object>> nodes = new ArrayList<>(List.of(
				Graphs.node("Iterator_107n", "Iterator", "{}"), engine.newMarkerNode("Iterator_107n", "IteratorStart", 2),
				Graphs.node("LLM_aaaa", "LLM", "{}"), Graphs.node("Script_bbbb", "Script", "{}"),
				engine.newMarkerNode("Iterator_107n", "IteratorEnd", 2)));
		nodes.get(2).put("parentId", "Iterator_107n");
		nodes.get(3).put("parentId", "Iterator_107n");
		nodes.forEach(n -> engine.fillNodeDefaults(n, nodes));
		assertEquals(1495, nodes.get(0).get("width")); // 375 + 430 × 2 + 260
		assertEquals(400, nodes.get(0).get("height"));
		assertEquals(320, nodes.get(2).get("width"));
		assertEquals(200, nodes.get(1).get("width"));
	}

	@Test void edgeDefaultsUseTheEndpointsAsHandles() {
		Map<String, Object> edge = Graphs.edge("LLM_9V8G", "End_OJNP", null);
		edge.remove("targetHandle");
		engine.fillEdgeDefaults(edge);
		assertEquals("LLM_9V8G", edge.get("sourceHandle"));
		assertEquals("End_OJNP", edge.get("targetHandle"));
		edge = Graphs.edge("Judge_x", "LLM_9V8G", "true");
		engine.fillEdgeDefaults(edge);
		assertEquals("true", edge.get("sourceHandle")); // 已有的 handle 不动
	}

}
