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

import com.alibaba.cloud.ai.studio.generator.admin.AdminNodeTypes;
import com.alibaba.cloud.ai.studio.generator.generator.GenerateError;
import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogue;
import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogueEntry;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.StageSchemaException;
import com.alibaba.cloud.ai.studio.generator.generator.planner.PlanParsing;
import com.alibaba.cloud.ai.studio.generator.generator.text.PyText;

/**
 * 工具水合：给计划里选中的工具节点盖上<b>可信的</b>目录元数据（供应方身份、参数表、输出表），让模型选中的已安装
 * 工具不会变成"猜出来的"不可用节点配置。
 *
 * <p>
 * 移植自 Dify {@code _hydrate_tool_nodes}（runner.py:1613-1716）的 admin 适配。模型仍然拥有变量绑定，
 * 供应方身份、参数与输出 schema 是确定的目录数据。前置检查（{@code PlanParsing.plannedToolSelectorErrors}，
 * runner.py:1629-1631）在<b>任何图改动之前</b>把未解析的权威选择报成 {@code StageSchemaException}；
 * 生成阶段（任务 5/7 的流水线）把同一检查报成 {@code UNKNOWN_TOOL}，所以一个"换了个已安装工具"的结果不会
 * 冒充成功。
 *
 * <p>
 * <b>admin 的键映射</b>（计划 Step 1 的 admin 用例钉住；键名合法性见
 * {@code AdminNodeChecks.NODE_PARAM_KEYS}）：
 * <ul>
 * <li>MCP → {@code node_param = {server_code, server_name?, tool_name}}：{@code server_code} = 目录的
 * {@code providerName()}、{@code tool_name} = 目录的 {@code toolName()}、{@code server_name} 取
 * {@code extra["server_name"]}（只在其 truthy 时写）。</li>
 * <li>Plugin → {@code node_param = {plugin_id, tool_name, plugin_name, tool_id?}}：{@code plugin_id} = 目录的
 * {@code providerName()}、{@code plugin_name} = 目录的 {@code toolLabel()}、{@code tool_id} 取
 * {@code extra["tool_id"]}（只在其 truthy 时写）。</li>
 * <li>{@code input_params}：目录的 {@code parameters()} 非 {@code null} 时<b>按参数名过滤</b>——保留
 * {@code key} 在目录参数名集合里的项，其余（模型编造的 {@code bogus}）丢掉。Dify 用
 * {@code parameters[].name} 过滤 {@code tool_parameters}；admin 的参数表用 {@code key}，过滤的同样是
 * {@code input_params}。</li>
 * <li>{@code output_params}：目录的 {@code outputs()} 非 {@code null} 时整体换成目录的输出表。</li>
 * <li>{@code parameters()} 为 {@code null}（目录对这件工具没有参数信息）时，{@code input_params} 与
 * {@code output_params} <b>都不动</b>（Dify 的 {@code parameters or []} 语义在 admin 侧落成"未知则不动"）。</li>
 * </ul>
 *
 * <p>
 * <b>admin 没有对应物的 Dify 键，一律跳过</b>（补充说明 F）：
 * {@code provider_id} / {@code provider_type} / {@code tool_label} / {@code tool_description} /
 * {@code tool_node_version}（admin 的供应方身份只有 {@code server_code} / {@code plugin_id} 一族，没有
 * {@code provider_*} 键）、{@code plugin_unique_identifier}、{@code paramSchemas} / {@code params}
 * （admin 的参数 schema 就是 {@code input_params} 的条目本身，没有独立的 schema 与表单默认值映射）、
 * {@code tool_parameters} / {@code tool_configurations}（admin 的表单参数与 LLM 参数都在
 * {@code input_params} 里，没有 Dify 的两套绑定映射，也没有 {@code normalize_native_api_string_bindings}）、
 * {@code output_schema}（admin 的输出声明是 {@code output_params}）。
 *
 * <p>
 * {@code graph} <b>原地修改</b>（只改命中的节点）。
 *
 * @see runner.py:1613-1716 _hydrate_tool_nodes
 * @see runner.py:483-491 _find_planned_tool_entry
 * @see docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md
 */
public final class ToolHydrator {

	/**
	 * admin 的工具节点类型码集合（MCP / Plugin）——{@link #hydrate(Map, List, List)} 的默认值，
	 * 供任务 6 的直调用例使用。
	 *
	 * <p>
	 * 流水线（任务 7）走带 {@code toolNodeTypes} 参数的重载，传的是
	 * {@link com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine#toolNodeTypes()}——同一张
	 * 类型表也驱动 Builder 的目录段闸门，两处判断因此出自同一个来源。
	 */
	private static final Set<String> TOOL_NODE_TYPES = toolNodeTypes();

	private ToolHydrator() {
	}

