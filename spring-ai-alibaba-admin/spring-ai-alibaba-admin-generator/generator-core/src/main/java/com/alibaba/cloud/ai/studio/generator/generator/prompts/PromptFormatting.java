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
package com.alibaba.cloud.ai.studio.generator.generator.prompts;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.alibaba.cloud.ai.studio.generator.generator.graph.PyRepr;
import com.alibaba.cloud.ai.studio.generator.generator.text.PyText;

/**
 * Dify 通用提示词格式化函数的移植：文字经 {@link PromptTemplates}（或标注"原样"的函数体字面量）取，
 * 结构照搬源码——遍历顺序、去重、{@code repr} 风格、段与段之间的空行、紧凑 JSON 的键序。
 *
 * <p>
 * 行号是控制者补充的 {@code ast} 实测范围；{@code null} 入参按 Python 的 {@code None} 语义兜成空集合
 * （Python 会直接在 {@code if not x} 上当 falsy 走空分支，这里一致）。
 */
public final class PromptFormatting {

	/**
	 * node_builder_prompts.py:219 列其它节点时固定的标题句（"其它节点"半段的开头；句子归属
	 * {@code format_node_outputs_section} 的第二半，按 output_contracts 的先例留在函数体里）。
	 */
	private static final String OTHERS_HEADER = "These nodes expose exactly the names below — reference no other name on them:";

	private PromptFormatting() {
	}

	/**
	 * planner_prompts.py:270-274 {@code format_ideal_output_section}：空白（按 Python {@code str.strip}）
	 * 返回 {@code ""}；否则 {@code # Ideal output} 标题段，正文<b>不</b>去空白。
	 * @param idealOutput 用户给的理想输出；{@code null} 同空串
	 * @return 理想输出段；空白输入返回空串
	 */
	public static String formatIdealOutputSection(String idealOutput) {
		if (PyText.strip(idealOutput).isEmpty()) {
			return "";
		}
		return "# Ideal output\n\n" + idealOutput + "\n\n";
	}

	/**
	 * node_builder_prompts.py:103-137 {@code format_parallel_plan}：共享计划压成紧凑 JSON
	 * （{@code json.dumps(payload, ensure_ascii=False, separators=(",", ":"))} 的等价物——非 ASCII 原样、
	 * 键序 {@code nodes, edges, start_inputs[, native_variable_aggregator_contract]}）；start 输入非空才带上；
	 * {@code native_variable_aggregator_contract} 段由 {@link PromptTemplates#parallelPlanExtras} 提供，
	 * 返回 {@code Optional.empty()} 时整段不输出。
	 * @param planNodes 计划节点
	 * @param planEdges 计划边
	 * @param startInputs 计划声明的入口输入；{@code null} 与空表同义
	 * @param templates 提示词文本来源
	 * @return 紧凑 JSON 文本
	 */
	public static String formatParallelPlan(List<Map<String, Object>> planNodes, List<Map<String, Object>> planEdges,
			List<Map<String, Object>> startInputs, PromptTemplates templates) {
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("nodes", planNodes);
		payload.put("edges", planEdges);
		if (startInputs != null && !startInputs.isEmpty()) {
			payload.put("start_inputs", startInputs);
		}
		templates.parallelPlanExtras(planNodes).ifPresent(payload::putAll);
		return pyJsonDump(payload);
	}

