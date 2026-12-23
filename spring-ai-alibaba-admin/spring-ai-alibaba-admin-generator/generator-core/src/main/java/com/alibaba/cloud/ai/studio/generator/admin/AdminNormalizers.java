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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import com.alibaba.cloud.ai.studio.generator.generator.ModelSelection;

/**
 * admin 工作流的共享修复集（生成器侧的确定性规则，无状态）。
 *
 * <p>
 * 本类是设计文档 §9.6 那三条「共享修复集」的 admin 版，对应 Dify 的
 * {@code heal_nodes_for_preflight}：图在**校验之前**要做的全部确定性修复只有这一个定义，
 * 生成器与 Dify Builder 都调它，避免两边各修各的。三条修复都只把「引擎拒绝的形状」变成「引擎接受的形状」，
 * 歧义一律不动：
 * <ol>
 * <li>{@link #normalizeValueFrom}：{@code data.input_params} 与 {@code node_param.json_params} 的元素缺
 * {@code value_from}（或其为 {@code null}）时补上——{@code value} 看起来是引用就写 {@code refer}，否则写
 * {@code input}。之所以必须显式写出，是因为 admin 的 {@code constructInputParamsMap} 直接
 * {@code valueFrom.equals(...)}，{@code value_from} 为 {@code null} 会抛 NPE。</li>
 * <li>{@link #normalizeClassifierDefaultFirst}：Classifier 的 {@code conditions} 里 {@code id == "default"}
 * 不在下标 0 时移到下标 0（其余按原相对顺序跟在后面）。</li>
 * <li>{@link #stampSelectedModel}：LLM / Classifier / ParameterExtractor 的 {@code node_param.model_config}
 * 用选定模型覆盖 {@code model_id} 与 {@code provider}，并把缺失的 {@code mode}（缺省 {@code chat}）、
 * {@code params}（缺省空列表）、{@code vision_config}（缺省 {@code {enable: false, params: []}}）补齐。</li>
 * </ol>
 *
 * <p>
 * {@link #healNodesForPreflight} 是编排三者并对每个节点原地跑一遍的入口，返回**被改动过的节点 id**：按节点在入参
 * 列表里首次出现的顺序、每个 id 只出现一次（对应 Dify 的返回约定）。容器子节点已经平铺在同一份节点列表里
 * （见 {@code AdminSnapshots}），所以一并处理。{@code selection} 为 {@code null} 时不盖模型。
 *
 * <p>
 * 节点是<b>内部形状</b>：{@code {"id", "type": "custom", "data": {type, input_params, output_params, node_param}}}；
 * 类型码取 {@code data.type}。缺少 {@code data}、或 {@code data} 里没有 {@code type} 的节点按「未知类型」处理
 * （返回 {@code false} 而不是抛异常），与 {@link AdminOutputDeclarations} 的约定一致。
 *
 * <p>
 * 本类只做「引擎拒绝 → 引擎接受」的确定性修复；正确性由计划 3·任务 7 的单测逐条固定——其中最重的一条是：13 份完整
 * 真实样例上三个修复都必须空操作（这证明修复集不会过度修复真实数据）。
 *
 * @see Dify api/services/workflow_generation/graph_normalizers.py：heal_nodes_for_preflight
 * @see docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md §9.6
 */
public final class AdminNormalizers {

	/** {@code value_from} 的取值之一：{@code value} 是一条引用表达式（admin {@code ValueFromEnum.refer}）。 */
	private static final String REFER = "refer";

	/** {@code value_from} 的取值之一：{@code value} 是字面量（admin {@code ValueFromEnum.input}）。 */
	private static final String INPUT = "input";

	/** 参数对象上「引用来源」与「值」两个键的名字。 */
	private static final String KEY_VALUE_FROM = "value_from";

	private static final String KEY_VALUE = "value";

	/** 类的模型配置键 {@code node_param.model_config} 与它内部的字段名。 */
	private static final String MODEL_CONFIG = "model_config";

