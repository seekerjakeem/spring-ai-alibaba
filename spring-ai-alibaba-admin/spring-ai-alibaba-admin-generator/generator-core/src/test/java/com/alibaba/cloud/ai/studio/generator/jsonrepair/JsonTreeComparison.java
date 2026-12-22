/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair)
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import java.util.LinkedHashSet;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 两棵 JSON 树的相等比较，供 {@link JsonRepairGoldenTest} 与 {@link UpstreamCasesTest} 共用。
 *
 * <p>
 * 数值按值比较（转 BigDecimal 后 compareTo）；NaN 与 NaN、无穷与同号无穷相等。另外整数与浮点数的种类必须一致
 * （Python 分 int 与 float，json 文本里整数字面量与带小数点 / 指数的字面量不会混用，{@code 1} 对上 {@code 1.0}
 * 说明修复路径的装箱错了）。
 */
final class JsonTreeComparison {

	private JsonTreeComparison() {
	}

	/** 递归比较两棵树，返回第一处差异的描述；完全一致时返回 null。 */
	static String firstDifference(JsonNode expected, JsonNode actual, String path) {
		if (expected == null || actual == null) {
			return path + ": expected " + expected + " but got " + actual;
		}
		if (expected.equals(actual)) {
			return null;
		}
		if (expected.isNumber() && actual.isNumber()) {
			return sameNumber(expected, actual) ? null : path + ": expected " + expected + " but got " + actual;
		}
		if (expected.isObject() && actual.isObject()) {
			Set<String> names = new LinkedHashSet<>();
			expected.fieldNames().forEachRemaining(names::add);
			actual.fieldNames().forEachRemaining(names::add);
			for (String name : names) {
				String difference = firstDifference(expected.get(name), actual.get(name), path + "." + name);
				if (difference != null) {
					return difference;
				}
			}
			return null;
		}
		if (expected.isArray() && actual.isArray()) {
			for (int i = 0; i < Math.max(expected.size(), actual.size()); i++) {
				String difference = firstDifference(expected.get(i), actual.get(i), path + "[" + i + "]");
				if (difference != null) {
					return difference;
				}
			}
			return null;
		}
		return path + ": expected " + expected + " but got " + actual;
	}

	/**
	 * 数值按值比较（转 BigDecimal 后 compareTo）；NaN 与 NaN、无穷与同号无穷相等。
	 * 另外整数与浮点数的种类必须一致：Python 分 int 与 float，json 文本里整数字面量与
	 * 带小数点 / 指数的字面量不会混用，{@code 1} 对上 {@code 1.0} 说明修复路径的装箱错了。
	 */
	static boolean sameNumber(JsonNode expected, JsonNode actual) {
		if (expected.isFloatingPointNumber() != actual.isFloatingPointNumber()) {
			return false;
		}
		double expectedValue = expected.doubleValue();
		double actualValue = actual.doubleValue();
		if (Double.isNaN(expectedValue) || Double.isNaN(actualValue)) {
			return Double.isNaN(expectedValue) && Double.isNaN(actualValue);
		}
		if (Double.isInfinite(expectedValue) || Double.isInfinite(actualValue)) {
			return expectedValue == actualValue;
		}
		return expected.decimalValue().compareTo(actual.decimalValue()) == 0;
	}

}
