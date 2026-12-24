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
import java.util.regex.Pattern;

import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;

/**
 * 节点 id 消毒：把整张图里引擎不认得的节点 id 改写成引擎认得的形状，并同步改写一切交叉引用（边的端点、边 id、
 * 包装层与 {@code data} 里的父指针、引用表达式里的根）。
 *
 * <p>
 * 移植自 Dify runner.py（行号按 ast 的 def→end_lineno，控制者补充 C 的校正）：主函数
 * {@code _sanitize_node_ids}（2752-2829，装饰器在 2751）、{@code _rewrite_refs_in_data}（2832-2857）与
 * {@code _rewrite_var_ref}（2860-2864）；计划的"2751-2864"是三个函数加起来的粗块。引擎事实全部经
 * {@link WorkflowEngine} 注入：合法形状（{@link WorkflowEngine#isValidNodeId}）、消毒与重哈希
 * （{@link WorkflowEngine#sanitizeNodeId}）、标记 id 拼法（{@link WorkflowEngine#markerNodeId}）、
 * {@code data} 里 id 字段的名字（{@link WorkflowEngine#dataIdFields}，Dify 的 {@code _ID_FIELDS}，runner.py:2173）。
 *
 * <p>
 * <b>两处是 admin 的附加行为，不是 runner.py 的行号</b>（控制者补充 B；设计稿 §9.5）：其一，标记节点跟随容器改名、
 * 与容器共享同尾——Dify 原函数对每个节点独立消毒（2782-2798），实测 {@code node-5}→{@code node5_2} 时它让
 * {@code node-5start} 独立变成 {@code node5start}，两者不再共享后缀；这里的标记词表由
 * {@link WorkflowEngine#generatorOwnedMarkerTypes()} 注入。其二，边的 {@code sourceHandle} 以"旧 source id + {@code _}"
 * 开头时把前缀换成新 id——Dify 不动 handle（2803-2817 只动 {@code source}/{@code target}/边 id）。四个上游测试都
 * 不含这两处，结果不受影响。
 *
 * <p>
 * <b>无类型的节点走 Dify 式剥字符路径</b>（控制者补充 C，任务 1 审查记下的开放项）：引擎的类型前缀方案需要
 * {@code data.type}，缺类型时 {@code engine.sanitizeNodeId} 会抛 NPE，这里退回主函数自己的剥字符分支本身
 * （2786-2795，字符集 {@code _INVALID_ID_CHARS_RE}，runner.py:2169；剥完为空给 {@code node_N}）。
 * {@code node_N} 的计数器在 Dify 里是整图一次调用的函数内计数器（2781、2789-2790），这里是
 * {@code sanitize} 一次调用的局部计数器——两者只对"整图一次调用"等价；引擎实现（如 DifyTestEngine）若用实例
 * 状态另行计数，其与 Dify 的差异由该引擎自己的测试钉住，与本类的等价性声明不冲突。
 *
 * <p>
 * {@code nodes} 与 {@code edges} <b>原地修改</b>；返回 {@code 旧 id → 新 id} 映射，无改动时为空映射。
 *
 * @see docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md §9.5
 */
public final class NodeIdSanitizer {

	/** runner.py:2169 {@code _INVALID_ID_CHARS_RE}：运行时占位符在节点 id 槽拒绝的字符，只用于无类型的兜底剥字符路径。 */
	private static final Pattern INVALID_ID_CHARS = Pattern.compile("[^a-zA-Z0-9_]");

	private NodeIdSanitizer() {
	}