	private static final String MODEL_ID = "model_id";

	private static final String PROVIDER = "provider";

	private static final String MODE = "mode";

	private static final String PARAMS = "params";

	private static final String VISION_CONFIG = "vision_config";

	private static final String ENABLE = "enable";

	/** 模型调用模式的缺省值（admin 目前只有 {@code chat}）。 */
	private static final String DEFAULT_MODE = "chat";

	/** Classifier 兜底分类条目的 id。 */
	private static final String DEFAULT_CONDITION_ID = "default";

	/** Classifier 的分类写在 {@code node_param.conditions}。 */
	private static final String CONDITIONS = "conditions";

	/**
	 * 不带 {@code ${…}} 定界符的「裸表达式」字符集：数字、字母、连字符、点号、下划线、方括号（连字符、点号、方括号在字符类里
	 * 都是字面量）。与 admin {@code VariableUtils#VALID_EXPRESSION_PATTERN}（第 58 行）逐字一致——它取表达式时也会把
	 * 方括号换成花括号后交给 OGNL 求值，所以 {@code Start_x.city} 这种不带定界符的写法 admin 也接受。再要求<b>含点号</b>，
	 * 免得把一个普通单词（如 {@code hello}）误判成引用。
	 */
	private static final Pattern BARE_EXPRESSION = Pattern.compile("[0-9a-zA-Z\\-._\\[\\]]+");

	private AdminNormalizers() {
	}

	/**
	 * 对节点列表里每个节点依次跑三条修复，返回被改动过的节点 id（按节点在列表里首次出现的顺序、每个 id 只出现一次）。
	 * <p>
	 * 容器子节点已平铺在 {@code nodes} 里，一并处理。{@code selection} 为 {@code null} 时不盖模型（其余两条照跑）。
	 * @param nodes 内部形状的节点列表
	 * @param selection 选定模型三元组，可为 {@code null}
	 * @return 被改动过的节点 id 列表（去重、按出现顺序）
	 */
	public static List<String> healNodesForPreflight(List<Map<String, Object>> nodes, ModelSelection selection) {
		if (nodes == null) {
			return List.of();
		}
		Set<String> changedIds = new LinkedHashSet<>();
		for (Map<String, Object> node : nodes) {
			boolean changed = normalizeValueFrom(node);
			changed |= normalizeClassifierDefaultFirst(node);
			changed |= stampSelectedModel(node, selection);
			if (changed) {
				addIfPresent(changedIds, nodeId(node));
			}
		}
		return List.copyOf(changedIds);
	}

	/**
	 * 补 {@code data.input_params} 与 {@code node_param.json_params} 里缺失（或为 {@code null}）的 {@code value_from}。
	 * <p>
	 * {@code value} 看起来是引用（见 {@link #looksLikeReference}）→ {@code refer}；否则（{@code null}、数字、布尔、
	 * 普通文字）→ {@code input}。已经是非 {@code null} 的 {@code value_from} 一律不动，所以本方法是<b>幂等</b>的
	 * （连跑两次第二次返回 {@code false}）。
	 * @param node 内部形状的节点
	 * @return 有任一元素被改动返回 {@code true}
	 */
	public static boolean normalizeValueFrom(Map<String, Object> node) {
		if (node == null) {
			return false;
		}
		boolean changed = normalizeParamList(dataOf(node).get("input_params"));
		changed |= normalizeParamList(nodeParamOf(node).get("json_params"));
		return changed;
	}

