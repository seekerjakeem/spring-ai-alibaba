/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), json_repair/utils/constants.py 与 json_repair/parse_number.py
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import java.util.List;

/**
 * 移植过来的常量。
 *
 * @see constants.py:1-16 模块级常量
 */
final class ParserConstants {

	/**
	 * 字符串的定界符：双引号、单引号、左右弯引号。
	 * 成员判断一律走 {@link #isStringDelimiter(String)}，不要直接对它调 {@code contains}。
	 * @see constants.py:15 STRING_DELIMITERS
	 */
	static final List<String> STRING_DELIMITERS = List.of("\"", "'", "\u201c", "\u201d");

	/**
	 * {@code ch in STRING_DELIMITERS}。ch 为 null（{@code getCharAt()} 越界，对应 Python 的 None）时返回 false，
	 * 与 Python 的 {@code None in [...]} 为假一致；{@code List.of(...)} 的 {@code contains(null)} 会抛
	 * NullPointerException，所以不能直接对 {@link #STRING_DELIMITERS} 调 {@code contains}。
	 * @see Python 的 in 运算符（constants.py:15 STRING_DELIMITERS；json_parser.py:193、parse_string.py:357、parse_object.py:56 等处判断）
	 */
	static boolean isStringDelimiter(String ch) {
		return ch != null && STRING_DELIMITERS.contains(ch);
	}

	/**
	 * 数字里允许出现的字符（原版是 set，这里用字符串，按单字符判断包含）。
	 * @see parse_number.py:6 NUMBER_CHARS
	 */
	static final String NUMBER_CHARS = "0123456789-.eE/,_";

	/**
	 * 对象成员缺失值的哨兵（与原版一样用对象身份比较）。
	 * @see constants.py:4-12 MISSING_VALUE
	 */
	static final Object MISSING_VALUE = new Object();

	private ParserConstants() {
	}

}