	/**
	 * 消毒整张图的节点 id 并同步一切交叉引用。
	 * @param nodes 内部形状的节点列表（原地修改）
	 * @param edges 内部形状的边列表（原地修改）
	 * @param engine 引擎事实的唯一入口
	 * @return 旧 id → 新 id；无改动时为空映射
	 */
	public static Map<String, String> sanitize(List<Map<String, Object>> nodes, List<Map<String, Object>> edges,
			WorkflowEngine engine) {
		Map<String, String> idMap = new LinkedHashMap<>();
		// 2778-2780：合法 id 一律不动，先占位——消毒出来的 id 绝不与未改动的兄弟撞车
		Set<String> used = new LinkedHashSet<>();
		for (Map<String, Object> node : nodes) {
			if (node.get("id") instanceof String id && engine.isValidNodeId(node)) {
				used.add(id);
			}
		}
		// 2782-2798：按声明顺序逐节点消毒
		int fallbackSeq = 0;
		for (Map<String, Object> node : nodes) {
			if (!(node.get("id") instanceof String oldId)) {
				// 2778/2784 的 isinstance：非字符串 id 既不占位也不消毒
				continue;
			}
			if (engine.isValidNodeId(node)) {
				continue;
			}
			String newId;
			String markerType = markerType(node, engine);
			if (markerType != null) {
				newId = markerId(node, markerType, idMap, used, engine);
			}
			else if (hasNodeType(node)) {
				// 类型可得：引擎的类型前缀方案（Dify 引擎实现的是 2786-2795 的剥字符分支）
				newId = engine.sanitizeNodeId(node, used);
			}
			else {
				// 类型不可得（无 data 或 data.type 不是字符串）：退回主函数自己的剥字符分支（2786-2795）
				String base = INVALID_ID_CHARS.matcher(oldId).replaceAll("");
				if (base.isEmpty()) {
					// id 全是非法字符（2789-2790）：node_N，计数器每次 sanitize 调用从 1 起算（2781）
					fallbackSeq++;
					base = "node_" + fallbackSeq;
				}
				String candidate = base;
				int suffix = 2;
				while (used.contains(candidate)) {
					candidate = base + "_" + suffix;
					suffix++;
				}
				newId = candidate;
			}
			// 2796-2798：占位、记映射、落盘
			used.add(newId);
			idMap.put(oldId, newId);
			node.put("id", newId);
		}
		// 2799-2800：没有改名就什么都不用同步
		if (idMap.isEmpty()) {
			return Map.of();
		}
		rewriteEdges(edges, idMap);
		rewriteNodeReferences(nodes, idMap, engine);
		return idMap;
	}

	/**
	 * 节点的类型码属于引擎的生成器自有标记词表时返回该类型码，否则 {@code null}（含无类型的节点）。
	 * {@code data.type} 是内部形状的固定位置（类型词表本身经引擎注入）。
	 */
	private static String markerType(Map<String, Object> node, WorkflowEngine engine) {
		if (node.get("data") instanceof Map<?, ?> data && data.get("type") instanceof String type
				&& engine.generatorOwnedMarkerTypes().contains(type)) {
			return type;
		}
		return null;
	}

	/** 节点的 {@code data.type} 是否是字符串（类型前缀方案的前提）。 */
	private static boolean hasNodeType(Map<String, Object> node) {
		return node.get("data") instanceof Map<?, ?> data && data.get("type") instanceof String;
	}

	/**
	 * <b>admin 附加行为</b>（设计稿 §9.5，控制者补充 B）：标记节点跟随容器改名——新 id =
	 * {@code engine.markerNodeId(容器新 id, 标记类型)}，容器未改名（不在映射里）则用容器的原 id；算出的 id 不合法
	 * 或已被占用时退回 {@code engine.sanitizeNodeId}。Dify 原函数没有这条规则（2782-2798 每个节点独立消毒），
	 * 两个引擎事实都经接口注入。
	 */
	private static String markerId(Map<String, Object> node, String markerType, Map<String, String> idMap,
			Set<String> used, WorkflowEngine engine) {
		if (!(node.get("parentId") instanceof String parentId)) {
			// 没有容器 id 可跟：退回普通消毒
			return engine.sanitizeNodeId(node, used);
		}
		String containerId = idMap.getOrDefault(parentId, parentId);
		String candidate = engine.markerNodeId(containerId, markerType);
		Map<String, Object> probe = new LinkedHashMap<>(node);
		probe.put("id", candidate);
		if (used.contains(candidate) || !engine.isValidNodeId(probe)) {
			return engine.sanitizeNodeId(node, used);
		}
		return candidate;
	}

