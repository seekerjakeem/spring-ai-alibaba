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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * admin 侧节点与边的画布形状（生成器侧的静态规则，无状态；包内可见）。
 *
 * <p>
 * {@link AdminEngine} 的形状方法全部委托到这里。形状分两部分：<b>前五项包装默认值</b>是 Dify 的
 * {@code _fill_node_defaults}（{@code runner.py:3247-3262}：{@code type}、{@code data}、
 * {@code data.title} / {@code desc} / {@code selected}）；其余（{@code input_params} / {@code output_params} /
 * {@code node_param}、整数坐标、宽高与容器尺寸）是 admin 自己的形状，来自设计稿 §9.5 与前端 {@code spark-flow}，
 * <b>不是</b> Dify 的——Dify 的包装默认值是 width 244、height 100、浮点坐标，另带
 * {@code positionAbsolute} / {@code sourcePosition} / {@code targetPosition} 与子节点的 {@code zIndex} /
 * {@code extent}，admin 的内部形状一概不要。
 *
 * <p>
 * <b>数值必须是 {@link Integer}</b>：{@code position} / {@code width} / {@code height} 的值的 Java 类型由
 * Jackson 决定——它把小整数字面量读成 {@code Integer}，所以流水线在这三处也存 {@code Integer}；
 * 存成 {@code Double} 或 {@code Long} 会让"按值比较"的断言失败（{@code Integer} 与 {@code Double} 不相等）。
 *
 * @see runner.py:3247-3268 _fill_node_defaults / _fill_edge_defaults
 * @see docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md §9.5
 */
final class AdminNodeShape {

	/** 标记节点的宽度（前端"小号"节点的尺寸）。 */
	private static final int MARKER_WIDTH = 200;

	/** 普通节点（含容器子节点）的宽度。 */
	private static final int NODE_WIDTH = 320;

	/** 容器的高度（画布显示用；前端另有一个 400 的下限）。 */
	private static final int CONTAINER_HEIGHT = 400;

	/** 容器宽度公式的基准项：{@code 375 + 430 × n + 260}。 */
	private static final int CONTAINER_WIDTH_BASE = 375;

	/** 容器宽度公式的留白项（{@code 子节点留白 60 + 结束标记宽 200}）。 */
	private static final int CONTAINER_WIDTH_PADDING = 260;

	/** 起始标记的相对位置。 */
	private static final int START_X = 50;

	/** 结束标记与子节点槽位的 y 坐标（与起始标记同高）。 */
	private static final int SLOT_Y = 152;

	/** 结束标记与子节点槽位的基准 x。 */
	private static final int SLOT_X_BASE = 375;

	/** 结束标记与子节点槽位的步长（一个子节点 / 一个标记占一格）。 */
	private static final int SLOT_STEP = 430;

	private AdminNodeShape() {
	}

	/**
	 * 节点 {@code data.node_param} 的<b>形状</b>问题（数组里出现非对象元素、容器类型写错）——逐条带路径的文案，
	 * 空列表 = 没问题。集中一处、由结构校验的第 0 步调用（用户 2026-12-23 定）。
	 *
	 * <p>
	 * 形状表量自 admin 各处理器里的嵌套 {@code NodeParam} 类（{@code .../workflow/processor/impl/<X>ExecuteProcessor}），
	 * 键名取字段上的 {@code @JsonProperty}（运行时键是 snake_case）。表里只收两类：
	 * <ul>
	 * <li><b>必须是对象</b>：类型是类（不是 {@code Map}/{@code Object} 就是类）的字段——写成数组或标量会让
	 * admin 解析抛异常。{@code API.body} 是 {@code Map}，同样按对象算。</li>
	 * <li><b>每个元素必须是对象</b>：元素类型是类的 {@code List} 字段。{@code Retrieval.knowledge_base_ids}
	 * 是<b>字符串</b>数组（空元素是空串、不是 {@code null}，admin 也不崩），<b>不在本表</b>。</li>
	 * </ul>
	 *
	 * <p>
	 * 只判形状：标量类型写错（如 {@code output_type: 5}）不归这里管（Jackson 会做标量强制，规则类已按"缺失"
	 * 处理）；缺失的键也不是形状问题（那是规则类的事）。类型不在表里（未知类型）时不做形状检查。
	 * @param node 内部形状的节点
	 * @return 逐条问题文案，按表里的固定键序
	 */
	static List<String> shapeProblems(Map<String, Object> node) {
		List<String> problems = new ArrayList<>();
		String nodeType = typeOf(node);
		Map<String, Object> nodeParam = mapOf(mapOf(node.get("data")).get("node_param"));
		if (nodeParam.isEmpty()) {
			return problems;
		}
		for (String key : OBJECT_KEYS.getOrDefault(nodeType, List.of())) {
			Object value = nodeParam.get(key);
			if (value != null && !(value instanceof Map)) {
				problems.add("node_param." + key + ": expected an object, found " + describe(value));
			}
		}
		for (String key : OBJECT_ARRAY_KEYS.getOrDefault(nodeType, List.of())) {
			Object value = nodeParam.get(key);
			if (!(value instanceof List<?> list)) {
				continue;
			}
			for (int i = 0; i < list.size(); i++) {
				Object item = list.get(i);
				// null 也是形状问题：admin 解析得过去、随后空指针（计划 3 边界第 12 条）
				if (!(item instanceof Map)) {
					problems.add("node_param." + key + "[" + i + "]: expected an object, found " + describe(item));
				}
			}
		}
		return problems;
	}

