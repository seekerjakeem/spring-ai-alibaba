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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;

/**
 * 顶层分层布局：x = 从入口起的最长路径深度，y = 同一层内的 lane——if-else 的两条臂渲染成两行而不是叠在一处，
 * 乱序声明的画布也能从左往右读；最长路径（不是 BFS）分层让汇聚节点落在最深那条臂的右边
 * （runner.py:3044-3098 {@code _layout_top_level_nodes} 的逐语句移植，<b>原地修改</b>顶层节点的 {@code position}）。
 *
 * <p>
 * 顶层节点 = {@code parentId} 为 falsy 的节点（3061 的 {@code not n.get("parentId")}——空串 {@code parentId}
 * 也算顶层），且 id 是非空字符串；id 缺失、空串或非字符串的节点<b>不参与布局</b>（后面由默认值补
 * {@code {x: 0, y: 0}}）。只统计顶层节点之间的边：端点非字符串的边跳过（3069-3070），自环与重复对丢弃
 * （3071-3073）。{@code id_set} 按 id 计数——两个同 id 的顶层节点共享一个入度计数、起点队列里出现两次，
 * 仍会终止，各占一条 lane。Kahn 求最长路径深度（{@code queue.pop(0)} 是 FIFO），同层按声明顺序分 lane；
 * 坐标公式 {@code x = xOffset + xStep × 深度}、{@code y = yOffset + yStep × lane}，常数经 {@link WorkflowEngine} 取。
 *
 * <p>
 * "环上节点"照源码的准确说法（控制者补充 C）：Kahn <b>到不了的每个节点</b>都停在溢出深度
 * {@code max(depth) + 1}——环成员与只能经环到达的节点都算；整张图一个节点都到不了时溢出深度为 0。
 *
 * <p>
 * 坐标的数字装箱（控制者补充 B 的裁决）：Dify 原函数写 {@code float(...)}，但五条上游测试只做<b>数值</b>比较
 * （{@code <} / {@code ==} / {@code >} / {@code !=}），不钉数字类型，所以整数值装箱为 {@link Integer}、非整数才写
 * {@link Double} 不违背上游；admin 的画布形状用整数（计划 320 已确立"位置存 Integer"）。
 */
public final class TopLevelLayout {

	private TopLevelLayout() {
	}

	/**
	 * 对顶层节点按拓扑分层摆位置（<b>原地修改</b>每个顶层节点的 {@code position}；{@code edges} 只读）。
	 * @param nodes 全部节点（含容器子节点；子节点不动）
	 * @param edges 全部边（只读）
	 * @param engine 布局常量的来源
	 * @see runner.py:3044-3098 _layout_top_level_nodes
	 */
	public static void layout(List<Map<String, Object>> nodes, List<Map<String, Object>> edges,
			WorkflowEngine engine) {
		// 3061：顶层 = parentId falsy（空串也算）且 id 是非空字符串的节点
		List<Map<String, Object>> topLevel = new ArrayList<>();
		for (Map<String, Object> node : nodes) {
			if (isFalsy(node.get("parentId")) && node.get("id") instanceof String id && !id.isEmpty()) {
				topLevel.add(node);
			}
		}
		// 3062：id_set 按 id 计数——同 id 的两个顶层节点共享入度，起点队列里出现两次（仍终止，各占一条 lane）
		Set<String> idSet = new LinkedHashSet<>();
		for (Map<String, Object> node : topLevel) {
			idSet.add((String) node.get("id"));
		}

		// 3064-3075：只统计顶层之间的边；端点非字符串跳过（3069-3070），自环与重复对丢弃（3071-3073）
		Map<String, List<String>> succs = new LinkedHashMap<>();
		Map<String, Integer> indegree = new LinkedHashMap<>();
		for (String nodeId : idSet) {
			succs.put(nodeId, new ArrayList<>());
			indegree.put(nodeId, 0);
		}
		Set<List<String>> seenPairs = new HashSet<>();
		for (Map<String, Object> edge : edges) {
			Object rawSource = edge.get("source");
			Object rawTarget = edge.get("target");
			if (!(rawSource instanceof String src) || !(rawTarget instanceof String tgt)) {
				continue;
			}
			if (!idSet.contains(src) || !idSet.contains(tgt) || src.equals(tgt) || !seenPairs.add(List.of(src, tgt))) {
				continue;
			}
			succs.get(src).add(tgt);
			indegree.merge(tgt, 1, Integer::sum);
		}

		// 3077-3087：Kahn 最长路径深度；入队按声明顺序，出队 FIFO（queue.pop(0)）
		Map<String, Integer> depth = new LinkedHashMap<>();
		Deque<String> queue = new ArrayDeque<>();
		for (Map<String, Object> node : topLevel) {
			String nodeId = (String) node.get("id");
			if (indegree.get(nodeId) == 0) {
				depth.put(nodeId, 0);
				queue.add(nodeId);
			}
		}
		while (!queue.isEmpty()) {
			String current = queue.poll();
			for (String next : succs.get(current)) {
				depth.put(next, Math.max(depth.getOrDefault(next, 0), depth.get(current) + 1));
				if (indegree.merge(next, -1, Integer::sum) == 0) {
					queue.add(next);
				}
			}
		}

		// 3089：溢出深度 = 到得了的最深一层 + 1；一个节点都到不了时为 0（整张图都在环上的情形）
		int overflowDepth = 0;
		for (int d : depth.values()) {
			overflowDepth = Math.max(overflowDepth, d + 1);
		}

		// 3090-3098：到不了的节点停在溢出深度；同层按声明顺序分 lane，写出坐标（整数值装箱 Integer）
		Map<Integer, Integer> lanes = new LinkedHashMap<>();
		for (Map<String, Object> node : topLevel) {
			String nodeId = (String) node.get("id");
			int d = depth.getOrDefault(nodeId, overflowDepth);
			int lane = lanes.getOrDefault(d, 0);
			lanes.put(d, lane + 1);
			Map<String, Object> position = new LinkedHashMap<>();
			position.put("x", boxCoordinate(engine.layoutXOffset() + engine.layoutXStep() * d));
			position.put("y", boxCoordinate(engine.layoutYOffset() + engine.layoutYStep() * lane));
			node.put("position", position);
		}
	}

	/** Python 语义的 falsy：{@code null}、空串、{@code false}、数值 0、空容器（3061 的 {@code not n.get("parentId")}）。 */
	private static boolean isFalsy(Object value) {
		if (value == null) {
			return true;
		}
		if (value instanceof String s) {
			return s.isEmpty();
		}
		if (value instanceof Boolean b) {
			return !b;
		}
		if (value instanceof Number n) {
			return n.doubleValue() == 0.0;
		}
		if (value instanceof Collection<?> c) {
			return c.isEmpty();
		}
		if (value instanceof Map<?, ?> m) {
			return m.isEmpty();
		}
		return false;
	}

	/**
	 * 坐标装箱（控制者补充 B）：Dify 写 {@code float(...)}，上游测试只做数值比较，所以整数值写 {@link Integer}
	 * （admin 的画布形状用整数，计划 320），非整数才写 {@code double} 本身。
	 */
	private static Object boxCoordinate(double value) {
		if (!Double.isNaN(value) && !Double.isInfinite(value) && value == Math.rint(value)
				&& value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE) {
			return (int) value;
		}
		return value;
	}

}
