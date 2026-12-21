/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), json_repair/parse_string.py
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.alibaba.cloud.ai.studio.generator.jsonrepair.ObjectValueContext.CommaClassification;
import com.alibaba.cloud.ai.studio.generator.jsonrepair.ObjectValueContext.InlineContainerUpdate;

/**
 * 字符串解析。原版把字符串解析拆成两段：入口部分先看开头是什么——简单的双引号字符串直接返回结果，
 * 否则准备好状态（{@link StringParseState}）交给扫描循环（{@link #scanStringBody}），最后由
 * {@link #finalizeStringResult} 收尾。入口部分（任务 4a）与扫描部分（任务 4b）都已移植，字符串解析到此完整。
 *
 * <p>
 * 允许的删减只有 {@code self.log(...)}、{@code if self.strict: raise …}（strict 恒为假）与 stream_stable 相关的条件
 * （恒为假：{@code not self.stream_stable} 恒真，直接去掉），其余控制流与语句顺序照原版。
 *
 * <p>
 * 字符模型按码点：读取输入一律走 {@link JsonParser} 上的 {@code charAt / slice / find / getCharAt}，
 * 不用 Java {@code String} 的 {@code length / charAt / substring} 处理输入文本；累积字符串 {@code string_acc}
 * 的"取最后一个字符 / 去掉最后一个字符 / 倒序遍历"同样按码点（{@link #lastChar}、{@link #removeLastCodePoint}）。
 *
 * @see parse_string.py:14-242 入口部分
 * @see parse_string.py:245-794 扫描部分
 * @see parse_string.py:807-812 _only_whitespace_until
 */
final class StringParser {

	/**
	 * "没有直接结果，需要继续扫描"的哨兵：原版用一个独有的 {@code object()} 实例，靠对象身份比较。
	 * 用 {@code ==} 比较（不要 {@code equals}），且只在 {@link JsonParser#parseString()} 里判断。
	 * @see parse_string.py:14 NO_DIRECT_RESULT
	 */
	static final Object NO_DIRECT_RESULT = new Object();

	/**
	 * 行内容器的定界符映射：键是开启符，值是它对应的闭合定界符（{@code {"[": "]", "{": "}", "(": ")"}}），
	 * 与原版的键值方向相同。供扫描部分使用。
	 * @see parse_string.py:15 INLINE_CONTAINER_CLOSING_DELIMITERS
	 */
	static final Map<String, String> INLINE_CONTAINER_CLOSING_DELIMITERS = Map.of("[", "]", "{", "}", "(", ")");

	/**
	 * 行内容器的开启符，即 {@link #INLINE_CONTAINER_CLOSING_DELIMITERS} 的键（{@code tuple(...)}）。
	 * 供扫描部分使用。
	 * @see parse_string.py:16 INLINE_CONTAINER_OPENERS
	 */
	static final Set<String> INLINE_CONTAINER_OPENERS = INLINE_CONTAINER_CLOSING_DELIMITERS.keySet();

	/**
	 * 低位弯引号区间的哨兵：追加到 {@code rstring_delimiter} 末尾，表示当前在一个低位的弯引号区间里。
	 * 原版是 {@code "\0"}（码点 0）。
	 * @see parse_string.py:17 LOW_SMART_QUOTE_SENTINEL
	 */
	static final String LOW_SMART_QUOTE_SENTINEL = "\0";

	private StringParser() {
	}

	/**
	 * 最外层的右定界符：{@code state.rstring_delimiter[0]}。
	 * @see parse_string.py:32-33 _outer_rstring_delimiter
	 */
	static String outerRstringDelimiter(StringParseState state) {
		return PyStr.slice(state.rstringDelimiter, 0, 1);
	}

	/**
	 * 当前生效的右定界符：{@code state.rstring_delimiter[-1]}（末尾那一个）。
	 * @see parse_string.py:36-37 _active_rstring_delimiter
	 */
	static String activeRstringDelimiter(StringParseState state) {
		return PyStr.slice(state.rstringDelimiter, -1, null);
	}

	/**
	 * 当前是否在一个低位弯引号区间里。
	 * @see parse_string.py:40-41 _in_low_smart_quote_span
	 */
	static boolean inLowSmartQuoteSpan(StringParseState state) {
		return LOW_SMART_QUOTE_SENTINEL.equals(activeRstringDelimiter(state));
	}

	/**
	 * 进入一个低位弯引号区间：把哨兵追加到右定界符末尾。
	 * @see parse_string.py:44-45 _push_low_smart_quote_span
	 */
	static void pushLowSmartQuoteSpan(StringParseState state) {
		state.rstringDelimiter += LOW_SMART_QUOTE_SENTINEL;
	}

	/**
	 * 离开低位弯引号区间：去掉右定界符的最后一个字符。
	 * @see parse_string.py:48-49 _pop_low_smart_quote_span
	 */
	static void popLowSmartQuoteSpan(StringParseState state) {
		state.rstringDelimiter = PyStr.slice(state.rstringDelimiter, null, -1);
	}

	/**
	 * 快速路径：游标处是简单的双引号字符串（没有转义、没有换行、后面紧跟合法的结束符号）时直接返回它的内容。
	 *
	 * <p>
	 * 原版对 {@code isinstance(json_str, str)} 的 else 分支（json_str 是其它类型时逐个字符往后找）在这里不可达：
	 * {@link JsonParser} 的输入始终是字符串，所以只移植 if 分支。
	 *
	 * @param self 解析器
	 * @return 字符串内容；不是简单双引号字符串时返回 null（对应 Python 的 None）
	 * @see parse_string.py:52-99 _try_parse_simple_quoted_string
	 */
	static String tryParseSimpleQuotedString(JsonParser self) {
		if (!"\"".equals(self.getCharAt())) {
			return null;
		}

		int start = self.index + 1;
		int end = self.find("\"", start);
		if (end == -1) {
			return null;
		}
		String value = self.slice(start, end);
		if (value.indexOf('\\') >= 0 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
			return null;
		}

		int nextIndex = end + 1;
		int limit = self.length();
		while (nextIndex < limit && PyStr.isSpace(self.charAt(nextIndex))) {
			nextIndex++;
		}
		String nextChar = nextIndex < limit ? self.charAt(nextIndex) : null;

		ContextValues currentContext = self.context.current;
		if (currentContext == ContextValues.OBJECT_KEY) {
			if (!":".equals(nextChar)) {
				return null;
			}
		}
		else if (currentContext == ContextValues.OBJECT_VALUE) {
			if (!PyStr.in(nextChar, ",", "}") && nextChar != null) {
				return null;
			}
		}
		else if (currentContext == ContextValues.ARRAY) {
			if (!PyStr.in(nextChar, ",", "]") && nextChar != null) {
				return null;
			}
		}
		else if (nextChar != null) {
			return null;
		}

		self.index = end + 1;
		return value;
	}

