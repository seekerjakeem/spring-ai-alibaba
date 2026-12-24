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

import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;

/**
 * 画布默认值：包装层缺什么补什么，已有的值一律不动——具体的字段与取值由引擎给
 * （Dify 侧 = runner.py:1898-1914 的逐节点默认循环 + 3264-3268 的边默认 + 1957-1978 的边装饰，见
 * {@code DifyTestEngine}；admin 侧 = {@code AdminNodeShape} 的形状默认）。本类只承载 Dify 的调用形状：
 * 逐节点转调（1898-1899 的 {@code for node in nodes: cls._fill_node_defaults(node)}）。
 *
 * <p>
 * {@link #decorateEdge} 只是转调 {@link WorkflowEngine#decorateEdge}：接口只给两个端点节点、不给
 * "父容器类型表"，所以 Dify 侧从子节点 data 上的印记（{@code isInIteration}/{@code iteration_id}，
 * runner.py:1785-1790）近似；没有上游测试覆盖它（控制者裁决 F）。
 */
public final class GraphDefaults {

	private GraphDefaults() {
	}

	/**
	 * 对每个节点调 {@link WorkflowEngine#fillNodeDefaults}（1898-1899 的循环；<b>原地修改</b>）。
	 * @param nodes 全部节点
	 * @param engine 默认值的来源
	 * @see runner.py:1898-1914 _postprocess_graph
	 */
	public static void fillNodes(List<Map<String, Object>> nodes, WorkflowEngine engine) {
		for (Map<String, Object> node : nodes) {
			engine.fillNodeDefaults(node, nodes);
		}
	}

	/**
	 * 转调 {@link WorkflowEngine#fillEdgeDefaults}（<b>原地修改</b>）。
	 * @param edge 内部形状的边
	 * @param engine 默认值的来源
	 * @see runner.py:3264-3268 _fill_edge_defaults
	 */
	public static void fillEdge(Map<String, Object> edge, WorkflowEngine engine) {
		engine.fillEdgeDefaults(edge);
	}

	/**
	 * 转调 {@link WorkflowEngine#decorateEdge}（<b>原地修改</b>）。
	 * @param edge 内部形状的边
	 * @param sourceNode 起点节点
	 * @param targetNode 终点节点
	 * @param engine 装饰逻辑的来源
	 * @see runner.py:1957-1978 _postprocess_graph
	 */
	public static void decorateEdge(Map<String, Object> edge, Map<String, Object> sourceNode,
			Map<String, Object> targetNode, WorkflowEngine engine) {
		engine.decorateEdge(edge, sourceNode, targetNode);
	}

}
