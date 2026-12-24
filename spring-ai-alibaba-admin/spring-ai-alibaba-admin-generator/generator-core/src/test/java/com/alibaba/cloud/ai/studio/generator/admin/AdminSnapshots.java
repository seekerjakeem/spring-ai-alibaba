package com.alibaba.cloud.ai.studio.generator.admin;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 把本地 admin 数据库导出的真实样例（{@code docs/admin-db-snapshot/application_version/<id>.json}）
 * 读成流水线内部形状的测试辅助。
 *
 * <p>
 * 样例是 admin 的最终形状：顶层 {@code {nodes, edges, global_config}}（没有 {@code graph} 外层），
 * 节点是 {@code {id, name, type, position, width, height?, config:{input_params, output_params, node_param}}}，
 * 容器子节点多一个 {@code parent_id}，边用下划线键名 {@code source_handle} / {@code target_handle}。
 *
 * <p>
 * 本类按计划 3·任务 1 的约定做下列转换：
 * <ul>
 * <li>输出 {@code {"nodes": [...], "edges": [...]}}，节点 {@code type} 统一为 {@code "custom"}，
 * {@code data = {type: 样例 type, title: 样例 name, desc: "", selected: false, input_params, output_params, node_param}}；</li>
 * <li>{@code parent_id} → {@code parentId}（没有就不放这个键）；样例有的 {@code width} / {@code height} 照搬；</li>
 * <li>容器把 {@code node_param.block.nodes} 平铺进 {@code nodes}（子节点带 {@code parentId} = 容器 id），
 * {@code block.edges} 平铺进 {@code edges}，平铺后从容器自己的 {@code node_param} 里删掉 {@code block}；</li>
 * <li>边输出 {@code {id?, source, sourceHandle: source_handle, target, targetHandle: target_handle}}——
 * {@code sourceHandle} / {@code targetHandle} 这两个驼峰键必须存在，后面的规则类靠它们读分支 handle。</li>
 * </ul>
 *
 * <p>
 * 测试只通过本类读样例，不在各测试里各写一套转换（计划 3 的 Global Constraints）。
 */
final class AdminSnapshots {

