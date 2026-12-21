/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), json_repair/parse_comment.py
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import java.util.ArrayList;
import java.util.List;

/**
 * 注释解析：原版把各解析方法拆在单独的文件里，这是 {@code parse_comment} 那一个。
 *
 * @see parse_comment.py:10-77 parse_comment
 */
final class CommentParser {

	private CommentParser() {
	}

	/**
	 * 解析类代码的注释：
	 * <ul>
	 * <li>{@code # comment}：直到换行为止的行注释。</li>
	 * <li>{@code // comment}：直到换行为止的行注释。</li>
	 * <li>{@code /*} comment …：块注释，直到结束定界符（星号加斜杠）为止。</li>
	 * </ul>
	 * 注释被跳过并返回空串，免得干扰真正的 JSON 元素。
	 *
	 * <p>
	 * 上下文为空（顶层）时，吃完注释后跳过空白：又是注释就继续吃，否则重新进入 {@link JsonParser#parseJson()}；
	 * 这样顶层的一长串注释不会走 parse_json → parse_comment → parse_json 一层层地递归，只在全部吃完后重新进入一次。
	 * 上下文非空时返回空串，由调用方接着解析。
	 *
	 * @param self 解析器（原版的 self）
	 * @return 上下文非空时是空串；上下文为空时是后面那个 JSON 值（到末尾都没有值时是空串）
	 * @see parse_comment.py:10-77 parse_comment
	 */
	static Object parse(JsonParser self) {
		while (true) {
			String ch = self.getCharAt(0);
			List<String> terminationCharacters = new ArrayList<>(List.of("\n", "\r"));
			if (self.context.context.contains(ContextValues.ARRAY)) {
				terminationCharacters.add("]");
			}
			if (self.context.context.contains(ContextValues.OBJECT_VALUE)) {
				terminationCharacters.add("}");
			}
			if (self.context.context.contains(ContextValues.OBJECT_KEY)) {
				terminationCharacters.add(":");
			}
			// 以 # 开头的行注释
			if ("#".equals(ch)) {
				while (ch != null && !terminationCharacters.contains(ch)) {
					self.index++;
					ch = self.getCharAt(0);
				}
			}
			// 以 '/' 开头的注释
			else if ("/".equals(ch)) {
				String nextChar = self.getCharAt(1);
				// 以 // 开头的行注释
				if ("/".equals(nextChar)) {
					self.index += 2; // 跳过两个斜杠
					ch = self.getCharAt(0);
					while (ch != null && !PyStr.in(ch, "\n", "\r")) {
						self.index++;
						ch = self.getCharAt(0);
					}
				}
				// 以 /* 开头的块注释
				else if ("*".equals(nextChar)) {
					self.index += 2; // 跳过 "/*"
					// 原版把读过的字符累加进 comment，以 comment.endswith("*/") 判断结束：成立的条件是刚读入 '/'
					// 且它前一个字符是 '*'。这里只记前一个字符，初值是起始定界符的最后一个字符 '*'（所以 "/*/" 立刻闭合）
					String previousChar = "*";
					while (true) {
						ch = self.getCharAt(0);
						if (ch == null) {
							// 块注释没有闭合就到了输入末尾
							break;
						}
						self.index++;
						if ("/".equals(ch) && "*".equals(previousChar)) {
							break;
						}
						previousChar = ch;
					}
				}
				else {
					// 不属于注释的孤立 '/' 也跳过，免得陷入死循环
					self.index++;
				}
			}
			if (self.context.empty) {
				self.skipWhitespaces();
				if (PyStr.in(self.getCharAt(0), "#", "/")) {
					continue;
				}
				return self.parseJson();
			}
			break;
		}
		return "";
	}

}
