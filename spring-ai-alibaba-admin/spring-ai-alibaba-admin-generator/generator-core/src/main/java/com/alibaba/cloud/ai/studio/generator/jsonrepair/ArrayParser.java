/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), json_repair/parse_array.py
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import java.util.ArrayList;
import java.util.List;

/**
 * 数组解析：原版把各解析方法拆在单独的文件里，这是 {@code parse_array} 那一个。
 *
 * @see parse_array.py:41-112 parse_array
 */
final class ArrayParser {

	private ArrayParser() {
	}

	/**
	 * 解析数组值；{@code closingDelimiter} 是右定界符（']' 或括号元组用的 ')'）。
	 *
	 * <p>
	 * 在 {@code ARRAY} 上下文里逐个解析元素，直到遇到右定界符或 '}' 为止；缺右定界符时原版只记一条日志，
	 * 这里照常跳过游标。以引号开头且后面紧跟 ':' 的元素按"漏了起始大括号的对象"处理，交给
	 * {@link JsonParser#parseObject()}；解析出严格为空的值而当前字符又不是右定界符或逗号时，游标前进一位
	 * （跳过孤立的多余项）。
	 *
	 * @param self 解析器（原版的 self）
	 * @param closingDelimiter 右定界符
	 * @return 解析出的元素列表
	 * @see parse_array.py:41-112 parse_array
	 */
	static List<Object> parse(JsonParser self, char closingDelimiter) {
		// <array> ::= '[' [ <json> *(', ' <json>) ] ']' ; 逗号分隔的 JSON 值序列
		String closing = String.valueOf(closingDelimiter);
		List<Object> arr = new ArrayList<>();
		self.context.set(ContextValues.ARRAY);
		try {
			self.skipWhitespaces();
			String char_ = self.getCharAt(0);
			int idx = 0;
			while (char_ != null && !PyStr.in(char_, closing, "}")) {
				Object value;
				if (ParserConstants.isStringDelimiter(char_)) {
					// 字符串后面紧跟 ':' 往往是漏了对象起始符：按对象处理
					int i = 1;
					i = self.skipToCharacter(char_, i);
					i = self.scrollWhitespaces(i + 1);
					if (":".equals(self.getCharAt(i))) {
						// 没有 schema：照样解析，让游标保持同步
						value = self.parseObject();
					}
					else {
						value = self.parseString();
					}
				}
				else {
					value = self.parseJson();
				}

				if (ObjectComparer.isStrictlyEmpty(value) && !PyStr.in(self.getCharAt(0), closing, ",")) {
					self.index++;
				}
				else if ("...".equals(value) && ".".equals(self.getCharAt(-1))) {
					// 解析数组时遇到孤立的 '...'：忽略它（原版在这里记日志）
				}
				else {
					arr.add(value);
				}

				idx++;
				char_ = self.getCharAt(0);
				while (char_ != null && !closing.equals(char_) && (PyStr.isSpace(char_) || ",".equals(char_))) {
					self.index++;
					char_ = self.getCharAt(0);
				}
			}

			if (!closing.equals(char_)) {
				// 解析数组时漏掉了右定界符：忽略（原版在这里记日志）
			}

			self.index++;
		}
		finally {
			self.context.reset();
		}
		return arr;
	}

}
