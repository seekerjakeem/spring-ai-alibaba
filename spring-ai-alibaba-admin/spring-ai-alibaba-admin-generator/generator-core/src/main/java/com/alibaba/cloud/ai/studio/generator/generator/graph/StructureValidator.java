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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.alibaba.cloud.ai.studio.generator.generator.ErrorCode;
import com.alibaba.cloud.ai.studio.generator.generator.GenerateError;
import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;

/**
 * 失败关闭的结构校验：把一张内部形状的图里"用户必须知道"的结构问题全部报出来，一条都不猜
 * （Dify {@code _validate_structure} 3275-3415 及其四个收集器的逐语句移植）。
 *
 * <p>
 * 顺序即断言顺序（与 Dify 一致）：第 0 步形状关 → 无节点 → 重复 id → start 数量 → 终止节点数量 →
 * 边端点 → 环 → 悬空 id 引用 → 容器拓扑 → 工具目录（接了才查）→ 分支 handle → 未解析引用 →
 * 引擎自己的附加检查（{@link WorkflowEngine#extraStructuralChecks}）。
 *
 * <p>
 * 对源的替换（行号按 Python {@code ast} 的 def → end_lineno）：
 * <ul>
 * <li>{@code mode}（Dify 传 {@code WorkflowGenerationMode}）接口不管：终止类型与"恒定可解析的命名空间"都由
 * 引擎回答（{@code workflowTerminalType()}、{@code alwaysResolved(nodeId)}）。</li>
 * <li>节点类型名、引用写法、分支键、容器短语都是引擎事实，经 {@link WorkflowEngine} 取（本类不认识任何写法）。</li>
 * <li>Dify 的 {@code native_api_ids}（:3627-3629，原生 API 工具的引用另有权威来源）在本接口里<b>不可表达</b>
 * ——{@code is_native_api_tool} 不是引擎事实的一部分；admin 侧也没有原生 API 工具概念。差异记录在此。</li>
 * <li>Dify 的 {@code INVALID_HTTP_BODY} 与原生 HTTP 条件检查（:3396-3413 两段）不移植（设计稿 §9.6）。</li>
 * <li>错误文案里的 Python {@code repr} 用 {@link PyRepr}（字符串 {@code repr}、列表 {@code reprList}）。</li>
 * </ul>
 *
 * @see docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md §9.7
 */
public final class StructureValidator {

	private StructureValidator() {
	}

