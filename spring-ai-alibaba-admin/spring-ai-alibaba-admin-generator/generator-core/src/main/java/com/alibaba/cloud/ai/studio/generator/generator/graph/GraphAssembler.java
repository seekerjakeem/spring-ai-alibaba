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
import java.util.Set;

import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;

/**
 * 图装配：把紧凑的节点配置（builder 的产物）与 Planner 给出的拓扑展开成引擎认得的图。
 *
 * <p>
 * 移植自 Dify {@code _assemble_parallel_graph}（runner.py:1718-1859），只保留"从零生成"的部分。Dify 的签名有五个参数，
 * 其中 {@code existing_by_id} / {@code existing_edges} 是 refine 专用（把上一轮草稿里的节点原样搬过来、保住容器的入口边
 * 靶点）；admin 不做 refine，本方法因此<b>没有</b>这两个参数，也没有 {@code action == "keep"} 分支。相应地，
 * Dify 的三个 refine 用例（test_runner.py:2031、2065、2092）未移植；Dify 的 {@code reasoning_format} 默认值
 * （runner.py:1753-1756，同样挂在 {@code existing is None} 的 refine 上下文里，而且 admin 的 LLM
 * {@code node_param} 没有这个键——见 {@code AdminNodeChecks.NODE_PARAM_KEYS}）也未移植。
 *
 * <p>
 * <b>引擎事实全部经 {@link WorkflowEngine} 注入</b>：共享三键的 {@code data} 由
 * {@link WorkflowEngine#nodeData} 装配、容器词表与标记类型由 {@link WorkflowEngine#containerTypes()} /
 * {@link WorkflowEngine#containerMarkerType} 回答、标记节点由 {@link WorkflowEngine#newMarkerNode} 合成、
 * 容器子节点的归属与槽位由 {@link WorkflowEngine#stampContainerChild} 盖章、包装层默认值由
 * {@link WorkflowEngine#fillNodeDefaults} 补齐。Dify 在装配里内联的容器包装字段
 * （{@code start_node_id}、{@code width: 808}、{@code height: 204}、{@code zIndex: 1}，runner.py:1805-1808）
 * <b>不</b>在这里内联——那是 Dify 的形状常量，admin 的形状归引擎的 {@code newMarkerNode} / {@code fillNodeDefaults}；
 * 上游移植的这条用例不覆盖这几个字段。
 *
 * <p>
 * 与 Dify 的三处 admin 侧差异（计划 Step 1 的 admin 用例钉住了它们）：
 * <ol>
 * <li><b>容器的结束标记</b>：Dify 只造起始标记（runner.py:1803-1828），admin 的容器各有起止两个标记（设计稿 §9.5）。
 * 结束标记与"容器内没有计划出边的真实子节点"之间的边也是 admin 追加的；结束标记类型为 {@code null}（引擎没有这种标记）
 * 时整个结束标记与这些边都不合成。</li>
 * <li><b>合成边的插入位置</b>：Dify 把容器的入口边一律追加在计划边之后（runner.py:1851-1857）；admin 的用例期望
 * 容器的入口边与结束边插在"计划里指向该容器的那条边之后"，本章按用例实现。</li>
 * <li><b>标记节点的 id</b>：Dify 是 {@code f"{node_id}start"}（runner.py:1804）；admin 的结束标记取
 * {@code <容器id>end}、起始标记取 {@code <容器id>start}——与 admin 用例一致，形如 {@code node5start} /
 * {@code node5end}。这两个 id 都不是 admin 的最终形状，随后的 id 消毒会按引擎的
 * {@link WorkflowEngine#markerNodeId} 把它们改成 {@code IteratorStart_<尾>} 一类。</li>
 * </ol>
 *
 * <p>
 * 返回值是新建的 {@code {"nodes": […], "edges": […]}}（不修改入参）。Dify 还带 {@code viewport}——那是 Dify 的视口概念，
 * admin 的内部形状没有。
 *
 * @see runner.py:1718-1859 _assemble_parallel_graph
 * @see docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md §9.5
 */
public final class GraphAssembler {