	/** 形状文案里"实际拿到了什么"的短名。 */
	private static String describe(Object value) {
		if (value == null) {
			return "null";
		}
		return value.getClass().getSimpleName();
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> mapOf(Object value) {
		return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
	}

	/** {@code NodeParam} 里类型是类的字段：值必须是对象（JSON 对象）。 */
	private static final Map<String, List<String>> OBJECT_KEYS = Map.of(
			"API", List.of("authorization", "timeout", "retry_config", "try_catch_config", "body"),
			"LLM", List.of("model_config", "retry_config", "try_catch_config", "short_memory"),
			"Classifier", List.of("model_config", "short_memory"), "ParameterExtractor",
			List.of("model_config", "short_memory"), "Retrieval", List.of("short_memory"), "AppComponent",
			List.of("short_memory"), "Iterator", List.of("block"), "Parallel", List.of("block"));

	/** {@code NodeParam} 里元素类型是类的 {@code List} 字段：每个元素必须是对象。 */
	private static final Map<String, List<String>> OBJECT_ARRAY_KEYS = Map.of("API", List.of("headers", "params"),
			"End", List.of("json_params"), "Judge", List.of("branches"), "Classifier", List.of("conditions"),
			"ParameterExtractor", List.of("extract_params"), "Script", List.of("script_params"), "Iterator",
			List.of("variable_parameters", "terminations"), "VariableAssign", List.of("inputs"), "VariableHandle",
			List.of("json_params", "groups"));

	/**
	 * 内部形状 → admin 的最终形状（进 {@code application_version.config} 的那份）。
	 *
	 * <p>
	 * 顶层节点 = 没有 {@code parentId} 的节点，按出现顺序输出；键序 {@code id, name, type, desc(仅非空), config,
	 * position, width(有则写), height(有则写)}，其中 {@code config = {input_params, output_params, node_param}}。
	 * 容器（{@link AdminNodeTypes#container()}）把子节点收进 {@code node_param.block.nodes}（每个子节点末尾多一个
	 * {@code parent_id}），把两端都在该容器内的边收进 {@code node_param.block.edges}。边键序
	 * {@code id, source, target, source_handle, target_handle}；{@code global_config} 原样输出。
	 * @param graph 内部形状的图
	 * @return admin 最终形状；入参 {@code null} 时返回 {@code null}
	 */
	static Map<String, Object> serialize(Map<String, Object> graph) {
		if (graph == null) {
			return null;
		}
		List<Map<String, Object>> nodes = listOfMaps(graph.get("nodes"));
		List<Map<String, Object>> edges = listOfMaps(graph.get("edges"));

		Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
		for (Map<String, Object> node : nodes) {
			if (node.get("id") instanceof String id && !id.isEmpty()) {
				byId.put(id, node);
			}
		}
		// 每个容器收自己的子节点与内部边
		Map<String, List<Map<String, Object>>> childrenOf = new LinkedHashMap<>();
		for (Map<String, Object> node : nodes) {
			if (node.get("parentId") instanceof String parent && !parent.isEmpty()
					&& AdminNodeTypes.fromCode(typeOf(byId.get(parent))).map(AdminNodeTypes::container).orElse(false)) {
				childrenOf.computeIfAbsent(parent, key -> new ArrayList<>()).add(node);
			}
		}
		Map<String, List<Map<String, Object>>> innerEdgesOf = new LinkedHashMap<>();
		for (Map<String, Object> edge : edges) {
			Object source = edge.get("source");
			Object target = edge.get("target");
			if (!(source instanceof String sourceId) || !(target instanceof String targetId)) {
				continue;
			}
			String sourceParent = parentIdOf(byId.get(sourceId));
			String targetParent = parentIdOf(byId.get(targetId));
			if (!sourceParent.isEmpty() && sourceParent.equals(targetParent)) {
				innerEdgesOf.computeIfAbsent(sourceParent, key -> new ArrayList<>()).add(edge);
			}
		}

		List<Map<String, Object>> outNodes = new ArrayList<>();
		List<Map<String, Object>> outEdges = new ArrayList<>();
		for (Map<String, Object> node : nodes) {
			if (!parentIdOf(node).isEmpty()) {
				continue; // 子节点收在容器的 block 里
			}
			boolean container = AdminNodeTypes.fromCode(typeOf(node)).map(AdminNodeTypes::container).orElse(false);
			Map<String, Object> out = node(node, null);
			if (container) {
				Map<String, Object> nodeParam = mapOf(dataOf(node).get("node_param"));
				Map<String, Object> block = new LinkedHashMap<>();
				List<Map<String, Object>> blockNodes = new ArrayList<>();
				String containerId = stringOrEmpty(node.get("id"));
				for (Map<String, Object> child : childrenOf.getOrDefault(containerId, List.of())) {
					blockNodes.add(node(child, containerId));
				}
				block.put("nodes", blockNodes);
				block.put("edges", edges(innerEdgesOf.getOrDefault(stringOrEmpty(node.get("id")), List.of())));
				Map<String, Object> newParam = new LinkedHashMap<>(nodeParam);
				newParam.put("block", block);
				((Map<String, Object>) out.get("config")).put("node_param", newParam);
			}
			outNodes.add(out);
		}
		for (Map<String, Object> edge : edges) {
			Object source = edge.get("source");
			Object target = edge.get("target");
			if (!(source instanceof String sourceId) || !(target instanceof String targetId)) {
				continue;
			}
			// 顶层边 = 两端都不是容器子节点
			if (!parentIdOf(byId.get(sourceId)).isEmpty() || !parentIdOf(byId.get(targetId)).isEmpty()) {
				continue;
			}
			outEdges.add(edge(edge));
		}

		Map<String, Object> out = new LinkedHashMap<>();
		out.put("nodes", outNodes);
		out.put("edges", outEdges);
		out.put("global_config", graph.get("global_config"));
		return out;
	}

	/**
	 * 内部节点 → admin 最终形状的节点。键序<b>量自数据库里的样例</b>：
	 * {@code id, name[, parent_id][, desc(仅非空)], config, position[, width][, height], type}。
	 * 13 份完整样例的节点全部吻合（42 例 {@code …type}、2 例多一个 {@code height}、7 个容器子节点带
	 * {@code parent_id}）；{@code desc} 在实测的节点里一个都没有（样例缺这个键，写了空值时不输出）。
	 * 另 6 个节点（来自 10012/10022/10023 三个非完整样例）把 {@code type} 写在 {@code position} 之前——
	 * 那是历史遗留形状，生成器不产出，黄金测试也只覆盖完整样例。
	 */
	private static Map<String, Object> node(Map<String, Object> node, String parentId) {
		Map<String, Object> data = dataOf(node);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("id", node.get("id"));
		out.put("name", data.get("title"));
		if (parentId != null && !parentId.isEmpty()) {
			out.put("parent_id", parentId);
		}
		Object desc = data.get("desc");
		if (desc instanceof String text && !text.isEmpty()) {
			out.put("desc", text);
		}
		Map<String, Object> config = new LinkedHashMap<>();
		config.put("input_params", data.get("input_params"));
		config.put("output_params", data.get("output_params"));
		config.put("node_param", data.get("node_param"));
		out.put("config", config);
		out.put("position", node.get("position"));
		if (node.containsKey("width")) {
			out.put("width", node.get("width"));
		}
		if (node.containsKey("height")) {
			out.put("height", node.get("height"));
		}
		out.put("type", data.get("type"));
		return out;
	}

	/** 内部边 → admin 最终形状的边（键序固定，handle 换成下划线键名）。 */
	private static Map<String, Object> edge(Map<String, Object> edge) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("id", edge.get("id"));
		out.put("source", edge.get("source"));
		out.put("target", edge.get("target"));
		out.put("source_handle", edge.get("sourceHandle"));
		out.put("target_handle", edge.get("targetHandle"));
		return out;
	}