	/**
	 * 把 Classifier 的兜底分类（{@code id == "default"}）挪到 {@code conditions} 的<b>下标 0</b>，其余条目按原相对顺序跟在后面。
	 * <p>
	 * 不存在 {@code default}、或它已经在下标 0、或节点不是 Classifier 时都不动、返回 {@code false}。列表<b>原地</b>
	 * 调整（调用方看到的还是同一个列表对象），因此调整后再次调用返回 {@code false}。
	 * @param node 内部形状的节点
	 * @return 发生了移动返回 {@code true}
	 */
	public static boolean normalizeClassifierDefaultFirst(Map<String, Object> node) {
		if (node == null || typeOf(node) != AdminNodeTypes.CLASSIFIER) {
			return false;
		}
		Object rawConditions = nodeParamOf(node).get(CONDITIONS);
		if (!(rawConditions instanceof List<?> list)) {
			return false;
		}
		int defaultIndex = indexOfDefault(list);
		if (defaultIndex <= 0) {
			return false;
		}
		// 原地移动：先摘出 default 条目，再插到 0，其余条目保持相对顺序
		moveToFront(list, defaultIndex);
		return true;
	}

	/**
	 * 把选定模型盖到用模型的节点（LLM / Classifier / ParameterExtractor）的 {@code node_param.model_config} 上
	 * （不存在就创建）：{@code model_id}、{@code provider} 以 {@code selection} 覆盖；缺失的 {@code mode} 补选定模式
	 * （选定模式也为空时补 {@code chat}）；缺失的 {@code params} 补空列表；缺失的 {@code vision_config} 补
	 * {@code {"enable": false, "params": []}}。
	 * <p>
	 * {@code selection} 为 {@code null}、或节点不是用模型的类型时都不动、返回 {@code false}。值本来就已经相等、以及
	 * {@code mode} / {@code params} / {@code vision_config} 已经存在时都不重写，所以本方法是<b>幂等</b>的。
	 * @param node 内部形状的节点
	 * @param selection 选定模型三元组，可为 {@code null}
	 * @return 有任一字段被写入返回 {@code true}
	 */
	public static boolean stampSelectedModel(Map<String, Object> node, ModelSelection selection) {
		if (node == null || selection == null || !usesSelectedModel(node)) {
			return false;
		}
		Map<String, Object> nodeParam = nodeParamForWrite(node);
		if (nodeParam == null) {
			return false;
		}
		Object rawConfig = nodeParam.get(MODEL_CONFIG);
		Map<String, Object> modelConfig;
		boolean created = false;
		if (rawConfig instanceof Map<?, ?> map) {
			@SuppressWarnings("unchecked")
			Map<String, Object> existing = (Map<String, Object>) map;
			modelConfig = existing;
		}
		else {
			modelConfig = new LinkedHashMap<>();
			nodeParam.put(MODEL_CONFIG, modelConfig);
			created = true;
		}
		boolean changed = created;
		changed |= putIfChanged(modelConfig, MODEL_ID, selection.modelId());
		changed |= putIfChanged(modelConfig, PROVIDER, selection.provider());
		if (!modelConfig.containsKey(MODE)) {
			String mode = selection.mode();
			modelConfig.put(MODE, mode == null || mode.isBlank() ? DEFAULT_MODE : mode);
			changed = true;
		}
		if (!modelConfig.containsKey(PARAMS)) {
			modelConfig.put(PARAMS, new ArrayList<>());
			changed = true;
		}
		if (!modelConfig.containsKey(VISION_CONFIG)) {
			Map<String, Object> visionConfig = new LinkedHashMap<>();
			visionConfig.put(ENABLE, false);
			visionConfig.put(PARAMS, new ArrayList<>());
			modelConfig.put(VISION_CONFIG, visionConfig);
			changed = true;
		}
		return changed;
	}

	// 逐个参数元素补 value_from：缺或为 null 的才补，已有的不动
	private static boolean normalizeParamList(Object rawList) {
		if (!(rawList instanceof List<?> list)) {
			return false;
		}
		boolean changed = false;
		for (Object element : list) {
			if (!(element instanceof Map<?, ?> map)) {
				continue;
			}
			@SuppressWarnings("unchecked")
			Map<String, Object> param = (Map<String, Object>) map;
			if (param.get(KEY_VALUE_FROM) != null) {
				continue;
			}
			param.put(KEY_VALUE_FROM, looksLikeReference(param.get(KEY_VALUE)) ? REFER : INPUT);
			changed = true;
		}
		return changed;
	}

