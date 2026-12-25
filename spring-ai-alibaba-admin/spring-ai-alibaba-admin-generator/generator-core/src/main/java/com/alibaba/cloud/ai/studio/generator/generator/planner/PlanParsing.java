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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.alibaba.cloud.ai.studio.generator.generator.ErrorCode;
import com.alibaba.cloud.ai.studio.generator.generator.GenerateError;
import com.alibaba.cloud.ai.studio.generator.generator.PlanEvent;
import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogue;
import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogueEntry;
import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;
import com.alibaba.cloud.ai.studio.generator.generator.text.PyText;

/**
 * Planner 结果（plan JSON）在交给下游前的解析与整形：计划事件、入口输入、计划边、计划里声明节点输出名的
 * 防御性解析，以及计划内工具选择器的权威性检查。全部只读（不改入参）；输入直接来自 LLM，任何形状都不保证。
 *
 * <p>
 * Dify 侧的 {@code logger.debug} 诊断（丢弃形状不合法的值时记一条）不在本移植里：本模块日志只到 INFO
 * （设计文档 §14），且那些消息夹带计划原文的形状，落进产品日志没有收益。
 *
 * @see dify/api/services/workflow_generation/runner.py:392-420 _build_plan_event
 * @see dify/api/services/workflow_generation/runner.py:423-480 _parse_node_outputs
 * @see dify/api/services/workflow_generation/runner.py:493-533 _planned_tool_selector_errors
 * @see dify/api/services/workflow_generation/runner.py:819-829 plan_edges / start_inputs
 */
public final class PlanParsing {

	/**
	 * 声明输出名的可引用语法（Dify 的 {@code _DECLARED_OUTPUT_NAME_RE}，runner.py:240-241）：运行时选择器的
	 * 单段语法 {@code [a-zA-Z_][a-zA-Z0-9_]{0,29}}。连字符、空格、点或数字起头都会让名字对运行时不可见；
	 * 30 字符上限兼作对失控 LLM 载荷的合理性封顶。
	 * @see runner.py:240-241 _DECLARED_OUTPUT_NAME_RE
	 */
	private static final Pattern DECLARED_OUTPUT_NAME_RE = Pattern.compile("[a-zA-Z_][a-zA-Z0-9_]{0,29}");

	private PlanParsing() {
	}

	/**
	 * 计划里的节点列表：{@code nodes} 是列表就<b>原样返回</b>（同一个对象），否则空列表。
	 *
	 * <p>
	 * 对应 Dify 的 {@code plan_nodes = cast(list[dict], plan.get("nodes", []))}（runner.py:799——Python 侧
	 * 只 cast 不过滤）；Dify 的 {@code if not plan_nodes} 空检查由调用方（流水线装配）做，那里把空列表报成
	 * {@code EMPTY_PLAN}。
	 * @param plan Planner 返回的计划
	 * @return {@code plan["nodes"]}（原对象）或空列表
	 * @see runner.py:799 plan_nodes 的取法
	 */
	public static List<Map<String, Object>> planNodes(Map<String, Object> plan) {
		if (plan.get("nodes") instanceof List<?> nodes) {
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> casted = (List<Map<String, Object>>) (List<?>) nodes;
			return casted;
		}
		return List.of();
	}

	/**
	 * 计划边：{@code edges} 里的 dict 项原样保留，其余丢掉（Dify 的列表推导）。
	 * {@code edges} 不是列表（含缺失）时为空——对应 Python 的 {@code plan.get("edges") or []} 的空值分支；
	 * 非列表的真值（数字等）在 Python 侧会直接迭代异常，JSON 计划里不出现，这里按空处理。
	 * @param plan Planner 返回的计划
	 * @return 计划边（新列表，元素是原 dict 对象）
	 * @see runner.py:819-824 plan_edges
	 */
	public static List<Map<String, Object>> planEdges(Map<String, Object> plan) {
		List<Map<String, Object>> out = new ArrayList<>();
		if (plan.get("edges") instanceof List<?> edges) {
			for (Object edge : edges) {
				if (edge instanceof Map) {
					@SuppressWarnings("unchecked")
					Map<String, Object> casted = (Map<String, Object>) edge;
					out.add(casted);
				}
			}
		}
		return out;
	}