	/**
	 * 水合图里的工具节点（工具类型取 admin 词表的 MCP / Plugin）。
	 * @param graph 内部形状的图（原地修改；{@code null} 原样返回）
	 * @param planNodes 计划节点；{@code null} 按空列表处理
	 * @param entries 已安装工具目录；{@code null} / 空目录直接返回（权威选择错误仍会先报出）
	 * @throws StageSchemaException 计划里有未解析的权威工具选择时（与 Dify 的 {@code _StageSchemaError} 同义）
	 */
	public static void hydrate(Map<String, Object> graph, List<Map<String, Object>> planNodes,
			List<ToolCatalogueEntry> entries) {
		hydrate(graph, planNodes, entries, TOOL_NODE_TYPES);
	}

	/**
	 * 水合图里的工具节点。
	 * @param graph 内部形状的图（原地修改；{@code null} 原样返回）
	 * @param planNodes 计划节点；{@code null} 按空列表处理
	 * @param entries 已安装工具目录；{@code null} / 空目录直接返回（权威选择错误仍会先报出）
	 * @param toolNodeTypes 工具节点的类型码集合（引擎事实，见 {@code WorkflowEngine#toolNodeTypes()}）
	 * @throws StageSchemaException 计划里有未解析的权威工具选择时（与 Dify 的 {@code _StageSchemaError} 同义）
	 * @see runner.py:1613-1716
	 */
	public static void hydrate(Map<String, Object> graph, List<Map<String, Object>> planNodes,
			List<ToolCatalogueEntry> entries, Set<String> toolNodeTypes) {
		List<Map<String, Object>> plan = planNodes == null ? List.of() : planNodes;
		List<ToolCatalogueEntry> catalogue = entries == null ? List.of() : entries;

		// ① 前置检查（runner.py:1629-1631）：未解析的权威选择在任何图改动之前就失败
		List<GenerateError> selectionErrors = PlanParsing.plannedToolSelectorErrors(plan, catalogue, toolNodeTypes);
		if (!selectionErrors.isEmpty()) {
			throw new StageSchemaException("Tool selection", selectionErrors.get(0).detail());
		}
		// ② 没有目录就没有可信数据（runner.py:1632-1633）
		if (catalogue.isEmpty() || graph == null) {
			return;
		}

		// ③ 计划里的工具节点，按 id 建索引（runner.py:1634-1638）
		Map<String, Map<String, Object>> plannedById = new LinkedHashMap<>();
		for (Map<String, Object> node : plan) {
			String id = PyText.strip(pyStr(node.get("id")));
			if (toolNodeTypes.contains(pyStr(node.get("node_type"))) && !id.isEmpty()) {
				plannedById.put(id, node);
			}
		}

		for (Map<String, Object> node : graphNodes(graph)) {
			Map<String, Object> planned = plannedById.get(pyStr(node.get("id")));
			if (planned == null) {
				continue;
			}
			if (!(node.get("data") instanceof Map<?, ?> rawData)) {
				continue;
			}
			Map<String, Object> data = asMap(rawData);
			ToolCatalogueEntry entry = plannedToolEntry(planned, catalogue);
			if (entry == null && !(planned.get("tool") instanceof Map)) {
				// 计划里没有结构化选择器：退回图里现有的身份字段（runner.py:1647-1653）。Dify 读的是节点 data
				// 上的 provider_id / provider_name / provider_type / tool_name；admin 的供应方身份住在
				// node_param 里（MCP 的 server_code、Plugin 的 plugin_id），因此改从 node_param 读同义的键。
				entry = ToolCatalogue.findToolEntry(catalogue, identityProviderOf(data), identityToolOf(data), null)
					.orElse(null);
			}
			if (entry == null) {
				continue;
			}
			applyEntry(node, data, entry);
		}
	}

	/**
	 * 计划节点选中的目录条目：有结构化选择器时走 {@code resolveToolEntry}（含散文回退），没有时同样走
	 * {@code resolve_tool_entry}（其 {@code selector=None} 分支就是按 purpose 的散文回退）。对应 Dify 的
	 * {@code _find_planned_tool_entry}（runner.py:483-491）。
	 * @param planned 计划节点
	 * @param entries 目录
	 * @return 目录条目；解析不到为空
	 */
	private static ToolCatalogueEntry plannedToolEntry(Map<String, Object> planned,
			List<ToolCatalogueEntry> entries) {
		Object tool = planned.get("tool");
		Map<String, Object> selector = tool instanceof Map<?, ?> map ? asMap(map) : null;
		return ToolCatalogue.resolveToolEntry(entries, selector, pyStr(planned.get("purpose"))).orElse(null);
	}