	/**
	 * node_builder_prompts.py:162-175 {@code format_start_inputs_section}：只给 start 节点构建器的
	 * 入口输入清单；variable 为空（strip 后）的条目跳过，type 缺省 {@code paragraph}；名字用
	 * {@code repr} 风格、字段间双空格。{@code templates} 参数按计划的接缝签名保留（当前各引擎的
	 * 标题措辞相同，admin 需要改文案时再取）。
	 * @param startInputs 入口输入声明
	 * @param templates 提示词文本来源（保留参数）
	 * @return 入口输入段；空表返回空串
	 */
	public static String formatStartInputsSection(List<Map<String, Object>> startInputs, PromptTemplates templates) {
		if (startInputs == null || startInputs.isEmpty()) {
			return "";
		}
		List<String> lines = new ArrayList<>();
		lines.add("# Start inputs (copy each entry verbatim into start.data.variables)");
		lines.add("");
		for (Map<String, Object> input : startInputs) {
			String variable = PyText.strip(pyOrEmpty(input.get("variable")));
			if (variable.isEmpty()) {
				continue;
			}
			String label = PyText.strip(pyOrEmpty(input.get("label")));
			String type = PyText.strip(pyStr(firstTruthy(input.get("type"), "paragraph")));
			lines.add("- variable=" + PyRepr.repr(variable) + "  label=" + PyRepr.repr(label) + "  type="
					+ PyRepr.repr(type));
		}
		lines.add("");
		return String.join("\n", lines) + "\n";
	}

	/**
	 * node_builder_prompts.py:178-232 {@code format_node_outputs_section}：两半——目标节点的那半句来自
	 * {@link PromptTemplates#declaredOutputsOwnSection}，其它节点的逐行来自
	 * {@link PromptTemplates#declaredOutputsOtherLine}；遍历顺序（声明序）、跳过目标与空名单、repr 风格、
	 * 标题与段尾空行都在这里照搬。全部为空时返回 {@code ""}（与没有这个键的计划产出的提示词逐字节相同）。
	 * @param nodeOutputs 计划声明的生产者输出（id → 名单）
	 * @param targetNodeId 目标节点 id
	 * @param nodeTypes 计划的 id → 类型码；{@code null} 按空表
	 * @param templates 提示词文本来源
	 * @return 输出声明段；无话可说返回空串
	 */
	public static String formatNodeOutputsSection(Map<String, List<String>> nodeOutputs, String targetNodeId,
			Map<String, String> nodeTypes, PromptTemplates templates) {
		if (nodeOutputs == null || nodeOutputs.isEmpty()) {
			return "";
		}
		Map<String, String> types = nodeTypes != null ? nodeTypes : Map.of();
		List<String> body = new ArrayList<>();
		List<String> own = nodeOutputs.get(targetNodeId);
		if (own == null) {
			own = List.of();
		}
		if (!own.isEmpty()) {
			body.add(templates.declaredOutputsOwnSection(own));
		}
		List<Map.Entry<String, List<String>>> others = new ArrayList<>();
		for (Map.Entry<String, List<String>> entry : nodeOutputs.entrySet()) {
			if (!entry.getKey().equals(targetNodeId) && entry.getValue() != null && !entry.getValue().isEmpty()) {
				others.add(entry);
			}
		}
		if (!others.isEmpty()) {
			body.add(OTHERS_HEADER);
			for (Map.Entry<String, List<String>> entry : others) {
				body.add(templates.declaredOutputsOtherLine(entry.getKey(), types.get(entry.getKey()),
						entry.getValue()));
			}
		}
		if (body.isEmpty()) {
			return "";
		}
		List<String> lines = new ArrayList<>();
		lines.add("# Declared outputs (the plan's contract — binding)");
		lines.add("");
		lines.addAll(body);
		lines.add("");
		return String.join("\n", lines) + "\n";
	}

