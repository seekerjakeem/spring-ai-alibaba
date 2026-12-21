/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), json_repair/parse_string_helpers/object_value_context.py
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import java.util.List;

/**
 * 对象值上下文里与逗号、行内容器有关的两个辅助函数：原版放在 {@code parse_string_helpers/object_value_context.py}，
 * 供字符串解析的扫描循环（{@link StringParser#scanStringBody}）调用。
 *
 * @see object_value_context.py:12-62 classify_object_value_comma
 * @see object_value_context.py:65-83 update_inline_container_stack
 */
final class ObjectValueContext {

	private ObjectValueContext() {
	}

	/**
	 * {@code classify_object_value_comma} 的三种结果（原版是 {@code Literal["container", "member", "string"]}）。
	 * @see object_value_context.py:9 ObjectValueCommaClassification
	 */
	enum CommaClassification {

		/** 逗号后面是 {@code {} 或 {@code [} 开头的行内容器（{@code "container"}）。 */
		CONTAINER,

		/** 逗号开始对象的下一个成员（{@code "member"}）。 */
		MEMBER,

		/** 逗号属于当前字符串的内容（{@code "string"}）。 */
		STRING

	}

	/**
	 * 判断对象值里游标处的逗号属于谁：逗号后面（跳过空白）是 {@code }} 或输入末尾，或是一个带引号 / 反引号 / 裸的键且后面跟冒号，
	 * 就是开始下一个成员（member）；是 {@code {} 或 {@code [} 就是引出一个行内容器（container）；其余情况看逗号后第一个字符串定界符
	 * 与第一个容器开启符谁在前：容器在前属于字符串，否则看那个字符串后面是否跟冒号。
	 *
	 * <p>
	 * 注意裸键那一支：键后面不是冒号时不返回，继续往下走到定界符与容器的判断，与原版一致。
	 *
	 * @param parser 解析器（原版的 parser；游标停在逗号上）
	 * @return 逗号的归类
	 * @see object_value_context.py:12-62 classify_object_value_comma
	 */
	static CommaClassification classifyObjectValueComma(JsonParser parser) {
		int nextIdx = parser.scrollWhitespaces(1);
		String nextC = parser.getCharAt(nextIdx);
		if (PyStr.in(nextC, "}") || nextC == null) {
			return CommaClassification.MEMBER;
		}

		if (ParserConstants.isStringDelimiter(nextC)) {
			int keyEndIdx = parser.skipToCharacter(nextC, nextIdx + 1);
			if (parser.getCharAt(keyEndIdx) == null) {
				return CommaClassification.STRING;
			}
			keyEndIdx = parser.scrollWhitespaces(keyEndIdx + 1);
			return ":".equals(parser.getCharAt(keyEndIdx)) ? CommaClassification.MEMBER : CommaClassification.STRING;
		}

		if ("`".equals(nextC)) {
			int bareKeyIdx = nextIdx + 1;
			while (true) {
				String keyChar = parser.getCharAt(bareKeyIdx);
				if (keyChar == null || !(PyStr.isAlNum(keyChar) || PyStr.in(keyChar, "_", "-"))) {
					break;
				}
				bareKeyIdx++;
			}
			bareKeyIdx = parser.scrollWhitespaces(bareKeyIdx);
			return ":".equals(parser.getCharAt(bareKeyIdx)) ? CommaClassification.MEMBER : CommaClassification.STRING;
		}

		if (nextC != null && (PyStr.isAlNum(nextC) || "_".equals(nextC))) {
			int bareKeyIdx = nextIdx;
			while (true) {
				String keyChar = parser.getCharAt(bareKeyIdx);
				if (keyChar == null || !(PyStr.isAlNum(keyChar) || PyStr.in(keyChar, "_", "-"))) {
					break;
				}
				bareKeyIdx++;
			}
			bareKeyIdx = parser.scrollWhitespaces(bareKeyIdx);
			if (":".equals(parser.getCharAt(bareKeyIdx))) {
				return CommaClassification.MEMBER;
			}
		}

		if (PyStr.in(nextC, "{", "[")) {
			return CommaClassification.CONTAINER;
		}

		// 参数是列表：每个定界符各是一个目标
		int nextQuoteIdx = parser.skipToCharacter(ParserConstants.STRING_DELIMITERS, nextIdx);
		String nextQuote = parser.getCharAt(nextQuoteIdx);
		if (nextQuote == null) {
			return CommaClassification.STRING;
		}

		int containerIdx = parser.skipToCharacter(List.of("{", "["), nextIdx);
		if (PyStr.in(parser.getCharAt(containerIdx), "{", "[") && containerIdx < nextQuoteIdx) {
			return CommaClassification.STRING;
		}

		int keyEndIdx = parser.skipToCharacter(nextQuote, nextQuoteIdx + 1);
		if (parser.getCharAt(keyEndIdx) == null) {
			return CommaClassification.STRING;
		}
		keyEndIdx = parser.scrollWhitespaces(keyEndIdx + 1);
		return ":".equals(parser.getCharAt(keyEndIdx)) ? CommaClassification.MEMBER : CommaClassification.STRING;
	}

	/**
	 * {@link #updateInlineContainerStack} 的返回值（{@code tuple[bool, bool]}）。
	 * @param pendingInlineContainer 新的 {@code pending_inline_container}
	 * @param keepChar 是否把这个字符保留为字符串内容
	 */
	record InlineContainerUpdate(boolean pendingInlineContainer, boolean keepChar) {

	}

	/**
	 * 更新行内容器栈：遇到 {@code {} 或 {@code [} 时，若正等着一个行内容器（{@code pending_inline_container}），
	 * 就把它压栈并清掉等待标记；栈非空时也压栈（等待标记不变）。栈顶与当前的 {@code }} / {@code ]} 配对时弹栈，
	 * 并报告这个闭合符要保留在字符串里。其余情况原样返回等待标记，不保留。
	 * @param char_ 当前字符
	 * @param pendingInlineContainer 当前的 {@code pending_inline_container}
	 * @param inlineContainerStack 行内容器栈（会被原地修改）
	 * @return 新的等待标记与"是否保留这个字符"
	 * @see object_value_context.py:65-83 update_inline_container_stack
	 */
	static InlineContainerUpdate updateInlineContainerStack(String char_, boolean pendingInlineContainer,
			List<String> inlineContainerStack) {
		if (PyStr.in(char_, "{", "[")) {
			if (pendingInlineContainer) {
				inlineContainerStack.add(char_);
				return new InlineContainerUpdate(false, false);
			}
			if (!inlineContainerStack.isEmpty()) {
				inlineContainerStack.add(char_);
			}
		}

		if (!inlineContainerStack.isEmpty()
				&& (("}".equals(char_) && "{".equals(inlineContainerStack.get(inlineContainerStack.size() - 1)))
						|| ("]".equals(char_) && "[".equals(inlineContainerStack.get(inlineContainerStack.size() - 1))))) {
			inlineContainerStack.remove(inlineContainerStack.size() - 1);
			return new InlineContainerUpdate(pendingInlineContainer, true);
		}

		return new InlineContainerUpdate(pendingInlineContainer, false);
	}

}
