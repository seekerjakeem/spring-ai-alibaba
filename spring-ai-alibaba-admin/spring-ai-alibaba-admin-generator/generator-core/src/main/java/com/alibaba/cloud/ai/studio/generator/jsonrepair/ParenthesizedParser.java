/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), json_repair/parser_parenthesized.py
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

/**
 * 括号的两个判定：当前的 '(' 是否是显式的 Python 元组字面量，以及顶层的 '(' 看起来是不是一个独立的值。
 * 原版把各解析方法拆在单独的文件里，这是 {@code parser_parenthesized} 那一个。
 *
 * @see parser_parenthesized.py:9-79 parenthesized_is_explicit_tuple
 * @see parser_parenthesized.py:82-168 top_level_parenthesized_can_start_value
 */
final class ParenthesizedParser {

	private ParenthesizedParser() {
	}

	/**
	 * 当前的 '(' 开始一个显式的 Python 元组字面量时返回 true。
	 *
	 * <p>
	 * 空括号算元组；{@code (1)} 这样的单个分组值不算。从 '(' 后一个字符往后扫描，跟踪嵌套的括号、方括号、花括号与引号
	 * （反斜杠转义过的引号不算）；在顶层遇到逗号就是元组，遇到闭合的 ')' 则看之前有没有见过顶层内容。
	 *
	 * @param self 解析器（原版的 parser）
	 * @return 是显式元组字面量时为 true
	 * @see parser_parenthesized.py:9-79 parenthesized_is_explicit_tuple
	 */
	static boolean isExplicitTuple(JsonParser self) {
		int i = self.index + 1;
		int n = self.length();
		int nestedParentheses = 0;
		int squareBrackets = 0;
		int braces = 0;
		String inQuote = null;
		int backslashes = 0;
		boolean sawTopLevelContent = false;

		while (i < n) {
			String ch = self.charAt(i);

			if ("\\".equals(ch)) {
				backslashes++;
				i++;
				continue;
			}

			if (inQuote != null) {
				if (inQuote.equals(ch) && backslashes % 2 == 0) {
					inQuote = null;
				}
				backslashes = 0;
				i++;
				continue;
			}

			if (ParserConstants.isStringDelimiter(ch) && backslashes % 2 == 0) {
				inQuote = ch;
				sawTopLevelContent = sawTopLevelContent
						|| (nestedParentheses == 0 && squareBrackets == 0 && braces == 0);
				backslashes = 0;
				i++;
				continue;
			}

			backslashes = 0;

			if (!PyStr.isSpace(ch) && !PyStr.in(ch, ",", ")") && nestedParentheses == 0 && squareBrackets == 0
					&& braces == 0) {
				sawTopLevelContent = true;
			}

			if ("(".equals(ch)) {
				nestedParentheses++;
			}
			else if (")".equals(ch)) {
				if (nestedParentheses == 0 && squareBrackets == 0 && braces == 0) {
					return !sawTopLevelContent;
				}
				if (nestedParentheses > 0) {
					nestedParentheses--;
				}
			}
			else if ("[".equals(ch)) {
				squareBrackets++;
			}
			else if ("]".equals(ch) && squareBrackets > 0) {
				squareBrackets--;
			}
			else if ("{".equals(ch)) {
				braces++;
			}
			else if ("}".equals(ch) && braces > 0) {
				braces--;
			}
			else if (",".equals(ch) && nestedParentheses == 0 && squareBrackets == 0 && braces == 0) {
				return true;
			}

			i++;
		}

		return !sawTopLevelContent;
	}

	/**
	 * 顶层的 '(' 看起来是一个独立的值而不是行内说明时返回 true。
	 *
	 * <p>
	 * 这样直接输入与围栏代码块里的元组仍然可用，又不会让 {@code foo (clarification): {...}} 这类前后带说明文字的输入退化。
	 * 要求：'(' 之前同一行只有空白；'(' 后第一个非空白字符像值的开头（闭合括号、容器起始符、引号、数字、'-'、'.'、true / false / null）；
	 * 配对的 ')' 之后到行尾只有空白。
	 *
	 * @param self 解析器（原版的 parser）
	 * @return 顶层的 '(' 可以作为一个值的开头时为 true
	 * @see parser_parenthesized.py:82-168 top_level_parenthesized_can_start_value
	 */
	static boolean topLevelCanStartValue(JsonParser self) {
		int i = self.index - 1;
		while (i >= 0) {
			String ch = self.charAt(i);
			if (PyStr.in(ch, "\n", "\r")) {
				break;
			}
			if (!PyStr.isSpace(ch)) {
				return false;
			}
			i--;
		}

		int idx = self.scrollWhitespaces(1);
		String firstInnerChar = self.getCharAt(idx);
		if (firstInnerChar == null) {
			return false;
		}

		if (!PyStr.in(firstInnerChar, ")", "{", "[", "(") && !ParserConstants.isStringDelimiter(firstInnerChar)
				&& !PyStr.isDigit(firstInnerChar) && !PyStr.in(firstInnerChar, "-", ".")
				&& !PyStr.in(self.slice(self.index + idx, self.index + idx + 4), "true", "null")
				&& !"false".equals(self.slice(self.index + idx, self.index + idx + 5))) {
			return false;
		}

		i = self.index + 1;
		int n = self.length();
		int nestedParentheses = 0;
		int squareBrackets = 0;
		int braces = 0;
		String inQuote = null;
		int backslashes = 0;

		while (i < n) {
			String ch = self.charAt(i);

			if ("\\".equals(ch)) {
				backslashes++;
				i++;
				continue;
			}

			if (inQuote != null) {
				if (inQuote.equals(ch) && backslashes % 2 == 0) {
					inQuote = null;
				}
				backslashes = 0;
				i++;
				continue;
			}

			if (ParserConstants.isStringDelimiter(ch) && backslashes % 2 == 0) {
				inQuote = ch;
				backslashes = 0;
				i++;
				continue;
			}

			backslashes = 0;

			if ("(".equals(ch)) {
				nestedParentheses++;
			}
			else if (")".equals(ch)) {
				if (nestedParentheses == 0 && squareBrackets == 0 && braces == 0) {
					i++;
					while (i < n) {
						String trailer = self.charAt(i);
						if (PyStr.in(trailer, "\n", "\r")) {
							return true;
						}
						if (!PyStr.isSpace(trailer)) {
							return false;
						}
						i++;
					}
					return true;
				}
				nestedParentheses--;
			}
			else if ("[".equals(ch)) {
				squareBrackets++;
			}
			else if ("]".equals(ch) && squareBrackets > 0) {
				squareBrackets--;
			}
			else if ("{".equals(ch)) {
				braces++;
			}
			else if ("}".equals(ch) && braces > 0) {
				braces--;
			}

			i++;
		}

		return true;
	}

}