	/**
	 * 边的同步（2803-2817）：{@code source}/{@code target} 在映射里才改；边 {@code id} 按"旧 id 从长到短"做子串
	 * 替换（2815 的 sorted 稳定，等长保持声明序）。sourceHandle 的前缀改写是 admin 附加行为（见类注释）：
	 * 以"旧 source id + {@code _}"开头时把前缀换成新 source id；Dify 只动 source/target/边 id，实测
	 * {@code sourceHandle: "a.b_true"} 原样保留（事实表 E.2c(i)）。
	 */
	private static void rewriteEdges(List<Map<String, Object>> edges, Map<String, String> idMap) {
		List<Map.Entry<String, String>> longestFirst = longestFirst(idMap);
		for (Map<String, Object> edge : edges) {
			Object oldSource = edge.get("source");
			for (String key : List.of("source", "target")) {
				if (edge.get(key) instanceof String value && idMap.containsKey(value)) {
					edge.put(key, idMap.get(value));
				}
			}
			if (oldSource instanceof String oldSourceId && idMap.containsKey(oldSourceId)
					&& edge.get("sourceHandle") instanceof String handle && handle.startsWith(oldSourceId + "_")) {
				edge.put("sourceHandle", idMap.get(oldSourceId) + handle.substring(oldSourceId.length()));
			}
			if (edge.get("id") instanceof String edgeId) {
				String rewritten = edgeId;
				for (Map.Entry<String, String> pair : longestFirst) {
					rewritten = rewritten.replace(pair.getKey(), pair.getValue());
				}
				edge.put("id", rewritten);
			}
		}
	}

	/**
	 * 节点引用的同步（2819-2829 + 2837-2844）：包装层 {@code parentId} 精确命中才改；{@code data} 里的 id 字段
	 * （{@code engine.dataIdFields()}）按"旧 id 从长到短"逐对链式替换——这一趟必须在 {@code rewriteId} 链<b>之前</b>，
	 * 才能对齐 Dify 单次全图 pass 的长短序（2841-2844 的 {@code v = value[k]}；{@code engine.rewriteId} 是单对契约，
	 * 逐对驱动的插入序会先替换短 id，把 {@code node-5start} 折成 {@code node5_2start}——事实表"读注"与 id-field
	 * follow probe 量过）。随后逐对调 {@code engine.rewriteId} 改写引用表达式与选择器的根——它返回<b>新的</b>树，
	 * 必须写回 {@code node.data}（控制者补充 D），前一次的返回值作为下一次的输入。
	 */
	private static void rewriteNodeReferences(List<Map<String, Object>> nodes, Map<String, String> idMap,
			WorkflowEngine engine) {
		List<Map.Entry<String, String>> longestFirst = longestFirst(idMap);
		for (Map<String, Object> node : nodes) {
			if (node.get("parentId") instanceof String wrapperParent && idMap.containsKey(wrapperParent)) {
				node.put("parentId", idMap.get(wrapperParent));
			}
			if (!(node.get("data") instanceof Map<?, ?> dataMap)) {
				continue;
			}
			Map<String, Object> data = asMap(dataMap);
			for (String field : engine.dataIdFields()) {
				if (data.get(field) instanceof String value) {
					String rewritten = value;
					for (Map.Entry<String, String> pair : longestFirst) {
						if (rewritten.contains(pair.getKey())) {
							rewritten = rewritten.replace(pair.getKey(), pair.getValue());
						}
					}
					data.put(field, rewritten);
				}
			}
			Map<String, Object> current = data;
			for (Map.Entry<String, String> pair : idMap.entrySet()) {
				// rewriteId 的契约是返回新的 JSON 树；节点的 data 本身是 Map，逐对喂入、逐对写回
				current = asMap((Map<?, ?>) engine.rewriteId(current, pair.getKey(), pair.getValue()));
			}
			node.put("data", current);
		}
	}

	/** id 映射的条目按旧 id 长度从长到短排（2815、2841 的 {@code sorted(…, key=-len)}）；排序稳定，等长保持声明序。 */
	private static List<Map.Entry<String, String>> longestFirst(Map<String, String> idMap) {
		List<Map.Entry<String, String>> entries = new ArrayList<>(idMap.entrySet());
		entries.sort((a, b) -> Integer.compare(b.getKey().length(), a.getKey().length()));
		return entries;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> asMap(Map<?, ?> map) {
		return (Map<String, Object>) map;
	}

}
