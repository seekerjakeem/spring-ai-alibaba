/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), json_repair/parse_string_helpers/parse_boolean_or_null.py
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import java.util.Map;

/**
 * 布尔 / null 字面量解析：原版把字符串解析的辅助函数拆在 parse_string_helpers 目录里，这是
 * {@code parse_boolean_or_null} 那一个，由字符串解析在游标处以 t / f / n（不分大小写）起头时调用。
 *
 * @see parse_boolean_or_null.py:7-28 parse_boolean_or_null
 */
final class BooleanOrNullParser {

	/**
	 * 字面量首字母（已转小写）到（字面量，对应的值）的映射；值里的 null 表示 JSON 的 null。
	 * @see parse_boolean_or_null.py:10-14 value_map
	 */
	private static final Map<String, Literal> VALUE_MAP = Map.of(
			"t", new Literal("true", Boolean.TRUE),
			"f", new Literal("false", Boolean.FALSE),
			"n", new Literal("null", null));

	private BooleanOrNullParser() {
	}

	/**
	 * 解析不带引号的字面量：{@code <boolean>} 是 'true'、'false' 或 'null' 之一。
	 *
	 * <p>
	 * 从游标处逐个比对字面量的字母：全部对上时游标停在字面量之后，返回对应的值；
	 * 有一个对不上（或者中途到了末尾）就把游标复位到起点，返回空串。
	 *
	 * @param parser 解析器
	 * @return Boolean.TRUE / Boolean.FALSE / null；对不上时是空串
	 * @throws IllegalStateException 游标处的字符（转小写后）不是 t / f / n
	 * @see parse_boolean_or_null.py:7-28 parse_boolean_or_null
	 */
	static Object parse(JsonParser parser) {
		String ch = lowerOrEmpty(parser.getCharAt(0));
		Literal value = VALUE_MAP.get(ch);
		if (value == null) {
			// 原版是 value_map[char]：dict 的下标访问，查不到时抛 KeyError
			throw new IllegalStateException("not a boolean or null literal: \"" + ch + "\"");
		}

		int i = 0;
		int startingIndex = parser.index;
		// char == value[0][i]：按字符串比较（lower() 之后未必还是单个字符）
		while (!ch.isEmpty() && i < value.text().length() && ch.equals(String.valueOf(value.text().charAt(i)))) {
			i++;
			parser.index++;
			ch = lowerOrEmpty(parser.getCharAt(0));
		}
		if (i == value.text().length()) {
			return value.value();
		}

		// 都对不上：返回前把游标复位
		parser.index = startingIndex;
		return "";
	}

	/**
	 * {@code (parser.get_char_at() or "").lower()}：没有字符（已经到末尾）时按空串处理。
	 * @see Python 内置 str.lower()（parse_boolean_or_null.py:9、:22 调用）
	 */
	private static String lowerOrEmpty(String ch) {
		return PyStr.lower(ch == null ? "" : ch);
	}

	/**
	 * 一个字面量：它的拼写与解析出来的值（null 表示 JSON 的 null），对应原版 value_map 里的元组。
	 * @see parse_boolean_or_null.py:10-14 value_map
	 */
	private record Literal(String text, Boolean value) {
	}

}
