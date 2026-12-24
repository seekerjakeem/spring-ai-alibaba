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
import java.util.logging.Logger;

import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;

/**
 * 后处理编排：把图算法按 Dify {@code _postprocess_graph}（runner.py:1865-2031）的顺序串成一条流水线，
 * 原地修改并返回同一个 {@code graph}。
 *
 * <p>
 * 八步（顺序即契约，任务 8 的 admin 用例第一条就钉它）：
 * <ol>
 * <li>id 消毒（{@link NodeIdSanitizer#sanitize}）——Dify {@code _sanitize_node_ids} :2751-2864；</li>
 * <li>顶层分层布局（{@link TopLevelLayout#layout}）——Dify {@code _layout_top_level_nodes} :3044-3098；</li>
 * <li>节点默认值（{@link GraphDefaults#fillNodes}）——Dify :1898-1914 + :3248-3261；</li>
 * <li>分支 handle 修复（{@link BranchHandleRepair#repair}）——Dify wrapper :2997-3042 → graph_normalizers.py:690-799；
 * 未解决的条目只记日志（{@link BranchHandleRepair#undeclared} 会在校验阶段报出来）；</li>
 * <li>边默认值 + handle 限定（{@link GraphDefaults#fillEdge} + {@link BranchHandleRepair#qualify}）——Dify :3265-3268；</li>
 * <li>边去重与边 id（Dify :1937-1952），随后边装饰（{@link GraphDefaults#decorateEdge}，Dify :1957-1978）；</li>
 * <li>变量引用调和（{@link VariableReconciler#reconcile}）——Dify :2207-2323；</li>
 * <li>heal（{@link WorkflowEngine#healNodes}）——Dify {@code heal_nodes_for_preflight}（graph_normalizers.py:836-874）。</li>
 * </ol>
 *
 * @see runner.py:1865-2031 _postprocess_graph
 */
public final class GraphPostprocessor {

	private static final Logger LOG = Logger.getLogger(GraphPostprocessor.class.getName());

	private GraphPostprocessor() {
	}

	/**
	 * 跑完整条后处理流水线。
	 * @param graph 内部形状的图（原地修改）
	 * @param engine 引擎事实
	 * @return 同一个 {@code graph}（{@code null} 原样返回）
	 */
	public static Map<String, Object> postprocess(Map<String, Object> graph, WorkflowEngine engine) {
		if (graph == null) {
			return null;
		}
		// 必须拿图自己的那两个列表：第 6 步会做去重（增删元素），只改副本的话图上看不到
		List<Map<String, Object>> nodes = mutableList(graph, "nodes");
		List<Map<String, Object>> edges = mutableList(graph, "edges");

		// 1. id 消毒
		NodeIdSanitizer.sanitize(nodes, edges, engine);

		// 2. 顶层分层布局
		TopLevelLayout.layout(nodes, edges, engine);

		// 3. 节点默认值
		GraphDefaults.fillNodes(nodes, engine);

		// 4. 分支 handle 修复（未解决的门目只记日志；校验阶段由 BranchHandleRepair.undeclared 报出）
		for (Map<String, Object> unresolved : BranchHandleRepair.repair(nodes, edges, engine)) {
			LOG.info(() -> "cannot re-home edge " + unresolved.get("source") + " -> " + unresolved.get("target")
					+ " (handle " + unresolved.get("handle") + "; node declares " + unresolved.get("declared") + ")");
		}

		// 5. 边默认值 + handle 限定（Dify 在 _postprocess_graph 里对每条边做这两件事）
		for (Map<String, Object> edge : edges) {
			GraphDefaults.fillEdge(edge, engine);
			Object source = edge.get("source");
			if (source instanceof String sourceId) {
				String raw = edge.get("sourceHandle") instanceof String text ? text : null;
				edge.put("sourceHandle", engine.qualifyHandle(sourceId, engine.edgeKey(raw, sourceId)));
			}
		}

		// 6. 边去重与边 id（Dify :1937-1952：键是四元组，重复的丢弃，id 由键拼出），随后装饰
		dedupeEdgesAndAssignIds(edges);
		Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
		for (Map<String, Object> node : nodes) {
			if (node.get("id") instanceof String id && !id.isEmpty()) {
				byId.put(id, node);
			}
		}
		for (Map<String, Object> edge : edges) {
			Object source = edge.get("source");
			Object target = edge.get("target");
			if (source instanceof String sourceId && target instanceof String targetId) {
				GraphDefaults.decorateEdge(edge, byId.get(sourceId), byId.get(targetId), engine);
			}
		}

		// 7. 变量引用调和
		VariableReconciler.reconcile(nodes, engine);

		// 8. heal
		engine.healNodes(nodes);

		return graph;
	}

	/**
	 * 边去重与边 id：键是 {@code (source, sourceHandle, target, targetHandle)}，重复的四元组只留第一条；
	 * 边 id 由四元组拼出（{@code source-sourceHandle-target-targetHandle}）。
	 * @see runner.py:1937-1952
	 */
	static void dedupeEdgesAndAssignIds(List<Map<String, Object>> edges) {
		Set<String> seen = new LinkedHashSet<>();
		List<Map<String, Object>> kept = new ArrayList<>(edges.size());
		for (Map<String, Object> edge : edges) {
			String source = stringOrEmpty(edge.get("source"));
			String sourceHandle = stringOrEmpty(edge.get("sourceHandle"));
			String target = stringOrEmpty(edge.get("target"));
			String targetHandle = stringOrEmpty(edge.get("targetHandle"));
			String key = source + "-" + sourceHandle + "-" + target + "-" + targetHandle;
			if (!seen.add(key)) {
				continue;
			}
			edge.put("id", key);
			kept.add(edge);
		}
		edges.clear();
		edges.addAll(kept);
	}

	private static String stringOrEmpty(Object value) {
		return value instanceof String text ? text : "";
	}

	/**
	 * 取图里那一份<b>可改</b>的列表；键缺失或不是列表时新建一个空列表并挂回去（原地修改的契约）。
	 * @param graph 内部形状的图
	 * @param key {@code "nodes"} 或 {@code "edges"}
	 * @return 图自己持有的列表
	 */
	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> mutableList(Map<String, Object> graph, String key) {
		Object value = graph.get(key);
		// 浅拷贝后把图上的键指向拷贝：元素实例不变（节点就地修改照旧生效），列表本身一定可改
		// （调用方可能传 List.of(...)，那上面做不了去重）。
		List<Map<String, Object>> copy = new ArrayList<>();
		if (value instanceof List<?> list) {
			for (Object item : list) {
				if (item instanceof Map<?, ?> map) {
					copy.add((Map<String, Object>) map);
				}
			}
		}
		graph.put(key, copy);
		return copy;
	}

}