	/**
	 * 校验一张内部形状的图。
	 * @param graph 内部形状的图（{@code {nodes, edges, global_config}}）
	 * @param engine 引擎事实
	 * @param ctx 目录类事实；{@code null} = 不做目录类检查（工具、知识库、模型）
	 * @return 错误列表，顺序稳定（同一张图每次相同）
	 */
	public static List<GenerateError> validate(Map<String, Object> graph, WorkflowEngine engine,
			ValidationContext ctx) {
		Objects.requireNonNull(engine, "engine");
		List<GenerateError> errors = new ArrayList<>();
		List<Map<String, Object>> nodes = listOfMaps(graph == null ? null : graph.get("nodes"));
		List<Map<String, Object>> edges = listOfMaps(graph == null ? null : graph.get("edges"));

		// 第 0 步：形状关（用户 12-23 定：放进结构校验、集中一处）。有形状问题的节点不再跑发布校验镜像
		// （先修形状，避免同一节点报两套错）。
		Set<String> shapeBad = new LinkedHashSet<>();
		for (Map<String, Object> node : nodes) {
			List<String> problems = engine.shapeProblems(node);
			if (problems == null || problems.isEmpty()) {
				continue;
			}
			String nodeId = stringOrEmpty(node.get("id"));
			if (!nodeId.isEmpty()) {
				shapeBad.add(nodeId);
			}
			errors.add(GenerateError.of(ErrorCode.INVALID_SCHEMA, String.join("\n", problems), nodeId));
		}

		if (nodes.isEmpty()) {
			errors.add(GenerateError.of(ErrorCode.INVALID_SCHEMA, "Generated graph has no nodes"));
			return errors;
		}

		// 重复 id 让所有交叉引用有歧义（:3299-3314）。
		Map<String, Integer> idCounts = new LinkedHashMap<>();
		for (Map<String, Object> node : nodes) {
			String nodeId = stringOrEmpty(node.get("id"));
			if (!nodeId.isEmpty()) {
				idCounts.merge(nodeId, 1, Integer::sum);
			}
		}
		for (Map.Entry<String, Integer> entry : idCounts.entrySet()) {
			if (entry.getValue() > 1) {
				errors.add(GenerateError.of(ErrorCode.DUPLICATE_NODE_ID,
						"Duplicate node id " + PyRepr.repr(entry.getKey()) + " (" + entry.getValue()
								+ " nodes share it)",
						entry.getKey()));
			}
		}

		List<String> types = new ArrayList<>();
		for (Map<String, Object> node : nodes) {
			types.add(typeOf(node));
		}
		int starts = 0;
		for (String type : types) {
			if (type.equals(engine.startNodeType())) {
				starts++;
			}
		}
		if (starts != 1) {
			errors.add(GenerateError.of(ErrorCode.MISSING_START,
					"Workflow must have exactly one '" + engine.startNodeType() + "' node (found " + starts + ")"));
		}

		String terminalType = engine.workflowTerminalType();
		int terminals = 0;
		for (String type : types) {
			if (type.equals(terminalType)) {
				terminals++;
			}
		}
		if (terminals < 1) {
			errors.add(GenerateError.of(ErrorCode.MISSING_TERMINAL,
					"Workflow must end with at least one '" + terminalType + "' node"));
		}

		// 边的端点必须是真实节点（:3346-3353）。
		Set<String> knownIds = new LinkedHashSet<>();
		for (Map<String, Object> node : nodes) {
			String nodeId = stringOrEmpty(node.get("id"));
			if (!nodeId.isEmpty()) {
				knownIds.add(nodeId);
			}
		}
		for (Map<String, Object> edge : edges) {
			Object source = edge.get("source");
			Object target = edge.get("target");
			if (!knownIds.contains(source)) {
				errors.add(GenerateError.of(ErrorCode.DANGLING_EDGE,
						"Edge source node not found: " + PyRepr.repr(source)));
			}
			if (!knownIds.contains(target)) {
				errors.add(GenerateError.of(ErrorCode.DANGLING_EDGE,
						"Edge target node not found: " + PyRepr.repr(target)));
			}
		}

		errors.addAll(edgeCycleErrors(edges, knownIds));
		errors.addAll(danglingIdRefs(nodes, knownIds, engine));
		errors.addAll(containerErrors(nodes, engine));

		if (ctx != null && ctx.installedTools() != null) {
			for (Map<String, Object> node : nodes) {
				List<String> problems = engine.toolIdentityProblems(node, ctx.installedTools());
				if (problems == null || problems.isEmpty()) {
					continue;
				}
				for (String problem : problems) {
					errors.add(GenerateError.of(ErrorCode.UNKNOWN_TOOL, problem, stringOrEmpty(node.get("id"))));
				}
			}
		}

		// 分支 handle：后处理已经把能无歧义归位的都归位了；剩下的会挂在一条不存在的臂上（:3380-3391）。
		for (Map<String, Object> bad : BranchHandleRepair.undeclared(nodes, edges, engine)) {
			errors.add(GenerateError.of(ErrorCode.INVALID_BRANCH_HANDLE,
					"Edge " + bad.get("node_id") + " -> " + bad.get("target") + " uses handle "
							+ PyRepr.repr(bad.get("handle")) + ", which the branch node does not declare; it declares "
							+ PyRepr.reprList(asList(bad.get("declared"))),
					stringOrEmpty(bad.get("node_id"))));
		}

		errors.addAll(unresolvedRefs(nodes, graph, engine));

		List<GenerateError> extra = engine.extraStructuralChecks(graph, ctx);
		if (extra != null) {
			errors.addAll(extra);
		}
		return errors;
	}

