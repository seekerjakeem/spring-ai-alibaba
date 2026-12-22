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
package com.alibaba.cloud.ai.studio.generator.generator.planner;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.alibaba.cloud.ai.studio.generator.generator.graph.PyRepr;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.StageSchemaException;
import com.alibaba.cloud.ai.studio.generator.generator.text.PyText;

/**
 * Planner 输出的结构契约，逐句对应 Dify 的 {@code _validate_planner_schema}（{@code runner.py:1318-1352}）。
 *
 * <p>
 * 只校验下游 node builder 真正依赖的东西：每个节点是对象、{@code node_type} 是真值、{@code id} 是非空且唯一的
 * 字符串；边非空且两端都引用已声明的节点。
 *
 * <p>
 * <b>与 Dify 的唯一有意差别</b>是生成器拥有的标记类型：Dify 检查 {@code ("iteration-start", "loop-start")}，
 * 本模块按设计文档 §9.1 换成 admin 的四个标记 {@code IteratorStart / IteratorEnd / ParallelStart / ParallelEnd}
 * （生成器负责合成容器标记，Planner 手写的一律拒绝）。其余逐句照搬，三处容易被"顺手改好"而改错的地方：
 *
 * <ul>
 * <li>{@code node_type} 只做 <b>Python 真值</b>判断（{@code not node_type}）：数字 {@code 123}、全空格的
 * 字符串 {@code "   "}、非空列表都是真值，都算合法；只有 {@code None} / {@code ""} / {@code 0} / {@code false} /
 * 空列表 / 空对象才算缺失。<b>不能</b>改成"必须是非空字符串"。</li>
 * <li>{@code not isinstance(edge, dict)} 是单独一支（{@code malformed edge entry}），排在 source/target
 * 检查之前，不能并进下一条文案。</li>
 * <li>{@code id} 的空白判定是 Python 的 {@code str.strip()}（走 {@link PyText#strip}，空白集含不换行空格
 * U+00A0），不是 {@link String#isBlank()}：实测 {@code id} 为纯 U+00A0 在原版会被拒。</li>
 * </ul>
 *
 * <p>
 * 错误文案里的 {@code {node!r}} / {@code {node_id!r}} / {@code {edge!r}} 一律走 {@link PyRepr}
 * （Python {@code repr} 的字节），因为它们既进结果信封的 {@code detail}（用户看），也进纠正消息的
 * {@code detail}（模型看）；{@link StageSchemaException} 负责拼 {@code "Planner schema invalid: "} 前缀。
 *
 * <p>
 * 返回的永远是<b>同一个对象</b>（不是副本），节点为空时也提前返回同一个对象、连 edges 都不查。
 *
 * @see dify/api/services/workflow_generation/runner.py:1318-1352 _validate_planner_schema
 */
public final class PlannerContract {

	/** 由生成器合成、Planner 不得产出的容器标记类型（Dify 是 iteration-start / loop-start）。 */
	private static final Set<String> GENERATOR_OWNED_TYPES = Set.of("IteratorStart", "IteratorEnd", "ParallelStart",
			"ParallelEnd");

	private PlannerContract() {
	}

	/**
	 * 校验 Planner 的 plan JSON，不合法就抛 {@link StageSchemaException}（阶段名固定为 {@code "Planner"}）。
	 *
	 * @param parsed 解析后的 plan（{@code nodes} + {@code edges}）
	 * @return 传入的同一个对象（{@code parsed}）
	 * @throws StageSchemaException 缺少 {@code nodes} 数组、节点结构不合法、id 重复，或边不为非空数组、
	 * 结构不合法、引用未知节点
	 */
	@SuppressWarnings("unchecked")
	public static Map<String, Object> validatePlannerSchema(Map<String, Object> parsed) {
		Object nodesValue = parsed.get("nodes");
		if (!(nodesValue instanceof List)) {
			throw new StageSchemaException("Planner", "missing 'nodes' array");
		}
		List<Object> nodes = (List<Object>) nodesValue;
		// 空 nodes 直接放行，连 edges 都不查（对应原版的 `if not nodes: return parsed`）
		if (nodes.isEmpty()) {
			return parsed;
		}
		Set<String> nodeIds = new HashSet<>();
		for (Object nodeValue : nodes) {
			if (!(nodeValue instanceof Map<?, ?> node) || !truthy(node.get("node_type"))) {
				throw new StageSchemaException("Planner", "malformed node entry: " + PyRepr.repr(nodeValue));
			}
			if (GENERATOR_OWNED_TYPES.contains(node.get("node_type"))) {
				throw new StageSchemaException("Planner", "container start markers are owned by the generator");
			}
			Object idValue = node.get("id");
			if (!(idValue instanceof String id) || PyText.strip(id).isEmpty()) {
				throw new StageSchemaException("Planner", "node missing non-empty id: " + PyRepr.repr(nodeValue));
			}
			if (!nodeIds.add(id)) {
				throw new StageSchemaException("Planner", "duplicate node id: " + PyRepr.repr(id));
			}
		}
		Object edgesValue = parsed.get("edges");
		if (!(edgesValue instanceof List<?> edges) || edges.isEmpty()) {
			throw new StageSchemaException("Planner", "missing non-empty 'edges' array");
		}
		for (Object edgeValue : edges) {
			if (!(edgeValue instanceof Map<?, ?> edge)) {
				throw new StageSchemaException("Planner", "malformed edge entry: " + PyRepr.repr(edgeValue));
			}
			Object source = edge.get("source");
			Object target = edge.get("target");
			if (!(source instanceof String) || !(target instanceof String)) {
				throw new StageSchemaException("Planner",
						"edge missing source or target: " + PyRepr.repr(edgeValue));
			}
			if (!nodeIds.contains(source) || !nodeIds.contains(target)) {
				throw new StageSchemaException("Planner", "edge references unknown node: " + PyRepr.repr(edgeValue));
			}
		}
		return parsed;
	}

	/**
	 * Python 的真值判断（{@code if not node_type}）：{@code None} / {@code ""} / {@code 0} / {@code 0.0} /
	 * {@code false} / 空列表 / 空对象为假，其余为真。
	 *
	 * <p>
	 * 只覆盖 plan JSON 里可能出现的类型：数值（{@code NaN} 也为真）、字符串、布尔、列表、对象。
	 * {@code Integer / Long / BigInteger} 与 {@code Double} 走数值判断。
	 */
	private static boolean truthy(Object value) {
		if (value == null) {
			return false;
		}
		if (value instanceof Boolean b) {
			return b.booleanValue();
		}
		if (value instanceof String s) {
			return !s.isEmpty();
		}
		if (value instanceof Map<?, ?> m) {
			return !m.isEmpty();
		}
		if (value instanceof List<?> l) {
			return !l.isEmpty();
		}
		if (value instanceof Number n) {
			// Python 里 NaN 也是真值
			return n.doubleValue() != 0.0 || Double.isNaN(n.doubleValue());
		}
		return true;
	}

}
