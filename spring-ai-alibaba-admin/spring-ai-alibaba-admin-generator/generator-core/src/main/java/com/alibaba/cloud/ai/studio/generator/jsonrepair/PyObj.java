/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), Python 内置的真值判断与 type()（json_parser.py:126-132、object_comparer.py:15 等处使用）
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;

/**
 * Python 对象语义的 Java 等价物：真值判断与类型名，供移植过来的控制流使用
 * （原版的 {@code if j:}、{@code if not json[-1]:}、{@code type(a) is not type(b)}）。
 *
 * <p>
 * 值的表示：dict → Map，list → List，str → String，None → null，bool → Boolean，
 * float → Double，int → Integer / Long / BigInteger。
 */
final class PyObj {

	private PyObj() {
	}

	/**
	 * Python 的真值：None 为假；bool 取自身；数值非零为真（NaN 也为真）；
	 * 字符串 / dict / list 非空为真；其它对象为真。
	 * @see Python 内置 bool()
	 */
	static boolean truthy(Object v) {
		if (v == null) {
			return false;
		}
		if (v instanceof Boolean b) {
			return b;
		}
		if (v instanceof String s) {
			return !s.isEmpty();
		}
		if (v instanceof Map<?, ?> m) {
			return !m.isEmpty();
		}
		if (v instanceof List<?> l) {
			return !l.isEmpty();
		}
		if (v instanceof BigInteger n) {
			return n.signum() != 0;
		}
		if (v instanceof Number n) {
			return n.doubleValue() != 0.0;
		}
		return true;
	}

	/**
	 * Python 的 type(x).__name__：bool / int / float / str / dict / list / none。
	 * 不属于 JSON 值的对象返回它的 Java 类名（Integer、Long、BigInteger 都算 int）。
	 * @see Python 内置 type()
	 */
	static String pyType(Object v) {
		if (v == null) {
			return "none";
		}
		if (v instanceof Boolean) {
			return "bool";
		}
		if (v instanceof Integer || v instanceof Long || v instanceof BigInteger) {
			return "int";
		}
		if (v instanceof Double) {
			return "float";
		}
		if (v instanceof String) {
			return "str";
		}
		if (v instanceof Map) {
			return "dict";
		}
		if (v instanceof List) {
			return "list";
		}
		return v.getClass().getName();
	}

}