	/**
	 * 有向环检查（Kahn）：自环按节点逐条报，长环只报一条、点名所有剥不到的节点
	 * （环成员及它们下游的一切）。端点不存在的边在这里忽略——悬空边已经报过。
	 * @see runner.py:3417-3463 _collect_edge_cycle_errors
	 */
	static List<GenerateError> edgeCycleErrors(List<Map<String, Object>> edges, Set<String> knownIds) {
		List<GenerateError> out = new ArrayList<>();
		Map<String, List<String>> succs = new LinkedHashMap<>();
		Map<String, Integer> indegree = new LinkedHashMap<>();
		for (String nodeId : knownIds) {
			succs.put(nodeId, new ArrayList<>());
			indegree.put(nodeId, 0);
		}
		for (Map<String, Object> edge : edges) {
			Object sourceRaw = edge.get("source");
			Object targetRaw = edge.get("target");
			if (!knownIds.contains(sourceRaw) || !knownIds.contains(targetRaw)) {
				continue;
			}
			String source = (String) sourceRaw;
			String target = (String) targetRaw;
			if (source.equals(target)) {
				out.add(GenerateError.of(ErrorCode.GRAPH_CYCLE,
						"Node " + PyRepr.repr(source) + " has an edge pointing at itself", source));
				continue;
			}
			succs.get(source).add(target);
			indegree.merge(target, 1, Integer::sum);
		}

		List<String> queue = new ArrayList<>();
		for (Map.Entry<String, Integer> entry : indegree.entrySet()) {
			if (entry.getValue() == 0) {
				queue.add(entry.getKey());
			}
		}
		int visited = 0;
		while (!queue.isEmpty()) {
			String current = queue.remove(queue.size() - 1);
			visited++;
			for (String next : succs.get(current)) {
				int rest = indegree.merge(next, -1, Integer::sum);
				if (rest == 0) {
					queue.add(next);
				}
			}
		}
		if (visited < knownIds.size()) {
			List<String> trapped = new ArrayList<>();
			for (Map.Entry<String, Integer> entry : indegree.entrySet()) {
				if (entry.getValue() > 0) {
					trapped.add(entry.getKey());
				}
			}
			trapped.sort(null);
			out.add(GenerateError.of(ErrorCode.GRAPH_CYCLE,
					"Workflow graph contains a cycle; affected nodes: " + String.join(", ", trapped)));
		}
		return out;
	}

	/**
	 * {@code parentId} / 数据里那几个 id 字段指向不存在的节点。包装层与 {@code data} 里都查——Dify 的 schema
	 * 把 {@code parentId} 放在包装层（ReactFlow 约定），LLM 偶尔会写进 {@code data}，两处都是真信号。
	 * @see runner.py:3465-3500 _collect_dangling_id_refs
	 */
	static List<GenerateError> danglingIdRefs(List<Map<String, Object>> nodes, Set<String> knownIds,
			WorkflowEngine engine) {
		List<GenerateError> out = new ArrayList<>();
		for (Map<String, Object> node : nodes) {
			String nodeId = stringOrEmpty(node.get("id"));
			Map<String, Object> data = mapOf(node.get("data"));
			for (String field : engine.dataIdFields()) {
				Object ref = data.get(field);
				if (ref instanceof String text && !text.isEmpty() && !knownIds.contains(text)) {
					out.add(GenerateError.of(ErrorCode.UNKNOWN_NODE_REFERENCE,
							"Node " + PyRepr.repr(nodeId) + " field " + PyRepr.repr(field)
									+ " references unknown node: " + PyRepr.repr(text),
							nodeId));
				}
			}
			Object wrapperParent = node.get("parentId");
			if (wrapperParent instanceof String text && !text.isEmpty() && !knownIds.contains(text)) {
				out.add(GenerateError.of(ErrorCode.UNKNOWN_NODE_REFERENCE,
						"Node " + PyRepr.repr(nodeId) + " parentId references unknown node: " + PyRepr.repr(text),
						nodeId));
			}
		}
		return out;
	}

