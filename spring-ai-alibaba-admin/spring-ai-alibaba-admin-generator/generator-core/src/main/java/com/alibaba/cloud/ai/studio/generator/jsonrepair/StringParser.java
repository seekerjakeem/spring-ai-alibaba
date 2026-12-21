/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), json_repair/parse_string.py
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 字符串解析。原版把字符串解析拆成两段：入口部分先看开头是什么——简单的双引号字符串直接返回结果，
 * 否则准备好状态（{@link StringParseState}）交给后面的扫描循环。
 *
 * <p>
 * 本类目前只移植了**入口部分**与它用到的辅助函数（原版第 14–242 行、第 807–812 行）；
 * 扫描部分（{@code _scan_string_body}、{@code _finalize_string_result} 等）由任务 4b 移植，
 * 需要进入扫描循环的地方暂时抛出 {@link UnsupportedOperationException}。
 *
 * <p>
 * 字符模型按码点：读取输入一律走 {@link JsonParser} 上的 {@code charAt / slice / find / getCharAt}，
 * 不用 Java {@code String} 的 {@code length / charAt / substring} 处理输入文本。
 *
 * @see parse_string.py:14-242 入口部分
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
	 * 行内容器的闭合定界符到它对应的开启符的映射：{@code {"[": "]", "{": "}", "(": ")"}'}）。
	 * 原版是从开启符映射到闭合定界符（{@code {"[": "]", ...}}），这里保持同样的键与值。
	 * 供扫描部分使用。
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
	 * 本任务里调用它的几处（{@link #normalizeEscapeSequence}）末尾一定是反斜杠 {@code \}（一个码点、一个 {@code char}），
	 * 实际只会走删一个的分支；按码点删除是为了让这个辅助方法在扫描部分（任务 4b）里也能原样复用。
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