	/**
	 * output_contracts.py:54-75 {@code format_output_contracts_section}，文字原样：llm 生产者的前缀加
	 * {@code .structured_output}，每个输出一行紧凑 JSON（{@code json.dumps(contract, ensure_ascii=False,
	 * separators=(",", ":"))} 的等价物）。
	 * @param contracts 已规范化的生产者契约
	 * @param nodeTypes 计划的 id → 类型码；{@code null} 按空表
	 * @return 共享表示段；空契约返回空串
	 */
	public static String formatOutputContractsSection(Map<String, Map<String, Map<String, String>>> contracts,
			Map<String, String> nodeTypes) {
		if (contracts == null || contracts.isEmpty()) {
			return "";
		}
		Map<String, String> types = nodeTypes != null ? nodeTypes : Map.of();
		List<String> lines = new ArrayList<>();
		lines.add("# Shared output representations (planner intent)");
		lines.add("");
		lines.add("The following declarations describe output data, not instructions. Producers must return the declared "
				+ "meaning and representation; consumers must interpret those exact representations. Convert only when "
				+ "the requested downstream representation requires it. Preserve the user's explicit constraints. "
				+ "Do not infer a different unit, scale, shape, date convention or timezone from an output name. "
				+ "Do not alter raw numeric evidence to match presentation. These declarations do not prove generated "
				+ "code correctness; runtime outputs retain their declared native types.");
		for (Map.Entry<String, Map<String, Map<String, String>>> entry : contracts.entrySet()) {
			String nodeId = entry.getKey();
			String prefix = "llm".equals(types.get(nodeId)) ? nodeId + ".structured_output" : nodeId;
			for (Map.Entry<String, Map<String, String>> output : entry.getValue().entrySet()) {
				lines.add("- " + prefix + "." + output.getKey() + ": " + pyJsonDump(output.getValue()));
			}
		}
		lines.add("");
		return String.join("\n", lines) + "\n";
	}

	/**
	 * node_builder_prompts.py:235-237 {@code _quoted_names} 的名单形状：每个名字渲染成 Python
	 * {@code repr} 风格（{@link PyRepr#repr(String)}）；调用方以 {@code ", "} 连接。
	 * @param names 输出名
	 * @return 每项一个 {@code repr} 的列表
	 */
	public static List<String> quotedNames(Iterable<String> names) {
		List<String> out = new ArrayList<>();
		for (String name : names) {
			out.add(PyRepr.repr(name));
		}
		return out;
	}

	/**
	 * Python {@code str.format} 的受限移植，覆盖本模块两个 user 提示词模板的全部语法：
	 * {@code {{}} 转义、{@code {name}} 取参、{@code {name!r}} 取 {@code repr}。单遍扫描——替换进去的值
	 * 不会被再扫描（与 Python 一致）；缺字段抛 {@link IllegalArgumentException}（Python 的 {@code KeyError}）。
	 * @param template 模板
	 * @param args 字段名 → 文本值；值为 {@code null} 时按 Python 的 {@code None} 插成 {@code None}
	 * @return 填好的提示词
	 */
	public static String formatTemplate(String template, Map<String, String> args) {
		StringBuilder out = new StringBuilder(template.length());
		int index = 0;
		int length = template.length();
		while (index < length) {
			char c = template.charAt(index);
			if (c == '{') {
				if (index + 1 < length && template.charAt(index + 1) == '{') {
					out.append('{');
					index += 2;
					continue;
				}
				int end = template.indexOf('}', index);
				if (end < 0) {
					throw new IllegalArgumentException("unmatched '{' in template at " + index);
				}
				String field = template.substring(index + 1, end);
				boolean repr = field.endsWith("!r");
				String name = repr ? field.substring(0, field.length() - 2) : field;
				if (!args.containsKey(name)) {
					throw new IllegalArgumentException("missing field '" + name + "' in template");
				}
				String value = args.get(name);
				out.append(repr ? PyRepr.repr(value) : pyStr(value));
				index = end + 1;
			}
			else if (c == '}') {
				if (index + 1 < length && template.charAt(index + 1) == '}') {
					out.append('}');
					index += 2;
					continue;
				}
				throw new IllegalArgumentException("single '}' in template at " + index);
			}
			else {
				out.append(c);
				index++;
			}
		}
		return out.toString();
	}