	/** Dify 从 config 里剥掉的四个共享键（runner.py:1751-1752）：type / title / desc / selected 一律用计划的。 */
	private static final List<String> SHARED_CONFIG_KEYS = List.of("type", "title", "desc", "selected");

	/**
	 * 内部形状的包装层类型：admin 固定为 {@code "custom"}（{@code Graphs.WRAPPER_TYPE}；
	 * {@code AdminNodeShape.fillNodeDefaults} 缺键时补的也是这个字面量），数据类型一律写在 {@code data.type}。
	 * 这不是引擎事实（{@link WorkflowEngine} 没有这条），所以只能写常量。
	 */
	private static final String WRAPPER_TYPE = "custom";

	private GraphAssembler() {
	}

	/**
	 * 展开计划与节点配置。
	 * @param planNodes 计划节点（{@code PlanParsing.planNodes} 的产物）；{@code null} 按空列表处理
	 * @param planEdges 计划边（{@code PlanParsing.planEdges} 的产物）；{@code null} 按空列表处理
	 * @param configsById 节点 id → builder 生成的语义配置（浅拷贝后剥掉共享键）；{@code null} 按空映射处理
	 * @param engine 引擎事实的唯一入口
	 * @return 新建的 {@code {"nodes": […], "edges": […]}}
	 * @see runner.py:1718-1859
	 */
	public static Map<String, Object> assemble(List<Map<String, Object>> planNodes, List<Map<String, Object>> planEdges,
			Map<String, Map<String, Object>> configsById, WorkflowEngine engine) {
		List<Map<String, Object>> plan = planNodes == null ? List.of() : planNodes;
		Set<String> containerTypes = engine.containerTypes();

		// label → id（两端都得 truthy 才进映射）、id → node_type（每个节点都进，runner.py:1735-1738）
		Map<String, String> labelToId = new LinkedHashMap<>();
		Map<String, String> typeById = new LinkedHashMap<>();
		for (Map<String, Object> planned : plan) {
			String label = pyStrOrEmpty(planned.get("label"));
			String id = pyStrOrEmpty(planned.get("id"));
			if (!label.isEmpty() && !id.isEmpty()) {
				labelToId.put(label, id);
			}
			typeById.put(id, pyStrOrEmpty(planned.get("node_type")));
		}

		// —— 一、真实节点与容器簿记 ——
		List<Map<String, Object>> realNodes = new ArrayList<>();
		Map<String, List<String>> childrenByParent = new LinkedHashMap<>();
		List<String> containerIds = new ArrayList<>();
		Map<String, Integer> containerIndex = new LinkedHashMap<>();
		Map<String, Integer> lastChildIndex = new LinkedHashMap<>();
		for (Map<String, Object> planned : plan) {
			String nodeId = pyStrOrEmpty(planned.get("id"));
			String nodeType = pyStrOrEmpty(planned.get("node_type"));
			Map<String, Object> config = new LinkedHashMap<>();
			Map<String, Object> rawConfig = configsById == null ? null : configsById.get(nodeId);
			if (rawConfig != null) {
				config.putAll(rawConfig);
			}
			// config 里的共享四键不算数：type / title / desc 用计划里的，selected 由 nodeData 补默认
			for (String sharedKey : SHARED_CONFIG_KEYS) {
				config.remove(sharedKey);
			}
			String label = pyStrOrEmpty(planned.get("label"));
			Map<String, Object> data = engine.nodeData(nodeType, label.isEmpty() ? nodeId : label,
					pyStrOrEmpty(planned.get("purpose")), config);
			Map<String, Object> node = new LinkedHashMap<>();
			node.put("id", nodeId);
			node.put("data", data);

			// 父容器：计划里写的是 label（也可能直接写 id，runner.py:1773）；只有解析到真容器才盖章
			String parentRef = pyStrOrEmpty(planned.get("parent"));
			if (!parentRef.isEmpty()) {
				String parentId = labelToId.getOrDefault(parentRef, parentRef);
				String parentType = typeById.get(parentId);
				if (typeById.containsKey(parentId) && containerTypes.contains(parentType)) {
					List<String> children = childrenByParent.computeIfAbsent(parentId, key -> new ArrayList<>());
					engine.stampContainerChild(node, parentId, parentType, children.size());
					children.add(nodeId);
					lastChildIndex.put(parentId, realNodes.size());
				}
			}

			realNodes.add(node);
			if (containerTypes.contains(nodeType)) {
				containerIndex.put(nodeId, realNodes.size() - 1);
				containerIds.add(nodeId);
			}
		}

		// —— 二、容器标记（起始标记紧跟容器；结束标记排在容器的最后一个真实子节点之后）——
		Map<Integer, List<Map<String, Object>>> insertAfter = new LinkedHashMap<>();
		for (String containerId : containerIds) {
			String containerType = typeById.get(containerId);
			int realChildCount = childrenByParent.getOrDefault(containerId, List.of()).size();
			if (realChildCount == 0) {
				// 没有真实子节点：不合成任何标记（也没有入口边可接，runner.py:1853 的 child_ids 判空同理）
				continue;
			}
			String startType = engine.containerMarkerType(containerType, true);
			if (startType != null) {
				insertAfter.computeIfAbsent(containerIndex.get(containerId), key -> new ArrayList<>())
					.add(markerNode(engine, containerId, startType, realChildCount, "start"));
			}
			String endType = engine.containerMarkerType(containerType, false);
			if (endType != null) {
				insertAfter.computeIfAbsent(lastChildIndex.get(containerId), key -> new ArrayList<>())
					.add(markerNode(engine, containerId, endType, realChildCount, "end"));
			}
		}
		List<Map<String, Object>> nodes = new ArrayList<>(realNodes.size() + 4);
		for (int i = 0; i < realNodes.size(); i++) {
			nodes.add(realNodes.get(i));
			nodes.addAll(insertAfter.getOrDefault(i, List.of()));
		}

		// —— 三、边：计划边原样搬 handle；容器的入口边与结束边按 admin 的插入位置补 ——
		List<Map<String, Object>> edges = new ArrayList<>();
		Set<String> plannedSources = new LinkedHashSet<>();
		for (Map<String, Object> plannedEdge : planEdges == null ? List.<Map<String, Object>>of() : planEdges) {
			plannedSources.add(pyStrOrEmpty(plannedEdge.get("source")));
		}
		Set<String> flushed = new LinkedHashSet<>();
		for (Map<String, Object> plannedEdge : planEdges == null ? List.<Map<String, Object>>of() : planEdges) {
			Map<String, Object> edge = new LinkedHashMap<>();
			edge.put("source", pyStrOrEmpty(plannedEdge.get("source")));
			edge.put("target", pyStrOrEmpty(plannedEdge.get("target")));
			Object sourceHandle = firstTruthy(plannedEdge.get("source_handle"), plannedEdge.get("sourceHandle"));
			if (isTruthy(sourceHandle)) {
				edge.put("sourceHandle", String.valueOf(sourceHandle));
			}
			Object targetHandle = firstTruthy(plannedEdge.get("target_handle"), plannedEdge.get("targetHandle"));
			if (isTruthy(targetHandle)) {
				edge.put("targetHandle", String.valueOf(targetHandle));
			}
			edges.add(edge);
			Object target = edge.get("target");
			if (target instanceof String targetId && containerIds.contains(targetId) && flushed.add(targetId)) {
				synthesizeContainerEdges(edges, targetId, typeById, childrenByParent, plannedSources, engine);
			}
		}
		// 计划里没有任何边进入的容器：合成边追加在最后
		for (String containerId : containerIds) {
			if (flushed.add(containerId)) {
				synthesizeContainerEdges(edges, containerId, typeById, childrenByParent, plannedSources, engine);
			}
		}

		// —— 四、包装层类型 ——
		// admin 的内部形状把数据类型写在 data.type、包装层类型固定为 "custom"（Graphs.WRAPPER_TYPE）。
		// 其余包装层默认值（position / width / container height）与边默认值由 GraphPostprocessor 的
		// GraphDefaults 补（Dify 也在 _postprocess_graph 里做）：装配阶段<b>不</b>动边，计划 Admin 用例
		// 里边期望 sourceHandle 为 null 正钉住这一点。
		for (Map<String, Object> node : nodes) {
			node.putIfAbsent("type", WRAPPER_TYPE);
		}

		Map<String, Object> graph = new LinkedHashMap<>();
		graph.put("nodes", nodes);
		graph.put("edges", edges);
		return graph;
	}