	/**
	 * 容器拓扑：每个容器至少有一个可执行的子节点（认值的子节点不算）；带 {@code parentId} 的非容器节点必须
	 * 指向真实容器；{@code parentId} 链不许成环。
	 * @see runner.py:3502-3572 _collect_container_errors
	 */
	static List<GenerateError> containerErrors(List<Map<String, Object>> nodes, WorkflowEngine engine) {
		List<GenerateError> out = new ArrayList<>();
		Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
		for (Map<String, Object> node : nodes) {
			String nodeId = stringOrEmpty(node.get("id"));
			if (!nodeId.isEmpty()) {
				byId.put(nodeId, node);
			}
		}
		Set<String> containerIds = new LinkedHashSet<>();
		for (Map<String, Object> node : nodes) {
			if (engine.containerTypes().contains(typeOf(node))) {
				String nodeId = stringOrEmpty(node.get("id"));
				if (!nodeId.isEmpty()) {
					containerIds.add(nodeId);
				}
			}
		}
		Map<String, List<String>> childrenByParent = new LinkedHashMap<>();
		for (String containerId : containerIds) {
			childrenByParent.put(containerId, new ArrayList<>());
		}
		Set<String> markerTypes = engine.generatorOwnedMarkerTypes();
		for (Map<String, Object> node : nodes) {
			Object parentRaw = firstNonEmpty(mapOf(node.get("data")).get("parentId"), node.get("parentId"));
			if (!(parentRaw instanceof String parent) || parent.isEmpty()) {
				continue;
			}
			String nodeId = stringOrEmpty(node.get("id"));
			if (containerIds.contains(parent)) {
				if (!markerTypes.contains(typeOf(node))) {
					childrenByParent.computeIfAbsent(parent, key -> new ArrayList<>()).add(nodeId);
				}
			}
			else if (byId.containsKey(parent)) {
				// 父节点存在但不是容器——拓扑错误。
				out.add(GenerateError.of(ErrorCode.INVALID_CONTAINER,
						"Node " + PyRepr.repr(nodeId) + " parentId " + PyRepr.repr(parent) + " is not "
								+ engine.containerKindPhrase() + " node",
						nodeId));
			}
			// 父节点不存在的情况已由悬空 id 引用报过。
		}
		for (String containerId : containerIds) {
			List<String> children = childrenByParent.get(containerId);
			if (children == null || children.isEmpty()) {
				out.add(GenerateError.of(ErrorCode.INVALID_CONTAINER,
						"Container node " + PyRepr.repr(containerId) + " has no child nodes", containerId));
			}
		}
		// parentId 链成环：沿链上溯，撞到链上见过的节点就报。
		for (Map<String, Object> node : nodes) {
			Set<String> seen = new LinkedHashSet<>();
			String currentId = stringOrEmpty(node.get("id"));
			Map<String, Object> current = node;
			int depth = 0;
			while (current != null && depth < 64) {
				Object parentRaw = firstNonEmpty(mapOf(current.get("data")).get("parentId"),
						current.get("parentId"));
				if (!(parentRaw instanceof String parent) || parent.isEmpty()) {
					break;
				}
				if (parent.equals(currentId) || seen.contains(parent)) {
					out.add(GenerateError.of(ErrorCode.INVALID_CONTAINER,
							"Cycle detected in parentId chain at node " + PyRepr.repr(currentId), currentId));
					break;
				}
				seen.add(parent);
				current = byId.get(parent);
				depth++;
			}
		}
		return out;
	}

	/**
	 * 未解析的变量引用：后处理已经补过 start 的输入、修过唯一输出，到这里还留下的就是真的修不了的。
	 * @see runner.py:3612-3660 _collect_unresolved_refs
	 */
	static List<GenerateError> unresolvedRefs(List<Map<String, Object>> nodes, Map<String, Object> graph,
			WorkflowEngine engine) {
		List<GenerateError> out = new ArrayList<>();
		Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
		for (Map<String, Object> node : nodes) {
			String nodeId = stringOrEmpty(node.get("id"));
			if (!nodeId.isEmpty()) {
				byId.put(nodeId, node);
			}
		}
		for (WorkflowEngine.Ref ref : VariableReconciler.orderedRefs(nodes, engine)) {
			String nodeId = ref.nodeId();
			String variable = ref.variable();
			if (engine.alwaysResolved(nodeId)) {
				continue;
			}
			var namespace = engine.namespaceStatus(graph, nodeId, variable);
			if (namespace.isPresent()) {
				if (namespace.get()) {
					continue;
				}
				out.add(GenerateError.of(ErrorCode.UNRESOLVED_REFERENCE,
						"Conversation variable '" + variable
								+ "' is not declared in global_config.variable_config.conversation_params"));
				continue;
			}
			Map<String, Object> target = byId.get(nodeId);
			if (target == null) {
				out.add(GenerateError.of(ErrorCode.UNKNOWN_NODE_REFERENCE,
						"Reference " + engine.referenceDisplay(nodeId, variable) + " points at unknown node "
								+ PyRepr.repr(nodeId),
						nodeId));
				continue;
			}
			if (engine.declaresVariable(target, variable)) {
				continue;
			}
			String detail = "Reference " + engine.referenceDisplay(nodeId, variable) + " not declared on node "
					+ PyRepr.repr(nodeId) + engine.unresolvedReferenceHint(mapOf(target.get("data")));
			out.add(GenerateError.of(ErrorCode.UNRESOLVED_REFERENCE, detail, nodeId));
		}
		return out;
	}

	private static String typeOf(Map<String, Object> node) {
		Object type = mapOf(node.get("data")).get("type");
		return type instanceof String text ? text : "";
	}

	private static Object firstNonEmpty(Object preferred, Object fallback) {
		if (preferred instanceof String text && !text.isEmpty()) {
			return preferred;
		}
		return fallback;
	}

	private static String stringOrEmpty(Object value) {
		return value instanceof String text ? text : "";
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> mapOf(Object value) {
		return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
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

	@SuppressWarnings("unchecked")
	private static List<Object> asList(Object value) {
		return value instanceof List<?> list ? (List<Object>) list : List.of();
	}

}
