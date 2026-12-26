package com.alibaba.cloud.ai.studio.generator.generator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 搭内部形状的图与节点的测试辅助（计划 4a 的测试辅助，各任务的测试共用）。
 *
 * <p>
 * 内部形状（计划 4a 的 Global Constraints）：图 {@code {"nodes": [...], "edges": [...]}}；节点
 * {@code {id, type, position, parentId?, width?, height?, data: {type, title, desc, selected, input_params,
 * output_params, node_param}}}；边 {@code {id, source, sourceHandle, target, targetHandle}}。返回的都是可变的
 * {@code LinkedHashMap}，测试可以随手增删键。
 */
public final class Graphs {

	/** 流水线期间节点的包装层类型：引擎自己的数据类型写在 {@code data.type}。 */
	private static final String WRAPPER_TYPE = "custom";

	private Graphs() {
	}

	/**
	 * 搭一个节点：{@code {id, type: "custom", position: {x: 0, y: 0}, data: {type, **dataJson}}}。
	 * <p>
	 * {@code dataJson} 里的键按原顺序并进 {@code data}，与 {@code type} 同名时以后者为准（同 Python 的
	 * {@code {type, **dataJson}}）。节点不带 {@code width}，方便测默认值。
	 * @param id 节点 id
	 * @param type 节点的数据类型（写进 {@code data.type}）
	 * @param dataJson 并进 {@code data} 的 JSON 对象文本；{@code null} 表示没有别的键
	 * @return 新建的可变节点
	 */
	public static Map<String, Object> node(String id, String type, String dataJson) {
		Map<String, Object> position = new LinkedHashMap<>();
		position.put("x", 0);
		position.put("y", 0);
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("type", type);
		if (dataJson != null) {
			data.putAll(Json.readMap(dataJson));
		}
		Map<String, Object> node = new LinkedHashMap<>();
		node.put("id", id);
		node.put("type", WRAPPER_TYPE);
		node.put("position", position);
		node.put("data", data);
		return node;
	}

	/**
	 * 搭一条边：{@code {source, target, sourceHandle?, targetHandle}}。{@code sourceHandle} 非 {@code null} 才写入，
	 * {@code targetHandle} 恒为 {@code target}。
	 * @param source 起点节点 id
	 * @param target 终点节点 id
	 * @param sourceHandle 起点的 handle；{@code null} 表示不写这个键
	 * @return 新建的可变边
	 */
	public static Map<String, Object> edge(String source, String target, String sourceHandle) {
		Map<String, Object> edge = new LinkedHashMap<>();
		edge.put("source", source);
		edge.put("target", target);
		if (sourceHandle != null) {
			edge.put("sourceHandle", sourceHandle);
		}
		edge.put("targetHandle", target);
		return edge;
	}

	/**
	 * 搭一张图：{@code {nodes, edges}}，两个列表原样放进去（不复制，拿到的就是传入的可变列表）。
	 * @param nodes 节点列表
	 * @param edges 边列表
	 * @return 新建的可变图
	 */
	public static Map<String, Object> graph(List<Map<String, Object>> nodes, List<Map<String, Object>> edges) {
		Map<String, Object> graph = new LinkedHashMap<>();
		graph.put("nodes", nodes);
		graph.put("edges", edges);
		return graph;
	}

	/** 节点的 {@code data}（没有这个键时为 {@code null}）。 */
	@SuppressWarnings("unchecked")
	public static Map<String, Object> data(Map<String, Object> node) {
		return (Map<String, Object>) node.get("data");
	}

	/**
	 * 按节点在图里找节点（终局配置与图共用同一形状）。
	 * @param graph 图（{@code nodes} 列表）
	 * @param id 节点 id
	 * @return 该节点
	 * @throws IllegalArgumentException 图里没有这个 id 时（测试里说明意图比返回 {@code null} 好）
	 */
	public static Map<String, Object> node(Map<String, Object> graph, String id) {
		for (Map<String, Object> node : nodes(graph)) {
			if (id(node).equals(id)) {
				return node;
			}
		}
		throw new IllegalArgumentException("no node with id " + id + " in the graph");
	}

	/** 节点的 {@code id}。 */
	public static String id(Map<String, Object> node) {
		return (String) node.get("id");
	}

	/** 一组节点的 id，按列表顺序。 */
	public static List<String> ids(List<Map<String, Object>> nodes) {
		List<String> ids = new ArrayList<>(nodes.size());
		for (Map<String, Object> node : nodes) {
			ids.add(id(node));
		}
		return ids;
	}

	/**
	 * 边的端点三元组 {@code source|sourceHandle|target}；{@code sourceHandle} 缺失时写出字面量 {@code null}。
	 * @param edge 边
	 * @return 端点三元组
	 */
	public static String endpoint(Map<String, Object> edge) {
		return edge.get("source") + "|" + edge.get("sourceHandle") + "|" + edge.get("target");
	}

	/** 一组边的端点三元组，按列表顺序。 */
	public static List<String> endpoints(List<Map<String, Object>> edges) {
		List<String> endpoints = new ArrayList<>(edges.size());
		for (Map<String, Object> edge : edges) {
			endpoints.add(endpoint(edge));
		}
		return endpoints;
	}

	/** 图的节点列表——图里那一个列表本身（可修改）；图里没有这个键时为 {@code null}。 */
	@SuppressWarnings("unchecked")
	public static List<Map<String, Object>> nodes(Map<String, Object> graph) {
		return (List<Map<String, Object>>) graph.get("nodes");
	}

	/** 图的边列表——图里那一个列表本身（可修改）；图里没有这个键时为 {@code null}。 */
	@SuppressWarnings("unchecked")
	public static List<Map<String, Object>> edges(Map<String, Object> graph) {
		return (List<Map<String, Object>>) graph.get("edges");
	}

}