	/**
	 * 合成一个容器的入口边与结束边（admin 侧的行为，计划 Step 1 的 admin 用例钉住顺序）：
	 * <ol>
	 * <li>入口边 {@code <容器id>start → 第一个子节点}——计划里已有以起始标记为源的边时<b>不</b>合成
	 * （runner.py:1851-1857）；</li>
	 * <li>容器内每个<b>没有计划出边</b>的真实子节点 → {@code <容器id>end}——只在引擎有结束标记时合成。</li>
	 * </ol>
	 * @param edges 边列表（就地追加）
	 * @param containerId 容器节点 id
	 * @param typeById 计划里的 id → node_type
	 * @param childrenByParent 容器 id → 子节点 id（计划顺序）
	 * @param plannedSources 计划边的源集合
	 * @param engine 引擎事实
	 */
	private static void synthesizeContainerEdges(List<Map<String, Object>> edges, String containerId,
			Map<String, String> typeById, Map<String, List<String>> childrenByParent, Set<String> plannedSources,
			WorkflowEngine engine) {
		List<String> children = childrenByParent.getOrDefault(containerId, List.of());
		String startId = containerId + "start";
		if (!children.isEmpty() && !plannedSources.contains(startId)) {
			Map<String, Object> entryEdge = new LinkedHashMap<>();
			entryEdge.put("source", startId);
			entryEdge.put("target", children.get(0));
			edges.add(entryEdge);
		}
		if (engine.containerMarkerType(typeById.get(containerId), false) == null) {
			return;
		}
		String endId = containerId + "end";
		for (String childId : children) {
			if (plannedSources.contains(childId)) {
				continue;
			}
			Map<String, Object> exitEdge = new LinkedHashMap<>();
			exitEdge.put("source", childId);
			exitEdge.put("target", endId);
			edges.add(exitEdge);
		}
	}