	/**
	 * Planner 声明的入口输入：{@code start_inputs} 里的 dict 项且 {@code variable} 去首尾空白后非空。
	 *
	 * <p>
	 * 下游 builder 用它们填 start 节点的用户输入声明，让 {@code {#start.<var>#}} 引用在运行时能解析。
	 * 可选字段——旧提示词的计划没有它，得空列表，行为与此键存在之前完全一样（引用由后处理的行走器自动修）。
	 * @param plan Planner 返回的计划
	 * @return 入口输入声明（新列表，元素是原 dict 对象）
	 * @see runner.py:825-829 start_inputs
	 */
	public static List<Map<String, Object>> startInputs(Map<String, Object> plan) {
		List<Map<String, Object>> out = new ArrayList<>();
		if (plan.get("start_inputs") instanceof List<?> items) {
			for (Object item : items) {
				if (!(item instanceof Map)) {
					continue;
				}
				@SuppressWarnings("unchecked")
				Map<String, Object> entry = (Map<String, Object>) item;
				if (!PyText.strip(pyOrEmpty(entry.get("variable"))).isEmpty()) {
					out.add(entry);
				}
			}
		}
		return out;
	}

	/**
	 * 计划事件：较慢的 builder 开跑之前发给前端的 plan 摘要——标题、说明、应用名、图标，加上只带
	 * {@code label} / {@code node_type} / {@code purpose} 三个字段的节点列表与入口输入。
	 *
	 * <p>
	 * 节点字段防御性取值：planner schema 只保证 {@code node_type} 在场，简短的计划里 {@code label} /
	 * {@code purpose} 可能缺，缺了补空串。{@code app_name} 与 {@code icon} 去首尾空白（Dify 的 {@code .strip()}），
	 * {@code title} / {@code description} 不去。与 Dify 的差异：事件不带 {@code mode}（admin 不做
	 * advanced-chat，见 {@link PlanEvent}）。
	 * @param plan Planner 返回的计划
	 * @param planNodes 计划节点（{@link #planNodes} 的产物）
	 * @param startInputs 入口输入（{@link #startInputs} 的产物），事件里原样携带
	 * @return 计划事件
	 * @see runner.py:392-420 _build_plan_event
	 */
	public static PlanEvent buildPlanEvent(Map<String, Object> plan, List<Map<String, Object>> planNodes,
			List<Map<String, Object>> startInputs) {
		List<Map<String, Object>> nodes = new ArrayList<>();
		for (Map<String, Object> node : planNodes) {
			Map<String, Object> shaped = new LinkedHashMap<>();
			shaped.put("label", pyOrEmpty(node.get("label")));
			shaped.put("node_type", pyOrEmpty(node.get("node_type")));
			shaped.put("purpose", pyOrEmpty(node.get("purpose")));
			nodes.add(shaped);
		}
		return new PlanEvent(pyOrEmpty(plan.get("title")), pyOrEmpty(plan.get("description")),
				PyText.strip(pyOrEmpty(plan.get("app_name"))), PyText.strip(pyOrEmpty(plan.get("icon"))), nodes,
				startInputs);
	}