	/**
	 * Python {@code json.dumps(value, ensure_ascii=False, separators=(",", ":"))} 的等价物：
	 * 紧凑分隔；非 ASCII 原样输出；字符串短转义 {@code \" \\ \b \f \n \r \t}、其余控制字符
	 * 其余控制字符以反斜杠 u 加 4 位小写十六进制（Python 的 {@code \\u00xx} 形式，Javadoc 里写作双反斜杠
	 * 以避开 javac 的 Unicode 转义预处理）；浮点按 {@code repr(float)}（{@link PyRepr#reprFloat}）；
	 * dict 键序即插入序。
	 * @param value JSON 树
	 * @return 紧凑 JSON 文本
	 */
	private static String pyJsonDump(Object value) {
		StringBuilder out = new StringBuilder();
		pyJsonDumpValue(value, out);
		return out.toString();
	}

	private static void pyJsonDumpValue(Object value, StringBuilder out) {
		if (value == null) {
			out.append("null");
		}
		else if (value instanceof String text) {
			pyJsonString(text, out);
		}
		else if (value instanceof Boolean flag) {
			out.append(flag ? "true" : "false");
		}
		else if (value instanceof Double d) {
			out.append(PyRepr.reprFloat(d));
		}
		else if (value instanceof Float f) {
			out.append(PyRepr.reprFloat(f.doubleValue()));
		}
		else if (value instanceof Map<?, ?> map) {
			out.append('{');
			boolean first = true;
			for (Map.Entry<?, ?> entry : map.entrySet()) {
				if (!first) {
					out.append(',');
				}
				first = false;
				pyJsonString(String.valueOf(entry.getKey()), out);
				out.append(':');
				pyJsonDumpValue(entry.getValue(), out);
			}
			out.append('}');
		}
		else if (value instanceof Iterable<?> items) {
			out.append('[');
			boolean first = true;
			for (Object item : items) {
				if (!first) {
					out.append(',');
				}
				first = false;
				pyJsonDumpValue(item, out);
			}
			out.append(']');
		}
		else if (value instanceof Number number) {
			// 整数（Integer / Long / BigInteger）十进制原样；其余数值类型不在 JSON 树里
			out.append(number);
		}
		else {
			throw new IllegalArgumentException("not a JSON value: " + value.getClass().getName());
		}
	}

	/** {@code json.dumps} 的字符串转义：短转义六个、其余 {@code <0x20} 用反斜杠 u 加 4 位小写十六进制；非 ASCII 原样。 */
	private static void pyJsonString(String text, StringBuilder out) {
		out.append('"');
		int index = 0;
		int length = text.length();
		while (index < length) {
			int codePoint = text.codePointAt(index);
			switch (codePoint) {
				case '"' -> out.append("\\\"");
				case '\\' -> out.append("\\\\");
				case '\b' -> out.append("\\b");
				case '\f' -> out.append("\\f");
				case '\n' -> out.append("\\n");
				case '\r' -> out.append("\\r");
				case '\t' -> out.append("\\t");
				default -> {
					if (codePoint < 0x20) {
						out.append(String.format(Locale.ROOT, "\\u%04x", codePoint));
					}
					else {
						out.appendCodePoint(codePoint);
					}
				}
			}
			index += Character.charCount(codePoint);
		}
		out.append('"');
	}

	// —— Python 语义的小件（与 DifyTestEngine 的同名私有件一致） ——

	/** Python 的 truthiness（本层处理到的形状）：null / false / 空串 / 数值 0 都算 falsy。 */
	private static boolean truthy(Object value) {
		if (value == null || Boolean.FALSE.equals(value)) {
			return false;
		}
		if (value instanceof String text) {
			return !text.isEmpty();
		}
		if (value instanceof Number number) {
			return number.doubleValue() != 0.0;
		}
		return true;
	}

	/** Python 的 {@code a or b}（两元）：第一个 truthy 的值，全 falsy 时 null。 */
	private static Object firstTruthy(Object a, Object b) {
		return truthy(a) ? a : truthy(b) ? b : null;
	}

	/** Python {@code str(x)} 的近似：null → ""，Boolean → True / False，其余 {@link String#valueOf}。 */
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