	/**
	 * 合成一个容器标记节点：{@code id} 由本方法补上（引擎的 {@code newMarkerNode} 不写 {@code id}）。
	 * @param engine 引擎事实
	 * @param containerId 容器节点 id
	 * @param markerType 标记类型码
	 * @param realChildCount 容器的真实子节点数（结束标记的位置依赖它）
	 * @param suffix 标记 id 的后缀（admin 用 {@code "start"} / {@code "end"}，见类注释）
	 * @return 新建的标记节点
	 */
	private static Map<String, Object> markerNode(WorkflowEngine engine, String containerId, String markerType,
			int realChildCount, String suffix) {
		Map<String, Object> marker = engine.newMarkerNode(containerId, markerType, realChildCount);
		marker.put("id", containerId + suffix);
		return marker;
	}

	/** Python {@code str(x or "")}：{@code null} / 空串归空串，其余取 {@link String#valueOf}。 */
	private static String pyStrOrEmpty(Object value) {
		if (value == null) {
			return "";
		}
		return value instanceof String text ? text : String.valueOf(value);
	}

	/** Python 的 {@code a or b}（两元）：第一个 truthy 的值，全 falsy 时 {@code null}。 */
	private static Object firstTruthy(Object first, Object second) {
		return isTruthy(first) ? first : isTruthy(second) ? second : null;
	}

	/** Python 真值的最小子集：{@code null}、{@code false}、空串、空容器、数值 0 为假。 */
	private static boolean isTruthy(Object value) {
		if (value == null || Boolean.FALSE.equals(value)) {
			return false;
		}
		if (value instanceof String text) {
			return !text.isEmpty();
		}
		if (value instanceof Map<?, ?> map) {
			return !map.isEmpty();
		}
		if (value instanceof List<?> list) {
			return !list.isEmpty();
		}
		if (value instanceof Number number) {
			return number.doubleValue() != 0.0;
		}
		return true;
	}

}