	/**
	 * {@code value} 看起来是否是一条引用：字符串含 {@code ${} 定界符}，或是一条不带定界符的裸表达式。
	 * <p>
	 * 裸表达式 = 字符只来自 {@link #BARE_EXPRESSION} 的字符集<b>且含点号</b>（{@code Start_x.city} 这类写法
	 * admin 的 {@code getExpressionFromBracket} 也能接受）。定界符那一条不额外要求字符集——故意这样写：只要出现了
	 * {@code ${}，就说明作者的本意是引用，哪怕括号里写得不规范（那条留给校验器报出来）。
	 */
	private static boolean looksLikeReference(Object value) {
		if (!(value instanceof String text)) {
			return false;
		}
		if (text.contains("${")) {
			return true;
		}
		return BARE_EXPRESSION.matcher(text).matches() && text.indexOf('.') >= 0;
	}

	// 值本来就相等就什么都不写（幂等的前提）；写入返回 true
	private static boolean putIfChanged(Map<String, Object> map, String key, Object value) {
		if (Objects.equals(map.get(key), value)) {
			return false;
		}
		map.put(key, value);
		return true;
	}

	// 找 default 条目的下标；没有返回 -1
	private static int indexOfDefault(List<?> list) {
		for (int i = 0; i < list.size(); i++) {
			Object entry = list.get(i);
			if (entry instanceof Map<?, ?> map && DEFAULT_CONDITION_ID.equals(string(map.get("id")))) {
				return i;
			}
		}
		return -1;
	}

	// 把下标 index 处的条目移到列表最前面（其余条目保持相对顺序）
	@SuppressWarnings("unchecked")
	private static void moveToFront(List<?> list, int index) {
		List<Map<String, Object>> writable = (List<Map<String, Object>>) list;
		writable.add(0, writable.remove(index));
	}

	// 节点是否用选定模型（LLM / Classifier / ParameterExtractor）；未知类型按不用处理
	private static boolean usesSelectedModel(Map<String, Object> node) {
		AdminNodeTypes type = typeOf(node);
		return type != null && type.usesSelectedModel();
	}

	// 取出可写的 node_param（data.node_param 是 Map 时就用它本身，否则在 data 里建一个）
	@SuppressWarnings("unchecked")
	private static Map<String, Object> nodeParamForWrite(Map<String, Object> node) {
		Object rawData = node.get("data");
		if (!(rawData instanceof Map<?, ?> map)) {
			return null;
		}
		Map<String, Object> data = (Map<String, Object>) map;
		Object rawNodeParam = data.get("node_param");
		if (rawNodeParam instanceof Map<?, ?> nodeParam) {
			return (Map<String, Object>) nodeParam;
		}
		Map<String, Object> fresh = new LinkedHashMap<>();
		data.put("node_param", fresh);
		return fresh;
	}

	// 只读地取数据的两个容器；不存在时返回空映射（不建、不改）
	@SuppressWarnings("unchecked")
	private static Map<String, Object> dataOf(Map<String, Object> node) {
		Object raw = node.get("data");
		return raw instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> nodeParamOf(Map<String, Object> node) {
		Object raw = dataOf(node).get("node_param");
		return raw instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
	}

	private static AdminNodeTypes typeOf(Map<String, Object> node) {
		return AdminNodeTypes.fromCode(string(dataOf(node).get("type"))).orElse(null);
	}

	private static void addIfPresent(Set<String> set, String value) {
		if (value != null) {
			set.add(value);
		}
	}

	private static String nodeId(Map<String, Object> node) {
		return string(node.get("id"));
	}

	private static String string(Object value) {
		return value instanceof String text ? text : null;
	}

}