	/**
	 * 把当前字符当作字面量追加到累积字符串，游标前进一位，返回新的当前字符。
	 * @param self 解析器
	 * @param state 解析状态
	 * @param currentChar 当前字符
	 * @return 前进一位之后的当前字符；到末尾时为 null
	 * @see parse_string.py:102-109 _append_literal_char
	 */
	static String appendLiteralChar(JsonParser self, StringParseState state, String currentChar) {
		state.stringAcc.append(currentChar);
		self.index++;
		return self.getCharAt();
	}

	/**
	 * 字符串解析的入口：先判断开头是什么。
	 *
	 * <p>
	 * 开头是 {@code #} 或 {@code /} 时交给注释解析；否则跳过既不是定界符也不是字母数字的字符。
	 * 到了输入末尾返回空串；快速路径命中时直接返回它的结果；否则创建状态，根据开头的字符设置定界符，
	 * 再处理字面量、反引号围栏、重复的定界符等情况，最后把状态交给扫描循环。
	 *
	 * <p>
	 * 原版 {@code if self.strict: raise ValueError(...)} 的两处分支（第 169–170 行、第 186–189 行）删去：strict 在本移植里恒为假。
	 *
	 * @param self 解析器
	 * @return 状态与直接结果：{@code state} 为 null 表示没有创建状态，{@code directResult} 为 {@link #NO_DIRECT_RESULT} 表示需要继续扫描
	 * @see parse_string.py:112-198 _prepare_string_entry
	 */
	static EntryResult prepareStringEntry(JsonParser self) {
		String char_ = self.getCharAt();
		if (PyStr.in(char_, "#", "/")) {
			return new EntryResult(null, self.parseComment());
		}

		while (char_ != null && !ParserConstants.isStringDelimiter(char_) && !PyStr.isAlNum(char_)) {
			self.index++;
			char_ = self.getCharAt();
		}

		if (char_ == null) {
			return new EntryResult(null, "");
		}

		String fastPathValue = tryParseSimpleQuotedString(self);
		if (fastPathValue != null) {
			return new EntryResult(null, fastPathValue);
		}

		StringParseState state = new StringParseState();

		if ("'".equals(char_)) {
			state.lstringDelimiter = "'";
			state.rstringDelimiter = "'";
		}
		else if ("“".equals(char_)) {
			state.lstringDelimiter = "“";
			state.rstringDelimiter = "”";
		}
		else if (PyStr.isAlNum(char_)) {
			if (PyStr.in(PyStr.lower(char_), "t", "f", "n") && self.context.current != ContextValues.OBJECT_KEY) {
				Object value = BooleanOrNullParser.parse(self);
				if (!"".equals(value)) {
					return new EntryResult(state, value);
				}
			}
			state.missingQuotes = true;
		}

		if (!state.missingQuotes) {
			self.index++;
		}
		if ("`".equals(self.getCharAt())) {
			Object retVal = JsonLlmBlock.parse(self);
			// ret_val is not False：对象身份比较。围栏没有命中时原版返回单例 False，这里返回 Boolean.FALSE（同样是单例），用 == 比较
			if (retVal != Boolean.FALSE) {
				return new EntryResult(state, retVal);
			}
		}

		if (state.lstringDelimiter.equals(self.getCharAt())) {
			if ((self.context.current == ContextValues.OBJECT_KEY && ":".equals(self.getCharAt(1)))
					|| (self.context.current == ContextValues.OBJECT_VALUE && PyStr.in(self.getCharAt(1), ",", "}"))
					|| (self.context.current == ContextValues.ARRAY && PyStr.in(self.getCharAt(1), ",", "]"))) {
				self.index++;
				return new EntryResult(state, "");
			}
			if (state.lstringDelimiter.equals(self.getCharAt(1))) {
				return new EntryResult(state, "");
			}
			int i = self.skipToCharacter(state.rstringDelimiter, 1);
			if (state.rstringDelimiter.equals(self.getCharAt(i + 1))) {
				state.doubledQuotes = true;
				self.index++;
			}
			else {
				i = self.scrollWhitespaces(1);
				String nextC = self.getCharAt(i);
				if (isStringDelimiterOrContainerOpener(nextC)) {
					self.index++;
					return new EntryResult(state, "");
				}
				if (!PyStr.in(nextC, ",", "]", "}")) {
					self.index++;
				}
			}
		}

		return new EntryResult(state, NO_DIRECT_RESULT);
	}

	/**
	 * {@code next_c in [*STRING_DELIMITERS, "{", "["]}。
	 */
	private static boolean isStringDelimiterOrContainerOpener(String nextC) {
		return ParserConstants.isStringDelimiter(nextC) || PyStr.in(nextC, "{", "[");
	}

	/**
	 * 规范化一个转义序列：把累积字符串末尾的 {@code \} 换成它代表的字符，或去掉不该有的转义符。
	 *
	 * <p>
	 * 原版的 {@code state.string_acc[:-1] + char} 是"去掉累积字符串的最后一个字符，再追加 {@code char}"：
	 * 此时最后一个字符一定是反斜杠 {@code \}（一个码点），Java 里先删掉 {@link StringBuilder} 的最后一个字符再追加。
	 *
	 * @param self 解析器
	 * @param state 解析状态
	 * @param char_ 转义符后面的字符
	 * @return {@code [True, 下一个字符]} 表示已处理；{@code [False, char]} 表示没有处理
	 * @see parse_string.py:201-242 _normalize_escape_sequence
	 */
	static NormalizeResult normalizeEscapeSequence(JsonParser self, StringParseState state, String char_) {
		String activeRstringDelimiter = activeRstringDelimiter(state);
		if (inLowSmartQuoteSpan(state) && "\"".equals(char_)) {
			replaceLastWith(state.stringAcc, char_);
			popLowSmartQuoteSpan(state);
			self.index++;
			return new NormalizeResult(true, self.getCharAt());
		}
		if (PyStr.in(char_, activeRstringDelimiter, "t", "n", "r", "b", "\\")) {
			removeLastCodePoint(state.stringAcc);
			Map<String, String> escapeSeqs = Map.of("t", "\t", "n", "\n", "r", "\r", "b", "\b");
			state.stringAcc.append(escapeSeqs.getOrDefault(char_, char_));
			self.index++;
			String nextChar = self.getCharAt();
			while (nextChar != null && state.stringAcc.length() > 0
					&& "\\".equals(lastChar(state.stringAcc)) && PyStr.in(nextChar, activeRstringDelimiter, "\\")) {
				replaceLastWith(state.stringAcc, nextChar);
				self.index++;
				nextChar = self.getCharAt();
			}
			return new NormalizeResult(true, nextChar);
		}
		if (PyStr.in(char_, "u", "x")) {
			int numChars = "u".equals(char_) ? 4 : 2;
			String nextChars = self.slice(self.index + 1, self.index + 1 + numChars);
			if (codePointCount(nextChars) == numChars && allHexDigits(nextChars)) {
				replaceLastCodePointWith(state.stringAcc, Integer.parseInt(nextChars, 16));
				self.index += 1 + numChars;
				return new NormalizeResult(true, self.getCharAt());
			}
		}
		else if ("„".equals(char_)
				|| (ParserConstants.isStringDelimiter(char_) && !activeRstringDelimiter.equals(char_))) {
			replaceLastWith(state.stringAcc, char_);
			self.index++;
			return new NormalizeResult(true, self.getCharAt());
		}
		return new NormalizeResult(false, char_);
	}