	/**
	 * 13 份完整、手工绘制且能在 admin 里运行的样例（LLM、Script、Retrieval、Judge、Classifier、Iterator、
	 * Parallel、VariableHandle、VariableAssign、ParameterExtractor、MCP、API、Plugin 各一）。
	 */
	static final List<Long> COMPLETE = List.of(10020L, 10005L, 10026L, 10018L, 10024L, 10021L, 10025L, 10014L, 10016L,
			10027L, 10007L, 10015L, 10011L);

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
	};

	private static final TypeReference<List<Map<String, Object>>> LIST_TYPE = new TypeReference<>() {
	};

	private AdminSnapshots() {
	}

	/**
	 * 读样例 {@code <id>.json} 并转成内部形状 {@code {"nodes": [...], "edges": [...]}}。
	 * @param versionId 样例版本号（文件名去掉 {@code .json}）
	 * @return 内部形状的图
	 */
	static Map<String, Object> load(long versionId) {
		Map<String, Object> raw = read(snapshotPath(versionId));
		List<Map<String, Object>> nodes = new ArrayList<>();
		List<Map<String, Object>> edges = new ArrayList<>();
		List<Map<String, Object>> containers = new ArrayList<>();
		List<Map<String, Object>> blockEdges = new ArrayList<>();

		for (Map<String, Object> rawTop : listOf(raw.get("nodes"))) {
			nodes.add(pipelineNode(rawTop));
			Map<String, Object> block = containerBlock(rawTop);
			if (block != null) {
				containers.add(rawTop);
				for (Map<String, Object> rawChild : listOf(block.get("nodes"))) {
					nodes.add(pipelineNode(rawChild));
				}
				for (Map<String, Object> rawEdge : listOf(block.get("edges"))) {
					blockEdges.add(pipelineEdge(rawEdge));
				}
			}
		}
		// 平铺之后，容器的 node_param 里不能再有 block（内部形状里容器子节点是平铺的）
		for (Map<String, Object> container : containers) {
			nodeParamOf(container).remove("block");
		}
		for (Map<String, Object> rawEdge : listOf(raw.get("edges"))) {
			edges.add(pipelineEdge(rawEdge));
		}
		edges.addAll(blockEdges);

		Map<String, Object> graph = new LinkedHashMap<>();
		graph.put("nodes", nodes);
		graph.put("edges", edges);
		return graph;
	}

	/**
	 * 读样例并转成<b>完整的</b>内部形状（{@code {nodes, edges, global_config}}）。
	 *
	 * <p>
	 * 与 {@link #load(long)} 的区别只有一处：{@code load} 不带 {@code global_config}（计划 3 的测试只需要节点与边），
	 * 而后处理与序列化的黄金测试要拿 {@code global_config} 做深比较（计划 4a·任务 8）。
	 * @param versionId 样例版本号
	 * @return 内部形状的图
	 */
	static Map<String, Object> loadGraph(long versionId) {
		Map<String, Object> graph = new LinkedHashMap<>(load(versionId));
		graph.put("global_config", read(snapshotPath(versionId)).get("global_config"));
		return graph;
	}

	/** 样例文件的原样内容（admin 的最终形状），供黄金测试逐字段比对。 */
	static Map<String, Object> raw(long versionId) {
		return read(snapshotPath(versionId));
	}

	/** 取图的节点列表（内部形状）。 */
	@SuppressWarnings("unchecked")
	static List<Map<String, Object>> nodes(Map<String, Object> graph) {
		return (List<Map<String, Object>>) graph.get("nodes");
	}

	/** 取图的边列表（内部形状）。 */
	@SuppressWarnings("unchecked")
	static List<Map<String, Object>> edges(Map<String, Object> graph) {
		return (List<Map<String, Object>>) graph.get("edges");
	}

	/**
	 * 按 id 取节点；找不到抛 {@link IllegalArgumentException}。
	 * @param graph 内部形状的图
	 * @param nodeId 节点 id
	 * @return 该节点
	 */
	static Map<String, Object> node(Map<String, Object> graph, String nodeId) {
		for (Map<String, Object> node : nodes(graph)) {
			if (nodeId.equals(node.get("id"))) {
				return node;
			}
		}
		throw new IllegalArgumentException("node not found in graph: " + nodeId);
	}

	/**
	 * 按样例版本号与节点 id 取节点；找不到抛 {@link IllegalArgumentException}。
	 * @param versionId 样例版本号
	 * @param nodeId 节点 id
	 * @return 该节点
	 */
	static Map<String, Object> node(long versionId, String nodeId) {
		return node(load(versionId), nodeId);
	}

	/** 经 Jackson 往返的深拷贝（测试改节点前先复制，避免污染同一次加载出来的图）。 */
	static <T> T deepCopy(Object value) {
		try {
			return MAPPER.readValue(MAPPER.writeValueAsBytes(value), new TypeReference<T>() {
			});
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static Map<String, Object> pipelineNode(Map<String, Object> raw) {
		Map<String, Object> node = new LinkedHashMap<>();
		node.put("id", raw.get("id"));
		node.put("type", "custom");
		node.put("position", raw.get("position"));
		if (raw.containsKey("parent_id")) {
			node.put("parentId", raw.get("parent_id"));
		}
		if (raw.containsKey("width")) {
			node.put("width", raw.get("width"));
		}
		if (raw.containsKey("height")) {
			node.put("height", raw.get("height"));
		}

		Map<String, Object> config = mapOf(raw.get("config"));
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("type", raw.get("type"));
		data.put("title", raw.get("name"));
		data.put("desc", "");
		data.put("selected", false);
		data.put("input_params", config.get("input_params"));
		data.put("output_params", config.get("output_params"));
		// 注意：node_param 用的是样例里的同一个实例，容器删 block 时这里会一起生效
		data.put("node_param", config.get("node_param"));
		node.put("data", data);
		return node;
	}

	// 样例的边用下划线键名，内部形状必须转成 sourceHandle / targetHandle
	private static Map<String, Object> pipelineEdge(Map<String, Object> raw) {
		Map<String, Object> edge = new LinkedHashMap<>();
		if (raw.containsKey("id")) {
			edge.put("id", raw.get("id"));
		}
		edge.put("source", raw.get("source"));
		edge.put("sourceHandle", raw.get("source_handle"));
		edge.put("target", raw.get("target"));
		edge.put("targetHandle", raw.get("target_handle"));
		return edge;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> containerBlock(Map<String, Object> rawNode) {
		Object block = nodeParamOf(rawNode).get("block");
		return block instanceof Map<?, ?> ? (Map<String, Object>) block : null;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> nodeParamOf(Map<String, Object> rawNode) {
		return (Map<String, Object>) mapOf(rawNode.get("config")).get("node_param");
	}

	private static List<Map<String, Object>> listOf(Object value) {
		try {
			return MAPPER.convertValue(value, LIST_TYPE);
		}
		catch (IllegalArgumentException e) {
			throw new IllegalStateException("expected a JSON array, got: " + value, e);
		}
	}

	private static Map<String, Object> mapOf(Object value) {
		if (value instanceof Map<?, ?> map) {
			Map<String, Object> copy = new LinkedHashMap<>();
			for (Map.Entry<?, ?> entry : map.entrySet()) {
				copy.put(String.valueOf(entry.getKey()), entry.getValue());
			}
			return copy;
		}
		throw new IllegalStateException("expected a JSON object, got: " + value);
	}

	private static Map<String, Object> read(Path path) {
		try {
			return MAPPER.readValue(Files.readString(path, StandardCharsets.UTF_8), MAP_TYPE);
		}
		catch (IOException e) {
			throw new UncheckedIOException("failed to read snapshot: " + path, e);
		}
	}

	private static Path snapshotPath(long versionId) {
		String relative = "docs/admin-db-snapshot/application_version/" + versionId + ".json";
		// surefire 的工作目录是模块目录（generator-core），样例在其上一级的 docs/ 下；
		// 依次尝试「工作目录本身」「工作目录上一级」，都找不到时再从类路径位置往上找模块根
		for (Path candidate : List.of(Paths.get(relative), Paths.get("../" + relative))) {
			if (Files.isRegularFile(candidate)) {
				return candidate.toAbsolutePath();
			}
		}
		Path moduleRoot = moduleRoot();
		return moduleRoot.getParent().resolve(relative).toAbsolutePath();
	}

	// 类路径位置往上找模块根，以免依赖具体的工作目录（与 GeneratorLayeringTest 同一套办法）
	private static Path moduleRoot() {
		Path path = Paths.get(AdminSnapshots.class.getProtectionDomain().getCodeSource().getLocation().getPath())
				.toAbsolutePath();
		while (path != null && !Files.isDirectory(path.resolve("src/main/java"))) {
			path = path.getParent();
		}
		if (path == null) {
			throw new IllegalStateException("module root with src/main/java not found above the test classes");
		}
		return path;
	}

}
