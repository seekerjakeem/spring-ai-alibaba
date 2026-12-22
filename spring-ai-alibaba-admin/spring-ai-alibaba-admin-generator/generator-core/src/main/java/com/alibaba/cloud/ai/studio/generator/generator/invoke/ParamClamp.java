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
package com.alibaba.cloud.ai.studio.generator.generator.invoke;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 两次调用的模型参数钳制：Planner 与 Tool Router 的温度和 token 上限。两个方法都返回副本，不修改入参。
 *
 * <p>
 * 两个上限常量与 Dify 相同：Planner 缺省 16384，Tool Router 固定 256。
 *
 * @see runner.py:164-165 _PLANNER_DEFAULT_MAX_TOKENS / _TOOL_ROUTER_MAX_TOKENS
 */
public final class ParamClamp {

	/** Planner 调用在调用方没有指定 {@code max_tokens} 时注入的上限。 */
	private static final int PLANNER_DEFAULT_MAX_TOKENS = 16384;

	/** Tool Router 调用固定使用的 {@code max_tokens}。 */
	private static final int TOOL_ROUTER_MAX_TOKENS = 256;

	private ParamClamp() {
	}

	/**
	 * 钳制 Planner 的参数并返回副本。
	 *
	 * <p>
	 * Planner 只需要一个小而确定的计划：温度高于 0.5 时压回 0.2（计划只是一个小节点列表，发挥只会帮倒忙）；
	 * {@code max_tokens} 只在调用方<b>没有</b>指定时注入有界缺省值，显式给的值一律保留。
	 *
	 * <p>
	 * 逐句对应原版：
	 * <pre>
	 * out = dict(params)
	 * out.setdefault("temperature", 0.2)
	 * if "temperature" in out and isinstance(out["temperature"], (int, float)) and out["temperature"] &gt; 0.5:
	 *     out["temperature"] = 0.2
	 * if "max_tokens" not in out:
	 *     budget = 16384
	 *     if 模型公开的 schema 里有 max_tokens 规则 and 1 &lt;= rule.max &lt; budget: budget = int(rule.max)
	 *     out["max_tokens"] = budget
	 * </pre>
	 *
	 * <p>
	 * {@code Boolean} 算数值：Python 的 {@code bool} 是 {@code int} 的子类，{@code isinstance(True, (int, float))}
	 * 为真，所以 {@code temperature=True} 会被压成 0.2、{@code False} 原样保留；Java 的 {@code Boolean} 不是
	 * {@link Number}，必须单独处理。{@code NaN} 不大于 0.5，原样保留（与 Python 一致）；键存在但值为
	 * {@code null}、字符串、列表等非数值时也原样保留。
	 *
	 * <p>
	 * Dify 在这里自己查模型的公开 schema（{@code model_instance.get_model_schema()} 里 {@code max_tokens} 规则的
	 * 上限，查不到或不可用就用缺省值）。本模块把这一步留给调用方：{@code modelMaxTokens} 就是那个上限，
	 * 没有模型或 schema 不可用时传 {@code null}。
	 *
	 * @param params 调用方给的参数；{@code null} 视为空
	 * @param modelMaxTokens 模型公开的 {@code max_tokens} 上限；{@code null} 表示不可用
	 * @return 新的 {@link LinkedHashMap}：温度缺省补 0.2（高于 0.5 的压回 0.2）；{@code max_tokens} 缺省时为
	 * {@code modelMaxTokens} 的整数值（要求 {@code 1 &lt;= modelMaxTokens &lt; 16384}，向零截断）或 16384，总是 {@code Integer}
	 * @see runner.py:3663-3698 _clamp_for_planner
	 */
	public static Map<String, Object> clampForPlanner(Map<String, Object> params, Number modelMaxTokens) {
		Map<String, Object> out = copy(params);
		// setdefault：键不存在才补。键存在但值为 null 时要保留 null，所以不能用 putIfAbsent
		if (!out.containsKey("temperature")) {
			out.put("temperature", 0.2);
		}
		Double temperature = numericValue(out.get("temperature"));
		if (temperature != null && temperature > 0.5) {
			out.put("temperature", 0.2);
		}
		if (!out.containsKey("max_tokens")) {
			int budget = PLANNER_DEFAULT_MAX_TOKENS;
			if (modelMaxTokens != null) {
				double maximum = modelMaxTokens.doubleValue();
				if (1 <= maximum && maximum < budget) {
					// Python 的 int(maximum)：向零截断；这里 maximum >= 1，截断后不会小于 1
					budget = modelMaxTokens.intValue();
				}
			}
			out.put("max_tokens", budget);
		}
		return out;
	}

	/**
	 * 钳制 Tool Router（能力查询抽取）的参数并返回副本：温度固定 0.1，{@code max_tokens} 固定 256。
	 * @param params 调用方给的参数；{@code null} 视为空
	 * @return 新的 {@link LinkedHashMap}，{@code temperature} 为 {@code Double 0.1}，{@code max_tokens} 为 {@code Integer 256}
	 * @see runner.py:3701-3706 _clamp_for_tool_router
	 */
	public static Map<String, Object> clampForToolRouter(Map<String, Object> params) {
		Map<String, Object> out = copy(params);
		out.put("temperature", 0.1);
		out.put("max_tokens", TOOL_ROUTER_MAX_TOKENS);
		return out;
	}

	/** Python 的 {@code dict(params)}：保留插入顺序的浅拷贝。 */
	private static Map<String, Object> copy(Map<String, Object> params) {
		return params == null ? new LinkedHashMap<>() : new LinkedHashMap<>(params);
	}

	/**
	 * 按 Python 的 {@code isinstance(x, (int, float))} 取数值：{@code Number} 取 {@code doubleValue()}，
	 * {@code Boolean} 当作 1 / 0；其它类型（含 {@code null}）返回 {@code null}。
	 */
	private static Double numericValue(Object value) {
		if (value instanceof Boolean b) {
			return b ? 1.0 : 0.0;
		}
		if (value instanceof Number n) {
			return n.doubleValue();
		}
		return null;
	}

}