	/**
	 * 从游标 + 1 到 {@code end} 之间是否只有空白（不含 {@code end} 本身）。
	 * @param self 解析器
	 * @param end 终点（相对游标的偏移量）
	 * @return 中间只有空白时为 true
	 * @see parse_string.py:807-812 _only_whitespace_until
	 */
	static boolean onlyWhitespaceUntil(JsonParser self, int end) {
		for (int j = 1; j < end; j++) {
			String c = self.getCharAt(j);
			if (c != null && !PyStr.isSpace(c)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * {@code ch in INLINE_CONTAINER_OPENERS}。ch 为 null（{@code getCharAt()} 越界，对应 Python 的 None）时返回 false，
	 * 与 Python 的 {@code None in tuple(...)} 为假一致；不可变集合的 {@code contains(null)} 会抛 NullPointerException，所以要显式判空。
	 * @see parse_string.py:16 INLINE_CONTAINER_OPENERS
	 */
	static boolean isInlineContainerOpener(String ch) {
		return ch != null && INLINE_CONTAINER_OPENERS.contains(ch);
	}

	/**
	 * {@code ch in INLINE_CONTAINER_CLOSING_DELIMITERS}：ch 是行内容器的开启符（字典的键）。
	 * 原版字典的键只有开启符，闭合符是值，所以这个判断只对开启符为真。null 安全，同 {@link #isInlineContainerOpener}。
	 * @see parse_string.py:15 INLINE_CONTAINER_CLOSING_DELIMITERS
	 */
	static boolean isInlineContainerDelimiter(String ch) {
		return ch != null && INLINE_CONTAINER_CLOSING_DELIMITERS.containsKey(ch);
	}

	/**
	 * 判断对象值里 {@code }} 后面紧跟的代码围栏（{@code ```}）是包裹整个输出的围栏，还是当前字符串里的一段字面量围栏。
	 *
	 * <p>
	 * 先把 {@code fence_idx} 往后挪 3 个字符跳过围栏标记，看围栏之后的内容：若是行内容器且它后面开始下一个成员，围栏不属于字符串；
	 * 若是行内容器但不是下一个成员的开始，记住它（{@code keep_post_fence_container}）并把找引号的起点挪到容器末尾。
	 * 然后从 {@code quote_search_idx} 起找最外层的右定界符：找到之后若引号后面是 {@code ,} {@code }} {@code ]} 或输入末尾，
	 * 说明这个 {@code }} 属于字符串（必要时把 {@code pending_inline_container} 置真），返回 true；否则继续找下一个引号。
	 *
	 * @param self 解析器
	 * @param state 解析状态（可能被置 {@code pendingInlineContainer}）
	 * @param fenceIdx 围栏标记（第一个反引号）相对游标的偏移量
	 * @return 围栏前的 {@code }} 是否属于当前字符串
	 * @see parse_string.py:245-272 _brace_before_code_fence_belongs_to_string
	 */
	static boolean braceBeforeCodeFenceBelongsToString(JsonParser self, StringParseState state, int fenceIdx) {
		// 区分包裹整个输出的尾随围栏与当前字符串里的字面量围栏片段
		int quoteSearchIdx = fenceIdx + 3;
		int nextContentIdx = scrollCommentPrefixedMemberStart(self, quoteSearchIdx);
		boolean keepPostFenceContainer = false;
		if (isInlineContainerOpener(self.getCharAt(nextContentIdx))) {
			Integer containerEndIdx = skipInlineContainer(self, nextContentIdx);
			if (containerEndIdx != null) {
				if (postFenceContainerStartsNextMember(self, containerEndIdx)) {
					return false;
				}
				keepPostFenceContainer = true;
				quoteSearchIdx = containerEndIdx;
			}
		}

		String outerRstringDelimiter = outerRstringDelimiter(state);
		int quoteIdx = self.skipToCharacter(outerRstringDelimiter, quoteSearchIdx);
		while (outerRstringDelimiter.equals(self.getCharAt(quoteIdx))) {
			int afterQuoteIdx = self.scrollWhitespaces(quoteIdx + 1);
			String afterQuote = self.getCharAt(afterQuoteIdx);
			if (PyStr.in(afterQuote, ",", "}", "]") || afterQuote == null) {
				if (keepPostFenceContainer) {
					state.pendingInlineContainer = true;
				}
				return true;
			}
			quoteIdx = self.skipToCharacter(outerRstringDelimiter, quoteIdx + 1);
		}
		return false;
	}

	/**
	 * 定界符配对的右定界符：左弯引号 {@code “} 配右弯引号 {@code ”}，其余定界符（{@code "}、{@code '}）左右相同。
	 * @see parse_string.py:275-276 _matching_string_delimiter
	 */
	static String matchingStringDelimiter(String delimiter) {
		return "“".equals(delimiter) ? "”" : delimiter;
	}

	/**
	 * 从 {@code key_idx} 起的裸键（字母数字、{@code _}、{@code -}）后面是否紧跟冒号。
	 * 第一个字符必须是字母数字或 {@code _}（不能是 {@code -}）；中间可以含 {@code -}。
	 * @param self 解析器
	 * @param keyIdx 键的起点相对游标的偏移量
	 * @return 跳过键与空白之后是 {@code :} 时为 true
	 * @see parse_string.py:279-294 _bare_key_is_followed_by_colon
	 */
	static boolean bareKeyIsFollowedByColon(JsonParser self, int keyIdx) {
		String keyChar = self.getCharAt(keyIdx);
		if (keyChar == null || !(PyStr.isAlNum(keyChar) || "_".equals(keyChar))) {
			return false;
		}

		while (true) {
			keyChar = self.getCharAt(keyIdx);
			if (keyChar == null || !(PyStr.isAlNum(keyChar) || PyStr.in(keyChar, "_", "-"))) {
				break;
			}
			keyIdx++;
		}

		keyIdx = self.scrollWhitespaces(keyIdx);
		return ":".equals(self.getCharAt(keyIdx));
	}

	/**
	 * 围栏后的行内容器结束之后，是否开始下一个对象成员（或对象就此结束）：容器后面是 {@code }} 或输入末尾，或者是逗号且逗号后面开始新成员。
	 * @param self 解析器
	 * @param containerEndIdx 容器结束位置（最后一个闭合符之后）相对游标的偏移量
	 * @return 容器后开始下一个成员时为 true
	 * @see parse_string.py:297-309 _post_fence_container_starts_next_member
	 */
	static boolean postFenceContainerStartsNextMember(JsonParser self, int containerEndIdx) {
		int afterContainerIdx = self.scrollWhitespaces(containerEndIdx);
		String afterContainer = self.getCharAt(afterContainerIdx);
		if (PyStr.in(afterContainer, "}") || afterContainer == null) {
			return true;
		}
		if (!",".equals(afterContainer)) {
			return false;
		}

		int nextMemberIdx = scrollCommentPrefixedMemberStart(self, afterContainerIdx + 1);
		return PyStr.in(self.getCharAt(nextMemberIdx), "}") || self.getCharAt(nextMemberIdx) == null
				|| objectMemberStartsAt(self, nextMemberIdx);
	}

	/**
	 * 判断游标前方的 {@code idx} 处的容器开启符是否开始一个**嵌套**的行内容器。
	 * 从 {@code idx - 1} 往前找第一个非空白字符：是输入开头（或另一个开启符）则为真；既不是 {@code ,} 也不是 {@code :} 则为假。
	 * 否则看容器里紧跟的第一个字符 {@code next_char}：
	 * 开启符是 {@code [} 或 {@code (} 时，{@code next_char} 是闭合符、字符串定界符、{@code -}、开启符、{@code t}/{@code f}/{@code n} 或数字则为真；
	 * 开启符不是 {@code {} 时为假；开启符是 {@code {} 时，{@code next_char} 是 {@code }} 或字符串定界符则为真，
	 * 否则取决于前面的字符是否为 {@code :} 且 {@code next_char} 处是一个后面跟冒号的裸键。
	 * @param self 解析器
	 * @param idx 容器开启符相对游标的偏移量
	 * @see parse_string.py:312-340 _starts_nested_inline_container
	 */
	static boolean startsNestedInlineContainer(JsonParser self, int idx) {
		String openingDelimiter = self.getCharAt(idx);
		int prevIdx = idx - 1;
		while (prevIdx >= 0) {
			String prevChar = self.getCharAt(prevIdx);
			if (prevChar == null) {
				return true;
			}
			if (!PyStr.isSpace(prevChar)) {
				if (isInlineContainerOpener(prevChar)) {
					return true;
				}
				if (!PyStr.in(prevChar, ",", ":")) {
					return false;
				}

				int nextIdx = self.scrollWhitespaces(idx + 1);
				String nextChar = self.getCharAt(nextIdx);
				if (PyStr.in(openingDelimiter, "[", "(")) {
					// next_char in ["]", ")", *STRING_DELIMITERS, "-", *INLINE_CONTAINER_OPENERS, "t", "f", "n"]
					// 或 next_char.isdigit()
					return PyStr.in(nextChar, "]", ")", "-", "t", "f", "n") || ParserConstants.isStringDelimiter(nextChar)
							|| isInlineContainerOpener(nextChar) || (nextChar != null && PyStr.isDigit(nextChar));
				}
				if (!"{".equals(openingDelimiter)) {
					return false;
				}
				if (PyStr.in(nextChar, "}") || ParserConstants.isStringDelimiter(nextChar)) {
					return true;
				}
				return ":".equals(prevChar) && bareKeyIsFollowedByColon(self, nextIdx);
			}
			prevIdx--;
		}
		return true;
	}

	/**
	 * 跳过 {@code idx} 处的行内容器，返回它结束位置（最后一个闭合符之后）相对游标的偏移量。
	 * {@code idx} 处不是开启符时原样返回 {@code idx}；容器不平衡、或里面的字符串没有闭合定界符时返回 null（对应 Python 的 None）。
	 *
	 * <p>
	 * 容器里的字符串定界符直接跳到配对的结束定界符；嵌套的开启符（由 {@link #startsNestedInlineContainer} 判定）压栈；
	 * 遇到与栈顶配对的闭合符就弹栈，栈空时返回。
	 *
	 * @param self 解析器
	 * @param idx 容器开启符相对游标的偏移量
	 * @return 容器结束位置的偏移量；无法跳过时为 null
	 * @see parse_string.py:343-370 _skip_inline_container
	 */
	static Integer skipInlineContainer(JsonParser self, int idx) {
		String openingDelimiter = self.getCharAt(idx);
		if (!isInlineContainerDelimiter(openingDelimiter)) {
			return idx;
		}

		List<String> stack = new ArrayList<>();
		stack.add(INLINE_CONTAINER_CLOSING_DELIMITERS.get(openingDelimiter));
		int i = idx + 1;
		while (!stack.isEmpty()) {
			String char_ = self.getCharAt(i);
			if (char_ == null) {
				return null;
			}
			if (ParserConstants.isStringDelimiter(char_)) {
				String endDelimiter = matchingStringDelimiter(char_);
				i = self.skipToCharacter(endDelimiter, i + 1);
				if (!endDelimiter.equals(self.getCharAt(i))) {
					return null;
				}
			}
			else if (isInlineContainerDelimiter(char_) && startsNestedInlineContainer(self, i)) {
				stack.add(INLINE_CONTAINER_CLOSING_DELIMITERS.get(char_));
			}
			else if (char_.equals(stack.get(stack.size() - 1))) {
				stack.remove(stack.size() - 1);
				if (stack.isEmpty()) {
					return i + 1;
				}
			}
			i++;
		}

		return null;
	}

	/**
	 * 从 {@code idx} 起跳过空白与注释（{@code #} 行注释、{@code //} 行注释、{@code /* … *&#47;} 块注释），
	 * 返回第一个成员起始位置相对游标的偏移量。块注释没有闭合时停在输入末尾。
	 * @param self 解析器
	 * @param idx 起点相对游标的偏移量
	 * @return 成员起始位置的偏移量
	 * @see parse_string.py:373-408 _scroll_comment_prefixed_member_start
	 */
	static int scrollCommentPrefixedMemberStart(JsonParser self, int idx) {
		idx = self.scrollWhitespaces(idx);
		while (true) {
			String char_ = self.getCharAt(idx);
			if ("#".equals(char_)) {
				while (char_ != null && !PyStr.in(char_, "\n", "\r")) {
					idx++;
					char_ = self.getCharAt(idx);
				}
				idx = self.scrollWhitespaces(idx);
				continue;
			}
			if ("/".equals(char_)) {
				String nextChar = self.getCharAt(idx + 1);
				if ("/".equals(nextChar)) {
					idx += 2;
					char_ = self.getCharAt(idx);
					while (char_ != null && !PyStr.in(char_, "\n", "\r")) {
						idx++;
						char_ = self.getCharAt(idx);
					}
					idx = self.scrollWhitespaces(idx);
					continue;
				}
				if ("*".equals(nextChar)) {
					idx += 2;
					while (true) {
						char_ = self.getCharAt(idx);
						if (char_ == null) {
							return idx;
						}
						if ("*".equals(char_) && "/".equals(self.getCharAt(idx + 1))) {
							idx += 2;
							break;
						}
						idx++;
					}
					idx = self.scrollWhitespaces(idx);
					continue;
				}
			}
			return idx;
		}
	}

	/**
	 * 位于 {@code quote_idx} 的引号（对象值的右定界符）后面是否是逗号，且逗号后面开始下一个对象成员。
	 * @param self 解析器
	 * @param quoteIdx 引号相对游标的偏移量
	 * @see parse_string.py:411-420 _quoted_object_member_follows
	 */
	static boolean quotedObjectMemberFollows(JsonParser self, int quoteIdx) {
		int commaIdx = self.scrollWhitespaces(quoteIdx + 1);
		if (!",".equals(self.getCharAt(commaIdx))) {
			return false;
		}

		int nextMemberIdx = scrollCommentPrefixedMemberStart(self, commaIdx + 1);
		return objectMemberStartsAt(self, nextMemberIdx);
	}

	/**
	 * {@code next_member_idx} 处是否开始一个对象成员：带引号的键（跳到配对的结束定界符，后面是 {@code :}），或后面跟冒号的裸键。
	 * 位置上是 {@code }} 或输入末尾时为假。
	 * @param self 解析器
	 * @param nextMemberIdx 成员起点相对游标的偏移量
	 * @see parse_string.py:423-442 _object_member_starts_at
	 */
	static boolean objectMemberStartsAt(JsonParser self, int nextMemberIdx) {
		if (PyStr.in(self.getCharAt(nextMemberIdx), "}") || self.getCharAt(nextMemberIdx) == null) {
			return false;
		}

		String nextMember = self.getCharAt(nextMemberIdx);
		if (ParserConstants.isStringDelimiter(nextMember)) {
			String keyEndDelimiter = matchingStringDelimiter(nextMember);
			int keyEndIdx = self.skipToCharacter(keyEndDelimiter, nextMemberIdx + 1);
			if (!keyEndDelimiter.equals(self.getCharAt(keyEndIdx))) {
				return false;
			}
			int afterKeyIdx = self.scrollWhitespaces(keyEndIdx + 1);
			return ":".equals(self.getCharAt(afterKeyIdx));
		}

		if (nextMember != null && (PyStr.isAlNum(nextMember) || "_".equals(nextMember))) {
			return bareKeyIsFollowedByColon(self, nextMemberIdx);
		}

		return false;
	}

	/**
	 * {@link #handleRightDelimiterCandidate} 的返回值（{@code tuple[bool, str | None, bool]}）。
	 * @param handled 是否把当前的右定界符当作字符串内容处理掉了（{@code handled_delimiter}）
	 * @param nextChar 新的当前字符（{@code char}）
	 * @param shouldBreak 是否应停止扫描循环（{@code should_break}）
	 */
	record DelimiterDecision(boolean handled, String nextChar, boolean shouldBreak) {

	}

	/**
	 * 扫描循环在游标处遇到右定界符时调用：判断它真的结束字符串，还是因为放错了位置 / 后面跟着下一个成员等原因要当作字面量留在字符串里。
	 *
	 * <p>
	 * 依次处理：重复的定界符（{@code ""a""} 的第二个）；缺左引号的对象值（往后找，发现是下一个键的起点才停）；
	 * 上一次标记的 {@code unmatched_delimiter}（直接当字面量追加）。然后从游标 + 1 往后扫到下一个定界符或"有意义的"字符为止，
	 * 再按扫到的字符与上下文分支处理：对象值里的逗号、后面只有空白的右定界符（结束字符串）、对象值里放错位置的引号、
	 * 数组里成对的引号、对象键里的引号。
	 *
	 * <p>
	 * 原版第 492–497 行的 if 条件少写了一个右括号：{@code or (ContextValues.OBJECT_VALUE in ... and next_c == "}"}
	 * 没有闭合，后面两个 {@code or (...)} 都落在它里面。按 Python 的运算规则，实际含义是四个条件用 {@code or} 连接
	 * （{@code and} 比 {@code or} 优先），这里按实际含义写，不照括号位置直译。
	 *
	 * @param self 解析器
	 * @param state 解析状态
	 * @param char_ 当前字符（右定界符）
	 * @return 是否处理了定界符、新的当前字符、是否应停止循环
	 * @see parse_string.py:445-566 _handle_right_delimiter_candidate
	 */
	static DelimiterDecision handleRightDelimiterCandidate(JsonParser self, StringParseState state, String char_) {
		String outerRstringDelimiter = outerRstringDelimiter(state);

		// 解析字符串时遇到重复的引号，忽略它
		if (state.doubledQuotes && outerRstringDelimiter.equals(self.getCharAt(1))) {
			self.index += 1;
			return new DelimiterDecision(true, char_, false);
		}

		if (state.missingQuotes && self.context.current == ContextValues.OBJECT_VALUE) {
			int i = 1;
			String nextC = self.getCharAt(i);
			while (nextC != null && !PyStr.in(nextC, outerRstringDelimiter, state.lstringDelimiter)) {
				i += 1;
				nextC = self.getCharAt(i);
			}
			if (nextC != null) {
				i += 1;
				i = self.scrollWhitespaces(i);
				if (":".equals(self.getCharAt(i))) {
					// 缺引号的对象值里遇到了定界符，但它是下一个键的开始：在这里停下
					self.index -= 1;
					String nextChar = self.getCharAt();
					return new DelimiterDecision(false, nextChar, true);
				}
			}
			return new DelimiterDecision(false, char_, false);
		}

		if (state.unmatchedDelimiter) {
			state.unmatchedDelimiter = false;
			String nextChar = appendLiteralChar(self, state, char_);
			return new DelimiterDecision(true, nextChar, false);
		}

		int i = 1;
		String nextC = self.getCharAt(i);
		boolean checkCommaInObjectValue = true;
		while (nextC != null && !PyStr.in(nextC, outerRstringDelimiter, state.lstringDelimiter)) {
			if (checkCommaInObjectValue && PyStr.isAlpha(nextC)) {
				checkCommaInObjectValue = false;
			}
			// 原版这里少一个右括号，实际含义是下面四个条件用 or 连接
			if ((self.context.context.contains(ContextValues.OBJECT_KEY) && PyStr.in(nextC, ":", "}"))
					|| (self.context.context.contains(ContextValues.OBJECT_VALUE) && "}".equals(nextC))
					|| (self.context.context.contains(ContextValues.ARRAY) && PyStr.in(nextC, "]", ","))
					|| (checkCommaInObjectValue && self.context.current == ContextValues.OBJECT_VALUE && ",".equals(nextC))) {
				break;
			}
			i += 1;
			nextC = self.getCharAt(i);
		}
		if (",".equals(nextC) && self.context.current == ContextValues.OBJECT_VALUE) {
			i += 1;
			i = self.skipToCharacter(outerRstringDelimiter, i);
			nextC = self.getCharAt(i);
			i += 1;
			i = self.scrollWhitespaces(i);
			nextC = self.getCharAt(i);
			if (PyStr.in(nextC, "}", ",")) {
				// 解析字符串时遇到一个放错位置的引号：它本该结束字符串，但在这里另有含义，忽略它
				String nextChar = appendLiteralChar(self, state, char_);
				return new DelimiterDecision(true, nextChar, false);
			}
		}
		else if (outerRstringDelimiter.equals(nextC) && !"\\".equals(self.getCharAt(i - 1))) {
			if (onlyWhitespaceUntil(self, i) && !(self.context.current == ContextValues.OBJECT_VALUE
					&& quotedObjectMemberFollows(self, i))) {
				return new DelimiterDecision(false, char_, true);
			}
			if (self.context.current == ContextValues.OBJECT_VALUE) {
				if (quotedObjectMemberFollows(self, i)) {
					// 解析字符串时遇到一个放错位置的引号：它本该结束字符串，但在这里另有含义，忽略它
					String nextChar = appendLiteralChar(self, state, char_);
					return new DelimiterDecision(true, nextChar, false);
				}
				i = self.skipToCharacter(outerRstringDelimiter, i + 1);
				i += 1;
				nextC = self.getCharAt(i);
				while (nextC != null && !":".equals(nextC)) {
					if (PyStr.in(nextC, ",", "]", "}")
							|| (outerRstringDelimiter.equals(nextC) && !"\\".equals(self.getCharAt(i - 1)))) {
						break;
					}
					i += 1;
					nextC = self.getCharAt(i);
				}
				if (!":".equals(nextC)) {
					// 解析字符串时遇到一个放错位置的引号：它本该结束字符串，但在这里另有含义，忽略它
					state.unmatchedDelimiter = !state.unmatchedDelimiter;
					String nextChar = appendLiteralChar(self, state, char_);
					return new DelimiterDecision(true, nextChar, false);
				}
			}
			else if (self.context.current == ContextValues.ARRAY) {
				boolean evenDelimiters = outerRstringDelimiter.equals(nextC);
				while (outerRstringDelimiter.equals(nextC)) {
					// 参数是列表：右定界符与 "]" 各是一个目标
					i = self.skipToCharacter(List.of(outerRstringDelimiter, "]"), i + 1);
					nextC = self.getCharAt(i);
					if (!outerRstringDelimiter.equals(nextC)) {
						evenDelimiters = false;
						break;
					}
					i = self.skipToCharacter(List.of(outerRstringDelimiter, "]"), i + 1);
					nextC = self.getCharAt(i);
				}
				if (evenDelimiters) {
					// 数组上下文里解析字符串时，发现一段加了引号的内容：它本该结束字符串，但在这里另有含义，忽略它
					state.unmatchedDelimiter = !state.unmatchedDelimiter;
					String nextChar = appendLiteralChar(self, state, char_);
					return new DelimiterDecision(true, nextChar, false);
				}
				return new DelimiterDecision(false, char_, true);
			}
			else if (self.context.current == ContextValues.OBJECT_KEY) {
				// 对象键上下文里解析字符串时，发现一段加了引号的内容：它本该结束字符串，但在这里另有含义，忽略它
				String nextChar = appendLiteralChar(self, state, char_);
				return new DelimiterDecision(true, nextChar, false);
			}
		}

		return new DelimiterDecision(false, char_, false);
	}

	/**
	 * 字符串解析的扫描循环：从游标处逐个字符往后扫，把属于字符串内容的字符累积到 {@code state.string_acc}，
	 * 直到遇到真正结束字符串的右定界符，或上下文表明字符串到此为止（缺引号时的 {@code :} {@code ,} {@code ]} {@code }} 等），或输入末尾。
	 *
	 * <p>
	 * 每一轮依次检查：缺引号时的停止条件；低位的弯引号 {@code „} 与 {@code ”}（进入 / 离开低位弯引号区间）；等着保留的行内容器；
	 * 对象值里的逗号（归类后决定停下、引出容器，还是留在字符串里）；行内容器栈（栈顶配对的闭合符留在字符串里）；
	 * 对象值里的 {@code }}（先看累积字符串里有没有未配对的 {@code {}，再往后判断右定界符是否缺失）；
	 * 数组上下文里的 {@code ]}；对象值里 {@code }} 后面的代码围栏。然后把当前字符追加进累积字符串并前进一位，
	 * 再处理转义序列、对象键里的 {@code :}、低位弯引号区间里的 {@code "}，最后把右定界符交给
	 * {@link #handleRightDelimiterCandidate} 判断。
	 *
	 * <p>
	 * 原版三处 {@code not self.stream_stable and …}：本移植不做流式稳定模式，{@code stream_stable} 恒为假，
	 * 这些条件恒为真，直接去掉、只保留后面的条件；输入末尾处 {@code if self.stream_stable and …} 的分支
	 * （第 726–727 行，去掉末尾的反斜杠）整个删去。
	 *
	 * @param self 解析器
	 * @param state 解析状态
	 * @return 停下时的当前字符；到输入末尾时为 null
	 * @see parse_string.py:569-765 _scan_string_body
	 */
	static String scanStringBody(JsonParser self, StringParseState state) {
		String outerRstringDelimiter = outerRstringDelimiter(state);
		String char_ = self.getCharAt();
		while (char_ != null && (!outerRstringDelimiter.equals(char_) || inLowSmartQuoteSpan(state))) {
			if (state.missingQuotes) {
				if (self.context.current == ContextValues.OBJECT_KEY && (":".equals(char_) || PyStr.isSpace(char_))) {
					// 对象键上下文里缺左定界符的字符串：遇到 : 或空白，在这里停下
					break;
				}
				if (self.context.current == ContextValues.ARRAY && PyStr.in(char_, "]", ",")) {
					// 数组上下文里缺左定界符的字符串：遇到 ] 或 ,，在这里停下
					break;
				}
			}
			if ("„".equals(char_) && (state.stringAcc.length() == 0 || !"\\".equals(lastChar(state.stringAcc)))) {
				pushLowSmartQuoteSpan(state);
				char_ = appendLiteralChar(self, state, char_);
				continue;
			}
			if (inLowSmartQuoteSpan(state) && "”".equals(char_)) {
				popLowSmartQuoteSpan(state);
				char_ = appendLiteralChar(self, state, char_);
				continue;
			}
			if (state.pendingInlineContainer && isInlineContainerOpener(char_)
					&& (state.stringAcc.length() == 0 || !"\\".equals(lastChar(state.stringAcc)))) {
				Integer containerEndIdx = skipInlineContainer(self, 0);
				if (containerEndIdx != null) {
					// 对象值上下文里解析字符串时，遇到一个属于字符串的平衡行内容器，保留它
					state.pendingInlineContainer = false;
					state.inlineContainerStack.clear();
					state.stringAcc.append(self.slice(self.index, self.index + containerEndIdx));
					self.index += containerEndIdx;
					char_ = self.getCharAt();
					continue;
				}
			}
			// 原版：not self.stream_stable and …（stream_stable 恒为假，条件恒真，去掉）
			if (self.context.current == ContextValues.OBJECT_VALUE && ",".equals(char_) && !state.pendingInlineContainer
					&& state.inlineContainerStack.isEmpty()) {
				CommaClassification commaClassification = ObjectValueContext.classifyObjectValueComma(self);
				if (commaClassification == CommaClassification.MEMBER) {
					// 对象值上下文里缺右定界符的字符串：遇到一个开始下一个对象成员的逗号，在这里停下
					break;
				}
				state.pendingInlineContainer = commaClassification == CommaClassification.CONTAINER;
				// 对象值上下文里解析字符串时，遇到一个属于字符串的逗号，保留它
				char_ = appendLiteralChar(self, state, char_);
				continue;
			}
			InlineContainerUpdate update = ObjectValueContext.updateInlineContainerStack(char_,
					state.pendingInlineContainer, state.inlineContainerStack);
			state.pendingInlineContainer = update.pendingInlineContainer();
			if (update.keepChar()) {
				char_ = appendLiteralChar(self, state, char_);
				continue;
			}
			// 原版：not self.stream_stable and …（stream_stable 恒为假，条件恒真，去掉）
			if (self.context.current == ContextValues.OBJECT_VALUE && "}".equals(char_)
					&& (state.stringAcc.length() == 0 || !outerRstringDelimiter.equals(lastChar(state.stringAcc)))) {
				boolean keptInlineCloser = false;
				int braceBalance = 0;
				// for acc_char in reversed(state.string_acc)：按码点倒序遍历累积字符串
				for (int end = state.stringAcc.length(); end > 0;) {
					int accChar = state.stringAcc.codePointBefore(end);
					end -= Character.charCount(accChar);
					if (accChar == '}') {
						braceBalance += 1;
					}
					else if (accChar == '{') {
						if (braceBalance == 0) {
							char_ = appendLiteralChar(self, state, char_);
							keptInlineCloser = true;
							break;
						}
						braceBalance -= 1;
					}
				}
				if (keptInlineCloser) {
					continue;
				}
				boolean rstringDelimiterMissing = true;
				self.skipWhitespaces();
				if ("\\".equals(self.getCharAt(1))) {
					rstringDelimiterMissing = false;
				}
				int i = self.skipToCharacter(outerRstringDelimiter, 1);
				String nextC = self.getCharAt(i);
				if (nextC != null) {
					i += 1;
					i = self.scrollWhitespaces(i);
					nextC = self.getCharAt(i);
					if (nextC == null || PyStr.in(nextC, ",", "}")) {
						rstringDelimiterMissing = false;
					}
					else {
						i = self.skipToCharacter(state.lstringDelimiter, i);
						nextC = self.getCharAt(i);
						if (nextC == null) {
							rstringDelimiterMissing = false;
						}
						else {
							i = self.scrollWhitespaces(i + 1);
							nextC = self.getCharAt(i);
							if (nextC != null && !":".equals(nextC)) {
								rstringDelimiterMissing = false;
							}
						}
					}
				}
				else {
					i = self.skipToCharacter(":", 1);
					nextC = self.getCharAt(i);
					if (nextC != null) {
						break;
					}
					i = self.scrollWhitespaces(1);
					int j = self.skipToCharacter("}", i);
					if (j - i > 1) {
						rstringDelimiterMissing = false;
					}
				}
				if (rstringDelimiterMissing) {
					// 对象值上下文里缺左定界符的字符串：遇到 , 或 } 且无法确定存在右定界符，在这里停下
					break;
				}
			}
			// 原版：not self.stream_stable and …（stream_stable 恒为假，条件恒真，去掉）
			if ("]".equals(char_) && self.context.context.contains(ContextValues.ARRAY)
					&& (state.stringAcc.length() == 0 || !outerRstringDelimiter.equals(lastChar(state.stringAcc)))) {
				int i = self.skipToCharacter(outerRstringDelimiter, 0);
				if (self.getCharAt(i) == null) {
					break;
				}
			}
			if (self.context.current == ContextValues.OBJECT_VALUE && "}".equals(char_)) {
				int i = self.scrollWhitespaces(1);
				String nextC = self.getCharAt(i);
				if ("`".equals(nextC) && "`".equals(self.getCharAt(i + 1)) && "`".equals(self.getCharAt(i + 2))) {
					if (braceBeforeCodeFenceBelongsToString(self, state, i)) {
						// 对象值上下文里解析字符串时，在 } 后面遇到一段字面量围栏片段，保留在字符串里
						char_ = appendLiteralChar(self, state, char_);
						continue;
					}
					// 对象值上下文里解析字符串时，遇到一个在代码围栏之前结束对象的 }，在这里停下
					break;
				}
				if (nextC == null) {
					// 对象值上下文里解析字符串时，遇到一个结束对象的 }，在这里停下
					break;
				}
			}
			state.stringAcc.append(char_);
			self.index += 1;
			char_ = self.getCharAt();
			if (char_ == null) {
				// 原版这里是 if self.stream_stable and … 去掉末尾反斜杠的分支，整个删去
				break;
			}
			if (state.stringAcc.length() > 0 && "\\".equals(lastChar(state.stringAcc))) {
				NormalizeResult escape = normalizeEscapeSequence(self, state, char_);
				char_ = escape.nextChar();
				if (escape.handled()) {
					continue;
				}
			}
			if (":".equals(char_) && !state.missingQuotes && self.context.current == ContextValues.OBJECT_KEY) {
				int i = self.skipToCharacter(state.lstringDelimiter, 1);
				String nextC = self.getCharAt(i);
				if (nextC != null) {
					i += 1;
					i = self.skipToCharacter(outerRstringDelimiter, i);
					nextC = self.getCharAt(i);
					if (nextC != null) {
						i += 1;
						i = self.scrollWhitespaces(i);
						String ch = self.getCharAt(i);
						if (PyStr.in(ch, ",", "}")) {
							// 对象键上下文里缺右定界符的字符串：遇到 , 或 }，在这里停下
							break;
						}
					}
				}
				else {
					// 对象键上下文里缺右定界符的字符串：遇到 :，在这里停下
					break;
				}
			}
			if (inLowSmartQuoteSpan(state) && "\"".equals(char_)) {
				popLowSmartQuoteSpan(state);
				char_ = appendLiteralChar(self, state, char_);
				continue;
			}
			if (outerRstringDelimiter.equals(char_) && state.stringAcc.length() > 0
					&& !"\\".equals(lastChar(state.stringAcc))) {
				DelimiterDecision decision = handleRightDelimiterCandidate(self, state, char_);
				char_ = decision.nextChar();
				if (decision.shouldBreak()) {
					break;
				}
				if (decision.handled()) {
					continue;
				}
			}
		}
		return char_;
	}

	/**
	 * 字符串解析的收尾：扫描循环停下后，决定游标是否越过右定界符、去掉末尾的空白，返回累积的字符串。
	 *
	 * <p>
	 * 极端情况：对象键缺引号、停在一个空白字符上时，跳过空白后若不是 {@code :} 也不是 {@code ,}
	 * （LLM 写了注释而不是合法的字符串），返回空串。停下的位置不是右定界符：说明漏了闭合引号，去掉末尾空白；
	 * 是右定界符：游标前进一位越过它。缺引号、或字符串以换行结尾时，再去掉一次末尾空白。
	 *
	 * <p>
	 * 原版两处 {@code if not self.stream_stable:}（第 783 行、第 791 行）：{@code stream_stable} 恒为假，条件恒成立，
	 * 去掉条件、保留其中的语句。
	 *
	 * @param self 解析器
	 * @param state 解析状态
	 * @param char_ 扫描循环停下时的当前字符；到输入末尾时为 null
	 * @return 解析出的字符串
	 * @see parse_string.py:768-794 _finalize_string_result
	 */
	static String finalizeStringResult(JsonParser self, StringParseState state, String char_) {
		String outerRstringDelimiter = outerRstringDelimiter(state);
		if (char_ != null && state.missingQuotes && self.context.current == ContextValues.OBJECT_KEY
				&& PyStr.isSpace(char_)) {
			// 解析字符串时处理一个极端情况：LLM 写了注释而不是合法的字符串，作废这个字符串，返回空值
			self.skipWhitespaces();
			if (!PyStr.in(self.getCharAt(), ":", ",")) {
				return "";
			}
		}

		if (!outerRstringDelimiter.equals(char_)) {
			// 解析字符串时漏掉了闭合引号，忽略
			rstrip(state.stringAcc);
		}
		else {
			self.index += 1;
		}

		if (state.missingQuotes || (state.stringAcc.length() > 0 && "\n".equals(lastChar(state.stringAcc)))) {
			rstrip(state.stringAcc);
		}

		return state.stringAcc.toString();
	}

	/**
	 * {@code state.string_acc.rstrip()}：去掉累积字符串末尾的空白，按码点。
	 * 空白与 Python 的 {@code str.rstrip()} 一致（它和 {@code isspace()} 用同一张表），即 {@link PyStr#isSpace(String)}。
	 * @see parse_string.py:787、:792 state.string_acc.rstrip()
	 */
	private static void rstrip(StringBuilder sb) {
		while (sb.length() > 0 && PyStr.isSpace(lastChar(sb))) {
			removeLastCodePoint(sb);
		}
	}

	/**
	 * {@code all(c in "0123456789abcdefABCDEF" for c in next_chars)}：每个字符都是这十六进制数字之一。
	 * 用显式的字符集而不是 {@code Character.digit(cp, 16)}：后者对全角数字这类字符也返回非负值，比 Python 的 {@code in} 宽。
	 * {@code next_chars} 来自 {@link JsonParser#slice}，按码点逐个判断。
	 */
	private static boolean allHexDigits(String nextChars) {
		for (int i = 0; i < nextChars.length(); ) {
			int codePoint = nextChars.codePointAt(i);
			if (HEX_DIGITS.indexOf(codePoint) < 0) {
				return false;
			}
			i += Character.charCount(codePoint);
		}
		return true;
	}

	/** {@code "0123456789abcdefABCDEF"}。 */
	private static final String HEX_DIGITS = "0123456789abcdefABCDEF";

	/**
	 * {@code len(s)}：按码点计的长度。
	 */
	private static int codePointCount(String s) {
		return s.codePointCount(0, s.length());
	}

	/**
	 * {@code state.string_acc[:-1] + chr(int(next_chars, 16))}：去掉最后一个码点，再按码点追加 {@code codePoint}，
	 * 这样孤立代理项的码点也能原样追加（{@code chr(...)} 的 Java 对应是 {@link StringBuilder#appendCodePoint(int)}）。
	 */
	private static void replaceLastCodePointWith(StringBuilder sb, int codePoint) {
		removeLastCodePoint(sb);
		sb.appendCodePoint(codePoint);
	}

	/**
	 * {@code state.string_acc[:-1]}：去掉 {@link StringBuilder} 的最后一个**码点**。
	 *
	 * <p>
	 * 如果最后一个字符是非 BMP 字符，它占两个 {@code char}（一对代理项），只删一个 {@code char} 会留下半个字符；
	 * 所以先看末尾是不是低位代理项、前面是不是与它配对的高位代理项，是就删两个，否则删一个。
	 * 调用它的几处（{@link #normalizeEscapeSequence}、{@link #rstrip}）末尾一定是一个 BMP 字符（反斜杠或空白），
	 * 实际只会走删一个的分支；按码点删除是为了与原版的 {@code [:-1]}（去掉最后一个字符）在语义上保持一致，
	 * 调用方不必先确认末尾不是非 BMP 字符。
	 */
	private static void removeLastCodePoint(StringBuilder sb) {
		int length = sb.length();
		if (length == 0) {
			return;
		}
		int codePointSize = Character.isLowSurrogate(sb.charAt(length - 1)) && length >= 2
				&& Character.isHighSurrogate(sb.charAt(length - 2)) ? 2 : 1;
		sb.delete(length - codePointSize, length);
	}

	/**
	 * {@code state.string_acc[:-1] + char}：去掉最后一个码点，再追加 {@code char}。
	 */
	private static void replaceLastWith(StringBuilder sb, String char_) {
		removeLastCodePoint(sb);
		sb.append(char_);
	}

	/**
	 * {@code state.string_acc[-1]}：最后一个码点的字符串。
	 * 累积字符串为空时返回 null（原版的 {@code and state.string_acc} 先挡住了空串，不会对它取 {@code [-1]}）。
	 */
	private static String lastChar(StringBuilder sb) {
		int length = sb.length();
		if (length == 0) {
			return null;
		}
		// 末尾是低位代理项时，它和前面的高位代理项合起来是一个码点
		int start = Character.isLowSurrogate(sb.charAt(length - 1)) && length >= 2
				&& Character.isHighSurrogate(sb.charAt(length - 2)) ? length - 2 : length - 1;
		return sb.substring(start);
	}

	/**
	 * {@link #prepareStringEntry(JsonParser)} 的返回值：状态与直接结果（{@code tuple[StringParseState | None, object]}）。
	 * {@code state} 为 null 表示没有创建状态；{@code directResult} 为 {@link #NO_DIRECT_RESULT} 表示需要继续扫描。
	 * @param state 解析状态，可为 null
	 * @param directResult 直接结果
	 */
	record EntryResult(StringParseState state, Object directResult) {
	}

	/**
	 * {@link #normalizeEscapeSequence} 的返回值（{@code tuple[bool, str | None]}）。
	 * @param handled 是否已处理
	 * @param nextChar 下一个字符（或原字符）
	 */
	record NormalizeResult(boolean handled, String nextChar) {
	}

}
