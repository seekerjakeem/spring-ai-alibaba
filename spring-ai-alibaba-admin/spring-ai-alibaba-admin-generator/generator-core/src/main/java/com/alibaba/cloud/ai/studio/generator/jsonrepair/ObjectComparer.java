/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), json_repair/utils/object_comparer.py
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import java.util.List;
import java.util.Map;

/**
 * 对象比较：只比类型与结构（键、长度），不比具体的值。
 *
 * @see object_comparer.py:4-47 ObjectComparer
 */
final class ObjectComparer {

	private ObjectComparer() {
	}

	/**
	 * 递归比较两个对象：类型相同，dict 的键集合与长度相同，list 的长度相同（逐项递归），
	 * 原子值只要类型相同就算相同。
	 *
	 * <p>
	 * "类型相同"按 Python 的类型算（{@link PyObj#pyType}）：Integer、Long、BigInteger 都是 int，
	 * 任意 Map 实现都是 dict。原版的 {@code type(a) is not type(b)} 若直接照搬成比较 Java 类，
	 * 会把 1 和 2147483648 判成不同类型，与原版不符。
	 *
	 * @see object_comparer.py:8-39 ObjectComparer.is_same_object
	 */
	static boolean isSameObject(Object a, Object b) {
		if (!PyObj.pyType(a).equals(PyObj.pyType(b))) {
			// 类型不同：直接判定不同
			return false;
		}
		if (a instanceof Map<?, ?> mapA) {
			// 两个都是 dict 且长度相同
			if (!(b instanceof Map<?, ?> mapB) || mapA.size() != mapB.size()) {
				return false;
			}
			for (Map.Entry<?, ?> entry : mapA.entrySet()) {
				if (!mapB.containsKey(entry.getKey())) {
					return false;
				}
				// 逐个值递归比较
				if (!isSameObject(entry.getValue(), mapB.get(entry.getKey()))) {
					return false;
				}
			}
			return true;
		}
		if (a instanceof List<?> listA) {
			// 两个都是 list 且长度相同
			if (!(b instanceof List<?> listB) || listA.size() != listB.size()) {
				return false;
			}
			// 逐项递归比较
			for (int i = 0; i < listA.size(); i++) {
				if (!isSameObject(listA.get(i), listB.get(i))) {
					return false;
				}
			}
			return true;
		}
		// 原子值：类型已经相同
		return true;
	}

	/**
	 * 是否"严格为空"：空的字符串、list 或 dict；None、0、False 这类非容器一律不算。
	 *
	 * @see object_comparer.py:41-47 ObjectComparer.is_strictly_empty
	 */
	static boolean isStrictlyEmpty(Object v) {
		if (v instanceof String s) {
			return s.isEmpty();
		}
		if (v instanceof Map<?, ?> m) {
			return m.isEmpty();
		}
		if (v instanceof List<?> l) {
			return l.isEmpty();
		}
		return false;
	}

}
