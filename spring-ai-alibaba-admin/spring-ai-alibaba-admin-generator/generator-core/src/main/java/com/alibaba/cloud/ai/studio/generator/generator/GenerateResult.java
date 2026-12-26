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
package com.alibaba.cloud.ai.studio.generator.generator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 生成的最终结果信封：admin 工作流配置、应用名与图标、给用户看的说明，以及出错时的错误列表。
 *
 * <p>
 * 对应 Dify 的 {@code WorkflowGenerateResultDict}。成功时 {@code error} 为空串、{@code errors} 为空；失败时
 * {@code error} 是全部 {@code errors[].detail} 用 {@code "; "} 拼成的单行说明（Dify 的 {@code _errors_to_str}），
 * {@code errors} 则带着机器可读的错误码，并把错误落到具体节点上。
 *
 * <p>
 * <b>唯一的例外</b>是入口的边界守卫拒绝（指令超长）：上游那一支在控制器里直接拼响应
 * （generator.py:573-582），{@code error} 是 {@code "Instruction is too long"} 而不是 detail 的拼接；
 * 见 {@code WorkflowGenerator} 的 {@code rejectByGuard}。
 *
 * <p>
 * 与 Dify 的两处差别：图放在 {@code config} 里（admin 的 {@code {nodes, edges, global_config}}，不是 Dify 的
 * {@code graph} 与 {@code viewport}）；本类型是不可变的 record，{@link #withErrors} 返回新实例，不就地修改。
 *
 * @param config admin 工作流配置；Planner、空计划或 Builder 阶段失败时是 {@link #emptyConfig()} 的空骨架，
 * 结构校验失败时保留整张图
 * @param appName 应用名，来自 Planner 输出的 {@code app_name}；Planner 没给时为空串
 * @param icon 应用图标，来自 Planner 输出的 {@code icon}；Planner 没给时为空串
 * @param message 给用户看的说明，来自 Planner 输出的 {@code description}
 * @param error 全部 {@code errors[].detail} 用 {@code "; "} 拼成的说明；成功时为空串（边界守卫超长是例外，见类注释）
 * @param errors 结构化错误；成功时为空列表
 * @see types.py:188-212 WorkflowGenerateResultDict（core/workflow/generator）
 * @see runner.py:315-324 _empty_result
 * @see runner.py:327-334 _result_with_errors
 */
public record GenerateResult(Map<String, Object> config, String appName, String icon, String message, String error,
		List<GenerateError> errors) {

	/**
	 * 空的结果信封：空骨架配置、空的元数据与说明、没有错误（Dify 的 {@code _empty_result}，用于各种提前返回）。
	 * @return 新建的实例；其 {@code config} 是新的可变 Map
	 * @see runner.py:315-324 _empty_result
	 */
	public static GenerateResult empty() {
		return new GenerateResult(emptyConfig(), "", "", "", "", List.of());
	}

	/**
	 * 空骨架配置：{@code {"nodes": [], "edges": [], "global_config": 默认值}}。Planner、空计划或 Builder 阶段失败时，
	 * 结果信封里放的就是它。
	 *
	 * <p>
	 * 对应 Dify {@code _empty_result} 里 {@code graph} 的部分；Dify 的图还带 {@code viewport}，admin 的配置里没有这一项。
	 * @return 每次调用新建的、可变的 {@link LinkedHashMap}，调用方可以直接往里放节点和边
	 * @see runner.py:315-324 _empty_result
	 */
	public static Map<String, Object> emptyConfig() {
		Map<String, Object> config = new LinkedHashMap<>();
		config.put("nodes", new ArrayList<>());
		config.put("edges", new ArrayList<>());
		config.put("global_config", defaultGlobalConfig());
		return config;
	}

	/**
	 * 默认的 {@code global_config}：历史开关关着、最多 5 轮，会话变量为空（设计文档 §9.5，与 admin 引擎
	 * {@code WorkflowConfig.HistoryConfig} 的缺省值一致）。
	 * @return 每次调用新建的、可变的 {@link LinkedHashMap}，调用方可以直接往里塞会话变量
	 */
	public static Map<String, Object> defaultGlobalConfig() {
		Map<String, Object> history = new LinkedHashMap<>();
		history.put("history_switch", false);
		history.put("history_max_round", 5);
		Map<String, Object> variable = new LinkedHashMap<>();
		variable.put("conversation_params", new ArrayList<>());
		Map<String, Object> global = new LinkedHashMap<>();
		global.put("history_config", history);
		global.put("variable_config", variable);
		return global;
	}

	/**
	 * 带上错误列表的新实例，其余字段原样保留；{@code error} 是各条 {@code detail} 用 {@code "; "} 的拼接
	 * （Dify 的 {@code _errors_to_str}）。Dify 的 {@code _result_with_errors} 就地修改入参，这里返回新实例。
	 * @param errors 结构化错误，按输出顺序排列
	 * @return 新建的实例；{@code errors()} 是 {@code errors} 的不可修改副本
	 * @throws NullPointerException {@code errors} 为 {@code null} 或含 {@code null} 元素
	 * @see runner.py:310-312 _errors_to_str
	 * @see runner.py:327-334 _result_with_errors
	 */
	public GenerateResult withErrors(List<GenerateError> errors) {
		String joined = errors.stream().map(GenerateError::detail).collect(Collectors.joining("; "));
		return new GenerateResult(config, appName, icon, message, joined, List.copyOf(errors));
	}

	/**
	 * 转成输出用的 Map，键序为 {@code config}、{@code app_name}、{@code icon}、{@code message}、{@code error}、
	 * {@code errors}；键名与 Dify 的信封相同，只是图所在的键是 {@code config}。{@code errors} 里每一项是
	 * {@link GenerateError#toMap()}。
	 * @return 每次调用新建的 {@link LinkedHashMap}
	 */
	public Map<String, Object> toMap() {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("config", config);
		out.put("app_name", appName);
		out.put("icon", icon);
		out.put("message", message);
		out.put("error", error);
		out.put("errors", errors.stream().map(GenerateError::toMap).toList());
		return out;
	}

}