	private static List<Map<String, Object>> edges(List<Map<String, Object>> edges) {
		List<Map<String, Object>> out = new ArrayList<>(edges.size());
		for (Map<String, Object> edge : edges) {
			out.add(edge(edge));
		}
		return out;
	}

	private static String parentIdOf(Map<String, Object> node) {
		if (node == null) {
			return "";
		}
		Object parent = node.get("parentId");
		return parent instanceof String text && !text.isEmpty() ? text : "";
	}

	private static String stringOrEmpty(Object value) {
		return value instanceof String text ? text : "";
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> listOfMaps(Object value) {
		List<Map<String, Object>> out = new ArrayList<>();
		if (value instanceof List<?> list) {
			for (Object item : list) {
				if (item instanceof Map<?, ?> map) {
					out.add((Map<String, Object>) map);
				}
			}
		}
		return out;
	}

	/**
	 * 合成一个容器标记节点：{@code {type: "custom", parentId, position, width, data: {...}}}。
	 *
	 * <p>
	 * 起始标记固定在 {@code (50, 152)}；结束标记在 {@code (375 + 430 × n, 152)}，{@code n} 是容器的真实子节点数
	 * （结束标记排在所有子节点之后）。<b>不写 {@code id}</b>——由调用方经 {@code markerNodeId} 补上。
	 * @param containerId 容器节点的 id
	 * @param markerType 标记类型码
	 * @param realChildCount 容器的真实子节点数
	 * @return 新建的标记节点
	 * @see docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md §9.5
	 */
	static Map<String, Object> newMarkerNode(String containerId, String markerType, int realChildCount) {
		Map<String, Object> node = new LinkedHashMap<>();
		node.put("type", "custom");
		node.put("parentId", containerId);
		boolean start = isStartMarker(markerType);
		node.put("position", position(start ? START_X : SLOT_X_BASE + SLOT_STEP * realChildCount, SLOT_Y));
		node.put("width", MARKER_WIDTH);
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("type", markerType);
		data.put("title", "");
		data.put("desc", "");
		data.put("selected", false);
		data.put("input_params", new ArrayList<>());
		data.put("output_params", new ArrayList<>());
		data.put("node_param", new LinkedHashMap<>());
		node.put("data", data);
		return node;
	}

	/**
	 * 给容器子节点盖章：<b>覆盖</b> {@code parentId} 与槽位 {@code position = (375 + 430 × childIndex, 152)}。
	 *
	 * <p>
	 * 是"盖章"不是"补缺"：子节点的位置由生成器决定（设计稿 §9.5 的"第 i 个子节点"槽位），
	 * 所以已有的位置会被覆盖——与 {@link #fillNodeDefaults} 的"已有的值一律不动"相反。
	 * @param child 子节点
	 * @param parentId 容器节点的 id
	 * @param parentType 容器类型码（保留参数，便于日后按容器类型分出不同槽位）
	 * @param childIndex 子节点在容器内的序号（从 0 起）
	 * @see docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md §9.5
	 */
	static void stampContainerChild(Map<String, Object> child, String parentId, String parentType, int childIndex) {
		child.put("parentId", parentId);
		child.put("position", position(SLOT_X_BASE + SLOT_STEP * childIndex, SLOT_Y));
	}

	/**
	 * 补节点上缺失的包装层默认值（<b>原地修改</b>；已有的值一律不动）。
	 *
	 * <p>
	 * 前五项来自 Dify：{@code type} 缺失补 {@code "custom"}；{@code data} 缺失补空映射；
	 * {@code data.title} 缺失补节点 id（id 缺失、为 {@code null} 或空串时补 {@code "Node"}——
	 * Dify 只对"键缺失"补 {@code "Node"}，把空串按缺失处理是 admin 侧的措辞决定）；
	 * {@code data.desc} 补 {@code ""}；{@code data.selected} 补 {@code false}。
	 *
	 * <p>
	 * 其余是 admin 的形状：{@code data.input_params} / {@code output_params} 补空列表、
	 * {@code data.node_param} 补空映射；{@code position} 缺失补 {@code (0, 0)}；{@code width} 缺失时——
	 * 标记节点 200、容器 {@code 375 + 430 × n + 260}（{@code n} = {@code parentId} 指向该容器、
	 * 且类型不是标记的节点数）、其它 320；容器的 {@code height} 缺失补 400。
	 * @param node 内部形状的节点
	 * @param allNodes 整张图的节点列表（容器尺寸靠它数真实子节点）
	 * @see runner.py:3247-3262 _fill_node_defaults
	 * @see docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md §9.5
	 */
	static void fillNodeDefaults(Map<String, Object> node, List<Map<String, Object>> allNodes) {
		node.putIfAbsent("type", "custom");
		node.putIfAbsent("position", position(0, 0));
		node.putIfAbsent("width", defaultWidth(node, allNodes));
		if (nodeType(node).map(AdminNodeTypes::container).orElse(false)) {
			node.putIfAbsent("height", CONTAINER_HEIGHT);
		}
		Map<String, Object> data = dataOf(node);
		if (data == null) {
			// data 缺失补空映射；存在但不是对象时不补内部字段（那是形状关的活）
			node.computeIfAbsent("data", key -> new LinkedHashMap<String, Object>());
			data = dataOf(node);
			if (data == null) {
				return;
			}
		}
		String id = stringOf(node.get("id"));
		data.putIfAbsent("title", id == null || id.isEmpty() ? "Node" : id);
		data.putIfAbsent("desc", "");
		data.putIfAbsent("selected", false);
		data.putIfAbsent("input_params", new ArrayList<>());
		data.putIfAbsent("output_params", new ArrayList<>());
		data.putIfAbsent("node_param", new LinkedHashMap<String, Object>());
	}

	/**
	 * 补边上缺失的默认值（<b>原地修改</b>；已有的值一律不动）。
	 *
	 * <p>
	 * {@code sourceHandle} 缺失补起点 id，{@code targetHandle} 缺失补终点 id——admin 的边就是这样写的
	 * （默认出边 handle 就是起点节点 id，对应 Dify 的 {@code "source"}）。
	 * @param edge 内部形状的边
	 * @see runner.py:3264-3268 _fill_edge_defaults
	 */
	static void fillEdgeDefaults(Map<String, Object> edge) {
		edge.putIfAbsent("sourceHandle", edge.get("source"));
		edge.putIfAbsent("targetHandle", edge.get("target"));
	}

	/** {@code {x, y}} 的坐标映射；两个值都存 {@link Integer}（见类注释）。 */
	private static Map<String, Object> position(int x, int y) {
		Map<String, Object> position = new LinkedHashMap<>();
		position.put("x", x);
		position.put("y", y);
		return position;
	}

	/** 标记类型码是否某个容器类型的起始标记（结束标记与起始标记同型不同名）。 */
	private static boolean isStartMarker(String markerType) {
		if (markerType == null) {
			return false;
		}
		for (AdminNodeTypes type : AdminNodeTypes.values()) {
			if (type.container() && type.startMarker().equals(markerType)) {
				return true;
			}
		}
		return false;
	}

	/** 节点缺省宽度：标记节点 200、容器按真实子节点数算、其它 320。 */
	private static int defaultWidth(Map<String, Object> node, List<Map<String, Object>> allNodes) {
		Optional<AdminNodeTypes> type = nodeType(node);
		if (type.map(AdminNodeTypes::generatorOwnedMarker).orElse(false)) {
			return MARKER_WIDTH;
		}
		if (type.map(AdminNodeTypes::container).orElse(false)) {
			return CONTAINER_WIDTH_BASE + SLOT_STEP * realChildCount(node, allNodes) + CONTAINER_WIDTH_PADDING;
		}
		return NODE_WIDTH;
	}

	/** 容器里"真实"子节点的个数：{@code parentId} 指向它、且自己不是生成器拥有的标记。 */
	private static int realChildCount(Map<String, Object> container, List<Map<String, Object>> allNodes) {
		String id = stringOf(container.get("id"));
		if (allNodes == null || id == null || id.isEmpty()) {
			return 0;
		}
		int count = 0;
		for (Map<String, Object> node : allNodes) {
			if (node == null || !id.equals(stringOf(node.get("parentId")))) {
				continue;
			}
			if (nodeType(node).map(AdminNodeTypes::generatorOwnedMarker).orElse(false)) {
				continue;
			}
			count++;
		}
		return count;
	}

	private static Optional<AdminNodeTypes> nodeType(Map<String, Object> node) {
		return AdminNodeTypes.fromCode(typeOf(node));
	}

	@SuppressWarnings("unchecked")
	private static String typeOf(Map<String, Object> node) {
		Map<String, Object> data = dataOf(node);
		return data == null ? null : stringOf(data.get("type"));
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> dataOf(Map<String, Object> node) {
		return node.get("data") instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
	}

	private static String stringOf(Object value) {
		return value instanceof String text ? text : null;
	}

}