	/**
	 * 规整 Planner 可选的 {@code node_outputs} 声明。
	 *
	 * <p>
	 * 值直接来自 LLM，形状毫无保证：凡是形状不是 {@code {"<node id>": ["<name>", …]}} 且名字满足
	 * {@link #DECLARED_OUTPUT_NAME_RE} 的，一律丢弃而不是相信（也不报错）；整个键是可选的——没有它的计划
	 * 退化为它出现之前的行为（每个孤立的节点 builder 自己猜生产者的输出名）。
	 *
	 * <p>
	 * 声明还限定在 {@link WorkflowEngine#declarableOutputNodeTypes()} 里（Dify 的
	 * {@code _DECLARABLE_OUTPUT_NODE_TYPES}）：agent 计划只带 node_type，名字只是"建议的承诺"，不是
	 * 原生身份或真实输出的证明；其余类型的输出由引擎固定，在某一种上采纳声明会把消费者指到一个
	 * 引擎根本不暴露的名字上（比如 http-request 节点"声明" {@code response}）。
	 *
	 * <p>
	 * 逐条规则照搬源码：键与名字都按 Python {@code str.strip} 归一（计划节点 id 带空格也能对上自己的声明）；
	 * 名字先过滤可引用语法、再 {@code dict.fromkeys} 式去重且保留 Planner 的顺序；清洗后为空的节点不进结果。
	 * @param raw 计划里的 {@code node_outputs} 原值；任意 JSON 值
	 * @param planNodes 计划节点（{@link #planNodes} 的产物）
	 * @param engine 引擎事实；可声明输出的类型词表取 {@link WorkflowEngine#declarableOutputNodeTypes()}
	 * @return 节点 id → 输出名列表（保持键序）；没有可用声明为空映射
	 * @see runner.py:423-480 _parse_node_outputs
	 */
	public static Map<String, List<String>> parseNodeOutputs(Object raw, List<Map<String, Object>> planNodes,
			WorkflowEngine engine) {
		Map<String, List<String>> parsed = new LinkedHashMap<>();
		if (!(raw instanceof Map<?, ?> rawMap)) {
			return parsed;
		}
		Set<String> declarableIds = new HashSet<>();
		Set<String> declarableTypes = engine.declarableOutputNodeTypes();
		for (Object item : planNodes) {
			// Dify: `if isinstance(node, dict) and ...`——非 dict 的计划节点整条跳过
			if (!(item instanceof Map<?, ?> node)) {
				continue;
			}
			if (declarableTypes.contains(PyText.strip(pyOrEmpty(node.get("node_type"))))) {
				String id = PyText.strip(pyOrEmpty(node.get("id")));
				if (!id.isEmpty()) {
					declarableIds.add(id);
				}
			}
		}
		for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
			String key = entry.getKey() instanceof String text ? PyText.strip(text) : "";
			if (!declarableIds.contains(key)) {
				continue;
			}
			if (!(entry.getValue() instanceof List<?> names)) {
				continue;
			}
			// 名字先 strip、再按可引用语法 fullmatch；过滤后的名字是 strip 后的
			List<String> usable = new ArrayList<>();
			for (Object name : names) {
				if (name instanceof String text) {
					String stripped = PyText.strip(text);
					if (DECLARED_OUTPUT_NAME_RE.matcher(stripped).matches()) {
						usable.add(stripped);
					}
				}
			}
			// dict.fromkeys 式去重：保留 Planner 的顺序，重复的名字不会再在每个 builder 提示词里重复出现
			List<String> cleaned = usable.stream().distinct().toList();
			if (!cleaned.isEmpty()) {
				parsed.put(key, cleaned);
			}
		}
		return parsed;
	}

	/**
	 * 计划内的 Tool 节点如果给出了"权威"的 {@code tool} 选择器，必须在目录里精确解析；解析不出就先报
	 * {@code UNKNOWN_TOOL}，不让生成或水合继续。检查不改计划、不改图、无 I/O。
	 *
	 * <p>
	 * 哪些类型算"Tool 节点"是引擎词表：Dify 比较 {@code node_type == BuiltinNodeTypes.TOOL}（字面
	 * {@code "tool"}），admin 是 MCP / Plugin 两种——由调用方传 {@code toolNodeTypes}（Dify 的测试引擎给
	 * {@code {"tool"}}，admin 给 {@code {"MCP", "Plugin"}}），本泛型代码不写死任何一方的类型名
	 * （控制者补充 B 节）。计划签名原本没有这个参数：{@code WorkflowEngine} 接口在本任务里不动，
	 * 也没有"工具节点类型"的查询方法，参数从调用方注入是保持无写死的最小改动。
	 *
	 * <p>
	 * 逐条规则照搬源码：给了 {@code provider_type}（或同名的原生身份对在目录里超过一种类型）的选择器是
	 * <b>权威</b>的——结构化字段必须自己解析成功，散文回退救不了它们；给了畸形或空白类型的同样算未解析，
	 * 即使散文里提了唯一的工具。一般/无选择器的计划与唯一匹配的旧式散文回退仍留给 builder 去挑。
	 * @param planNodes 计划节点（{@link #planNodes} 的产物）
	 * @param entries 已安装工具目录
	 * @param toolNodeTypes 该引擎里"工具节点"的类型码集合
	 * @return 未解析权威身份的结构化错误（可能为空）
	 * @see runner.py:493-533 _planned_tool_selector_errors
	 */
	public static List<GenerateError> plannedToolSelectorErrors(List<Map<String, Object>> planNodes,
			List<ToolCatalogueEntry> entries, Set<String> toolNodeTypes) {
		List<GenerateError> errors = new ArrayList<>();
		if (planNodes == null) {
			return errors;
		}
		for (Map<String, Object> node : planNodes) {
			if (!toolNodeTypes.contains(node.get("node_type")) || !(node.get("tool") instanceof Map<?, ?> tool)) {
				continue;
			}
			// Python: str(selector.get("provider_id") or selector.get("provider_name") or "").strip()
			String provider = PyText.strip(pyOrEmpty(firstTruthy(tool.get("provider_id"), tool.get("provider_name"))));
			String name = PyText.strip(pyOrEmpty(tool.get("tool_name")));
			Set<String> nativeTypes = new HashSet<>();
			for (ToolCatalogueEntry entry : entries) {
				if (entry.providerName().equals(provider) && entry.toolName().equals(name)) {
					nativeTypes.add(entry.providerType());
				}
			}
			boolean hasType = tool.containsKey("provider_type");
			Object rawType = tool.get("provider_type");
			boolean validType = !hasType || (rawType instanceof String text && !PyText.strip(text).isEmpty());
			String providerType = rawType instanceof String text ? PyText.strip(text) : null;
			// 权威校验必须解析结构化字段本身：一般解析器（resolveToolEntry）可以为旧式选择器走散文，
			// 那定不下"精确选了哪一个"
			ToolCatalogueEntry found = validType ? ToolCatalogue.findToolEntry(entries, provider, name, providerType).orElse(null)
					: null;
			boolean authoritative = hasType || nativeTypes.size() > 1;
			if (authoritative && found == null) {
				errors.add(GenerateError.of(ErrorCode.UNKNOWN_TOOL,
						"Planned Tool identity is unavailable or ambiguous; select an exact installed provider type.",
						pyOrEmpty(node.get("id"))));
			}
		}
		return errors;
	}

	/** Python 的 {@code a or b}（两元）：第一个 truthy 的值，全 falsy 时 {@code null}。 */
	private static Object firstTruthy(Object a, Object b) {
		return truthy(a) ? a : truthy(b) ? b : null;
	}

	/** Python 真值的最小子集（计划 JSON 的字段判空够用）：{@code null}、空串、空容器、数值 0 为假。 */
	private static boolean truthy(Object value) {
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
			return number.doubleValue() != 0.0 || Double.isNaN(number.doubleValue());
		}
		return value != null;
	}

	/** Python {@code str(x)} 的近似：{@code null} → {@code ""}，Boolean → True / False，其余 {@link String#valueOf}。 */
	private static String pyStr(Object value) {
		if (value == null) {
			return "";
		}
		if (value instanceof String text) {
			return text;
		}
		if (value instanceof Boolean flag) {
			return flag ? "True" : "False";
		}
		return String.valueOf(value);
	}

	/** {@code str(x or "")}：falsy 归空串，truthy 转 {@link #pyStr}。 */
	private static String pyOrEmpty(Object value) {
		return pyStr(firstTruthy(value, ""));
	}

}
