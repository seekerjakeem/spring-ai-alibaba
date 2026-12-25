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

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.alibaba.cloud.ai.studio.generator.generator.text.PyText;

/**
 * output_contracts.py 的移植：把 planner 的输出契约规范化、渲染成提示词段——给生产者与消费者同一份
 * 合格的表示意图，不改运行时数据（kept 生产者没有 builder 调用，也拿不到新的表示承诺）。
 */
public final class OutputContracts {

	private OutputContracts() {
	}

	/**
	 * output_contracts.py:14-51 {@code normalize_output_contracts}：至多 10 个生产者、每个至多 6 个
	 * 有界的已声明输出。名字已经过了既有的生产者/类型/引用语法闸；损坏的可选元数据退化成既有的
	 * 只保留名字的契约（键 strip 后对齐 {@code node_outputs} 与非 keep 的计划节点，逐条校验
	 * meaning / representation 的类型、strip 后的 1–160 / 1–240 码点界）。
	 * @param raw planner 输出的原始 {@code node_output_contracts}；非映射（含 {@code null}）→ 空映射
	 * @param nodeOutputs 计划声明的生产者输出（id → 名单）
	 * @param planNodes 计划节点（{@code action == "keep"} 的生产者不收）
	 * @return 规范化后的契约（键序同原始声明序）
	 */
	public static Map<String, Map<String, Map<String, String>>> normalizeOutputContracts(Object raw,
			Map<String, List<String>> nodeOutputs, List<Map<String, Object>> planNodes) {
		if (!(raw instanceof Map<?, ?> rawMap)) {
			return Map.of();
		}
		Map<String, List<String>> declared = nodeOutputs != null ? nodeOutputs : Map.of();
		// 26 行：eligible = 非 keep 节点的 strip 后 id 集合
		Set<String> eligible = new LinkedHashSet<>();
		for (Map<String, Object> node : planNodes) {
			if ("keep".equals(node.get("action"))) {
				continue;
			}
			eligible.add(PyText.strip(pyStr(firstTruthy(node.get("id"), ""))));
		}
		Map<String, Map<String, Map<String, String>>> parsed = new LinkedHashMap<>();
		for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
			// 29 行：键 strip（非字符串键归空串，必落不进 eligible）
			String key = entry.getKey() instanceof String text ? PyText.strip(text) : "";
			if (!eligible.contains(key) || !declared.containsKey(key) || parsed.containsKey(key)
					|| !(entry.getValue() instanceof Map<?, ?> outputs)) {
				continue;
			}
			List<String> names = declared.get(key);
			Map<String, Map<String, String>> cleaned = new LinkedHashMap<>();
			for (Map.Entry<?, ?> output : outputs.entrySet()) {
				String outputName = output.getKey() instanceof String name ? PyText.strip(name) : "";
				if (!names.contains(outputName) || cleaned.containsKey(outputName)
						|| !(output.getValue() instanceof Map<?, ?> contract)) {
					continue;
				}
				Object meaningValue = contract.get("meaning");
				Object representationValue = contract.get("representation");
				if (!(meaningValue instanceof String) || !(representationValue instanceof String)) {
					continue;
				}
				String meaning = PyText.strip((String) meaningValue);
				String representation = PyText.strip((String) representationValue);
				if (!bounded(meaning, 160) || !bounded(representation, 240)) {
					continue;
				}
				Map<String, String> bound = new LinkedHashMap<>();
				bound.put("meaning", meaning);
				bound.put("representation", representation);
				cleaned.put(outputName, bound);
				if (cleaned.size() == 6) {
					break;
				}
			}
			if (!cleaned.isEmpty()) {
				parsed.put(key, cleaned);
			}
			if (parsed.size() == 10) {
				break;
			}
		}
		return parsed;
	}

	/** {@code 0 < len(s) <= max}；len 按码点数（与 Python {@code len(str)} 一致，非 BMP 字符算一个）。 */
	private static boolean bounded(String value, int max) {
		int length = value.codePointCount(0, value.length());
		return length > 0 && length <= max;
	}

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

}