	/**
	 * 把目录条目写进节点的 {@code data}：供应方身份进 {@code node_param}，参数与输出按目录覆盖。
	 * @param node 图里的工具节点（原地修改）
	 * @param data 该节点的 {@code data}
	 * @param entry 目录条目
	 */
	private static void applyEntry(Map<String, Object> node, Map<String, Object> data, ToolCatalogueEntry entry) {
		Map<String, Object> nodeParam = data.get("node_param") instanceof Map<?, ?> rawParam
				? asMap(rawParam)
				: new LinkedHashMap<>();
		AdminNodeTypes nodeType = AdminNodeTypes.fromCode(pyStr(data.get("type"))).orElse(null);
		if (nodeType == AdminNodeTypes.MCP) {
			nodeParam.put("server_code", entry.providerName());
			putOrRemove(nodeParam, "server_name", extraString(entry, "server_name"));
			nodeParam.put("tool_name", entry.toolName());
		}
		else if (nodeType == AdminNodeTypes.PLUGIN) {
			nodeParam.put("plugin_id", entry.providerName());
			nodeParam.put("tool_name", entry.toolName());
			nodeParam.put("plugin_name", entry.toolLabel());
			putOrRemove(nodeParam, "tool_id", extraString(entry, "tool_id"));
		}
		data.put("node_param", nodeParam);

		if (entry.parameters() == null) {
			// 目录对这件工具没有参数信息：入参与输出都不动（补充说明 F）
			return;
		}
		Set<String> parameterKeys = new LinkedHashSet<>();
		for (Map<String, Object> parameter : entry.parameters()) {
			String key = pyStr(parameter.get("key"));
			if (!key.isEmpty()) {
				parameterKeys.add(key);
			}
		}
		List<Object> inputParams = new ArrayList<>();
		if (data.get("input_params") instanceof List<?> rawInputs) {
			for (Object item : rawInputs) {
				if (item instanceof Map<?, ?> param && parameterKeys.contains(pyStr(asMap(param).get("key")))) {
					inputParams.add(item);
				}
			}
		}
		data.put("input_params", inputParams);
		if (entry.outputs() != null) {
			List<Object> outputParams = new ArrayList<>();
			for (Map<String, Object> output : entry.outputs()) {
				outputParams.add(new LinkedHashMap<>(output));
			}
			data.put("output_params", outputParams);
		}
	}

	/**
	 * 图节点现有的供应方身份（Dify 读 {@code data.provider_id} / {@code data.provider_name}；admin 的等价物是
	 * {@code node_param} 的 MCP {@code server_code} / Plugin {@code plugin_id}），都没有时退回 Dify 的两个键。
	 */
	private static String identityProviderOf(Map<String, Object> data) {
		Map<String, Object> nodeParam = data.get("node_param") instanceof Map<?, ?> rawParam ? asMap(rawParam) : null;
		if (nodeParam != null) {
			Object value = firstTruthy(nodeParam.get("server_code"), nodeParam.get("plugin_id"));
			if (isTruthy(value)) {
				return String.valueOf(value);
			}
		}
		return pyStr(firstTruthy(data.get("provider_id"), data.get("provider_name")));
	}

	/** 图节点现有的工具名：admin 在 {@code node_param.tool_name}，Dify 在 {@code data.tool_name}。 */
	private static String identityToolOf(Map<String, Object> data) {
		Map<String, Object> nodeParam = data.get("node_param") instanceof Map<?, ?> rawParam ? asMap(rawParam) : null;
		if (nodeParam != null && isTruthy(nodeParam.get("tool_name"))) {
			return String.valueOf(nodeParam.get("tool_name"));
		}
		return pyStr(data.get("tool_name"));
	}

	/** 目录条目 {@code extra[key]} 的字符串值；缺失或非 truthy 时给空串。 */
	private static String extraString(ToolCatalogueEntry entry, String key) {
		Object value = entry.extra() == null ? null : entry.extra().get(key);
		return isTruthy(value) ? String.valueOf(value) : "";
	}

	/**
	 * 可选身份键的写法（计划 Step 1 的"有则写"）：值非空才写进 {@code node_param}；为空时把同名的旧键移除
	 * （对应 Dify {@code _hydrate_tool_nodes} 对缺失值 {@code data.pop(field, None)} 的清理意图，
	 * runner.py:1668-1673——避免模型猜的旧值留在节点上）。
	 */
	private static void putOrRemove(Map<String, Object> nodeParam, String key, String value) {
		if (value.isEmpty()) {
			nodeParam.remove(key);
		}
		else {
			nodeParam.put(key, value);
		}
	}

	/** 图的节点列表；{@code nodes} 不是列表时按空列表处理。 */
	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> graphNodes(Map<String, Object> graph) {
		Object nodes = graph.get("nodes");
		if (!(nodes instanceof List<?> list)) {
			return List.of();
		}
		return (List<Map<String, Object>>) list;
	}

	/** admin 的工具节点类型码集合（MCP / Plugin），取自 {@link AdminNodeTypes#toolNode()}。 */
	private static Set<String> toolNodeTypes() {
		Set<String> out = new LinkedHashSet<>();
		for (AdminNodeTypes type : AdminNodeTypes.values()) {
			if (type.toolNode()) {
				out.add(type.code());
			}
		}
		return java.util.Collections.unmodifiableSet(out);
	}

	/** Python {@code str(x or "")}：{@code null} 归空串。 */
	private static String pyStr(Object value) {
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

	@SuppressWarnings("unchecked")
	private static Map<String, Object> asMap(Map<?, ?> map) {
		return (Map<String, Object>) map;
	}

}
