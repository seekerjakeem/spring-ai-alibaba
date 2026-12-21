/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), json_repair/json_parser.py
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 修复路径的解析器：持有输入、游标与上下文栈，在顶层把输入里的 JSON 值逐个串起来。
 *
 * <p>
 * 只移植 {@code loads()} 走到的路径：schema、strict、stream_stable 与日志相关的分支都已删去，其余控制流与语句顺序照原版。
 * 数字、注释、数组与括号的解析已经接到 {@link NumberParser}、{@link CommentParser}、{@link ArrayParser} 与 {@link ParenthesizedParser}；
 * 字符串解析目前只移植了入口部分（{@link StringParser#prepareStringEntry(JsonParser)}：简单双引号字符串等直接返回结果），
 * 需要进入扫描循环的字符串仍然抛 {@link UnsupportedOperationException}，由任务 4b 接上；
 * 对象的解析方法同样是占位，由后续任务接到各自的解析器。
 *
 * <p>
 * 字符模型按码点。Python 的 {@code str} 是码点序列，emoji、扩展区汉字、数学字母数字这类非 BMP 字符在原版里是一个字符；
 * Java 的 {@code String} 却是 UTF-16 单元序列，同一个字符占两个单元，按 {@code char} 取只会拿到半个代理项
 * （{@link PyStr#isAlpha(String)} 这类判断随之全错）。所以输入不按 {@code char} 访问，而是拆成码点数组
 * {@link #codePoints}：游标 {@link #index} 与一切下标、偏移量、长度都按码点计，取字符统一走 {@link #charAt(int)} /
 * {@link #getCharAt(int)}，返回的字符串恰好是一个完整的码点（BMP 字符 1 个 {@code char}，非 BMP 字符 2 个）。
 *
 * @see json_parser.py:20-322 JSONParser
 */
final class JsonParser {

	/**
	 * 待解析的字符串（self.json_str）。原版在修复对象时会改写它，所以不是 final；
	 * 改写只能走 {@link #replaceJsonStr(String)}，让它与 {@link #codePoints} 保持一致。
	 * @see json_parser.py:56 self.json_str
	 */
	private String jsonStr;

	/**
	 * {@link #jsonStr} 的码点序列（{@code jsonStr.codePoints().toArray()}）。游标与一切下标、偏移量都是这个数组的下标，
	 * 取字符直接从这里取，不按 UTF-16 单元访问 jsonStr。
	 */
	private int[] codePoints;

	/**
	 * 游标：当前正在看的字符的码点下标（self.index）。
	 * @see json_parser.py:62 self.index
	 */
	int index;

	/**
	 * 对象成员解析用的上下文栈，用来处理键或值缺少引号的特殊情况。
	 * @see json_parser.py:64 self.context
	 */
	final JsonContext context = new JsonContext();

	/**
	 * 延后生效的上下文（self.deferred_contexts），见 {@link #parseJson()} 开头。
	 * @see json_parser.py:65 self.deferred_contexts
	 */
	final List<ContextValues> deferredContexts = new ArrayList<>();

	/**
	 * @param jsonStr 待解析的字符串
	 * @throws NullPointerException jsonStr 为 null
	 * @see json_parser.py:46-90 __init__
	 */
	JsonParser(String jsonStr) {
		this.replaceJsonStr(jsonStr);
	}

	/**
	 * 解析整个输入，返回修复后的值。
	 * @see json_parser.py:92-95 parse
	 */
	Object parse() {
		return this.parseTopLevel();
	}

	/**
	 * 顶层解析：输入里有多个连续的 JSON 值时把它们合并成一个数组（重复出现的同类对象视为更新，保留最新的）。
	 *
	 * <p>
	 * 原版的 {@code parse_element} 参数只服务于 schema 路径，删去后这里直接调用 {@link #parseJson()}。
	 *
	 * @see json_parser.py:108-141 _parse_top_level
	 */
	private Object parseTopLevel() {
		Object json = this.parseJson();
		if (this.index < this.length()) {
			// 解析器提前返回了：检查后面还有没有别的 JSON 元素
			List<Object> values = new ArrayList<>();
			values.add(json);
			while (this.index < this.length()) {
				this.context.clear();
				this.deferredContexts.clear();
				boolean isCommaSeparated = this.nextTopLevelValueIsCommaSeparated();
				Object j = this.parseJson();
				if (PyObj.truthy(j)) {
					if (!isCommaSeparated && ObjectComparer.isSameObject(values.get(values.size() - 1), j)) {
						// 重复的对象视为更新：保留最新的值
						values.remove(values.size() - 1);
					}
					else {
						if (!PyObj.truthy(values.get(values.size() - 1))) {
							values.remove(values.size() - 1);
						}
					}
					values.add(j);
				}
				else {
					this.index++;
				}
			}
			// 没有更多元素了：去掉数组，只返回那一个值
			json = values.size() == 1 ? values.get(0) : values;
		}
		return json;
	}

	/**
	 * 判断下一个顶层值是否由逗号与上一个值分隔：往后看第一个非空白字符是逗号，
	 * 或者往前看第一个非空白字符是逗号。
	 * @see json_parser.py:143-151 _next_top_level_value_is_comma_separated
	 */
	boolean nextTopLevelValueIsCommaSeparated() {
		int idx = this.scrollWhitespaces(0);
		if (",".equals(this.getCharAt(idx))) {
			return true;
		}
		idx = this.index - 1;
		while (idx >= 0 && PyStr.isSpace(this.charAt(idx))) {
			idx--;
		}
		return idx >= 0 && ",".equals(this.charAt(idx));
	}

	/**
	 * 解析下一个 JSON 值；到末尾都没有可解析的值时返回空串。
	 *
	 * <p>
	 * 开头对 deferredContexts 的处理原样保留：对象解析会把当前成员的上下文延后到这里才生效
	 * （原版用 {@code with ExitStack()} 逐个 enter，返回或抛异常时逆序 reset）。
	 *
	 * @see json_parser.py:153-204 parse_json
	 */
	Object parseJson() {
		if (!this.deferredContexts.isEmpty()) {
			List<ContextValues> deferredContexts = new ArrayList<>(this.deferredContexts);
			this.deferredContexts.clear();
			int entered = 0;
			try {
				for (ContextValues contextValue : deferredContexts) {
					this.context.set(contextValue);
					entered++;
				}
				return this.parseJson();
			}
			finally {
				for (int i = 0; i < entered; i++) {
					this.context.reset();
				}
			}
		}

		while (true) {
			String ch = this.getCharAt(0);
			// null 表示已经到输入末尾
			if (ch == null) {
				return "";
			}
			// <object> 以 '{' 开头
			if ("{".equals(ch)) {
				this.index++;
				return this.parseObject();
			}
			// <array> 以 '[' 开头
			if ("[".equals(ch)) {
				this.index++;
				return this.parseArray();
			}
			// Python 元组字面量与分组值以 '(' 开头
			if ("(".equals(ch)) {
				// 顶层元组的判定保持保守，免得 "note (clarification):" 这样的行内说明劫持后面的 JSON 块
				if (!this.context.empty || this.topLevelParenthesizedCanStartValue()) {
					return this.parseParenthesized();
				}
				this.index++;
				continue;
			}
			// <string> 以引号开头（上下文非空时，裸露的字母也按字符串处理）
			if (!this.context.empty && (ParserConstants.isStringDelimiter(ch) || PyStr.isAlpha(ch))) {
				return this.parseString();
			}
			// <number> 以 [0-9]、'-' 或 '.' 开头
			if (!this.context.empty && (PyStr.isDigit(ch) || "-".equals(ch) || ".".equals(ch))) {
				return this.parseNumber();
			}
			if (PyStr.in(ch, "#", "/")) {
				return this.parseComment();
			}
			// 其它情况一律跳过，继续往后
			this.index++;
		}
	}

	/**
	 * {@code self.get_char_at()}：原版的 count 有默认值 0，这是不带参数的形式，等价于 {@link #getCharAt(int)} 传 0。
	 * @see json_parser.py:232-237 get_char_at（count: int = 0）
	 */
	String getCharAt() {
		return this.charAt(this.index);
	}

	/**
	 * 返回相对游标 offset 处的字符：恰好一个完整码点的字符串（BMP 字符 1 个 char，非 BMP 字符 2 个 char）；
	 * 越界返回 null（对应 Python 的 None）。负的绝对下标按越界处理：Python 的负下标会从末尾回绕，原版从不依赖这一点。
	 * @see json_parser.py:232-237 get_char_at
	 */
	String getCharAt(int offset) {
		return this.charAt(this.index + offset);
	}

	/**
	 * {@code len(self.json_str)}：输入的长度，按码点计。
	 * @see json_parser.py:110、:115、:271 len(self.json_str)
	 */
	int length() {
		return this.codePoints.length;
	}

	/**
	 * {@code self.json_str[i]}：绝对下标 i 处的字符，即一个完整码点的字符串；越界返回 null。
	 * 负下标不回绕（同 {@link #getCharAt(int)}）。
	 * @see Python 的下标访问（json_parser.py:149、:235、:244-247、:256-259、:275 的 self.json_str[i]）
	 */
	String charAt(int i) {
		return i < 0 || i >= this.codePoints.length ? null : new String(Character.toChars(this.codePoints[i]));
	}

	/**
	 * {@code self.json_str[start:end]}：Python 切片语义，下标按码点计。端点为 null 表示这一侧不设限；
	 * 负数从末尾数；越界钳制到 [0, 长度]；起点不小于终点得到空串。
	 * @see Python 内置切片（parse_object.py:88、:224、:316 与 parse_string.py:231、:607 的 self.json_str[a:b]）
	 */
	String slice(Integer start, Integer end) {
		int length = this.codePoints.length;
		int from = clamp(start == null ? 0 : start, length);
		int to = clamp(end == null ? length : end, length);
		return from >= to ? "" : new String(this.codePoints, from, to - from);
	}

	/**
	 * {@code self.json_str.find(target, from)}：返回 target 第一次出现的码点下标，找不到返回 -1。
	 * from 是绝对下标，与游标无关；为负时按 Python 的切片起点语义（加上长度，仍为负则从 0 起），超出长度返回 -1。
	 * target 按非空对待：原版只有一处调用，传的是单个引号。
	 * @see Python 内置 str.find()（parse_string.py:59 的 json_str.find('"', start)）
	 */
	int find(String target, int from) {
		int length = this.codePoints.length;
		if (from < 0) {
			from = Math.max(from + length, 0);
		}
		int[] targetCodePoints = target.codePoints().toArray();
		// target 还放得下的最后一个起点
		int last = length - targetCodePoints.length;
		for (int i = from; i <= last; i++) {
			if (Arrays.equals(this.codePoints, i, i + targetCodePoints.length, targetCodePoints, 0, targetCodePoints.length)) {
				return i;
			}
		}
		return -1;
	}

	/**
	 * 对应原版的 {@code self.json_str = …}：重新赋值并重建 {@link #codePoints}；游标 {@link #index} 不动。
	 *
	 * @param jsonStr 新的输入
	 * @throws NullPointerException jsonStr 为 null（不把 null 当成空串；{@link JsonRepair#loads(String)} 对 null 输入同样是 NPE）
	 * @see json_parser.py:56 self.json_str（parse_object.py:224、:316 的改写）
	 */
	void replaceJsonStr(String jsonStr) {
		// 先算好再赋值：入参为 null 时在上面抛 NPE，解析器保持原状
		int[] codePoints = jsonStr.codePoints().toArray();
		this.jsonStr = jsonStr;
		this.codePoints = codePoints;
	}

	/**
	 * 快速跳过空白，把游标推到第一个非空白字符上；一路空白到末尾则停在末尾。
	 * @see json_parser.py:239-249 skip_whitespaces
	 */
	void skipWhitespaces() {
		while (this.index < this.length() && PyStr.isSpace(this.charAt(this.index))) {
			this.index++;
		}
	}

	/**
	 * 快速跳过空白，但不移动游标：返回从游标 + idx 到第一个非空白字符的偏移量（相对游标）。
	 * @see json_parser.py:251-262 scroll_whitespaces
	 */
	int scrollWhitespaces(int idx) {
		String ch = this.getCharAt(idx);
		while (ch != null && PyStr.isSpace(ch)) {
			idx++;
			ch = this.getCharAt(idx);
		}
		return idx;
	}

	/**
	 * 从游标 + idx 往后找第一个未被转义的目标字符，返回它相对游标的偏移量（按码点计）；找不到则返回到末尾的码点距离。
	 * 对应原版传入 str 的形式：{@code character} 整体是**一个**目标（原版 {@code {character}}），
	 * 不会把它的每个字符拆开当作目标——多个目标用 {@link #skipToCharacter(List, int)}。
	 * @see json_parser.py:264-291 skip_to_character
	 */
	int skipToCharacter(String character, int idx) {
		return this.skipToCharacter(Set.of(character), idx);
	}

	/**
	 * {@link #skipToCharacter(String, int)} 的列表形式：原版传入 list 时，每个成员整体是一个目标
	 * （{@code ch in targets}，比较的是完整的字符串；成员多于一个字符时永远命中不了单个字符）。
	 * @see json_parser.py:264-291 skip_to_character
	 */
	int skipToCharacter(List<String> characters, int idx) {
		return this.skipToCharacter(new HashSet<>(characters), idx);
	}

	private int skipToCharacter(Set<String> targets, int idx) {
		int i = this.index + idx;
		int n = this.codePoints.length;
		// 当前字符之前连续 '\' 的个数
		int backslashes = 0;
		while (i < n) {
			String ch = this.charAt(i);
			if ("\\".equals(ch)) {
				backslashes++;
				i++;
				continue;
			}
			// 不是反斜杠：若是目标字符且未被转义（反斜杠个数为偶数），就找到了
			if (targets.contains(ch) && backslashes % 2 == 0) {
				return i - this.index;
			}
			// 遇到非反斜杠字符就清零反斜杠计数
			backslashes = 0;
			i++;
		}
		// 找不到：返回到末尾的距离
		return n - this.index;
	}

	/**
	 * 解析字符串值（含缺引号的键 / 值、true / false / null 字面量）。
	 *
	 * <p>
	 * 先走入口部分 {@link StringParser#prepareStringEntry(JsonParser)}：有直接结果（注释、空串、简单双引号字符串、字面量等）就直接返回；
	 * 没有直接结果时需要进入扫描循环（{@code _scan_string_body} + {@code _finalize_string_result}），
	 * 那部分由任务 4b 移植，在此之前抛出 {@link UnsupportedOperationException}。
	 *
	 * @see json_parser.py:43-44 parse_string
	 * @see parse_string.py:797-804 parse_string
	 */
	Object parseString() {
		StringParser.EntryResult entry = StringParser.prepareStringEntry(this);
		if (entry.directResult() != StringParser.NO_DIRECT_RESULT) {
			return entry.directResult();
		}
		// 原版：char = _scan_string_body(self, state); return _finalize_string_result(self, state, char)
		// 扫描循环由任务 4b 移植
		throw new UnsupportedOperationException("not ported yet");
	}

	/**
	 * 解析数组值，右定界符为 ']'（原版 closing_delimiter 的默认值）；实现见 {@link ArrayParser}。
	 * @see json_parser.py:22-28 parse_array
	 * @see parse_array.py:41-112 parse_array
	 */
	List<Object> parseArray() {
		return ArrayParser.parse(this, ']');
	}

	/**
	 * 解析数组值，右定界符由调用方给出（括号元组用 ')'）；实现见 {@link ArrayParser}。
	 * @see json_parser.py:22-28 parse_array
	 * @see parse_array.py:41-112 parse_array
	 */
	List<Object> parseArray(char closingDelimiter) {
		return ArrayParser.parse(this, closingDelimiter);
	}

	/**
	 * 解析对象值。尚未移植。
	 * @see json_parser.py:36-41 parse_object
	 */
	Object parseObject() {
		throw new UnsupportedOperationException("not ported yet");
	}

	/**
	 * 当前的 '(' 是否开始一个显式的 Python 元组字面量（空括号算元组，(1) 这样的单个分组值不算）；实现见 {@link ParenthesizedParser}。
	 * @see json_parser.py:293-294 parenthesized_is_explicit_tuple
	 * @see parser_parenthesized.py:9-79 parenthesized_is_explicit_tuple
	 */
	boolean parenthesizedIsExplicitTuple() {
		return ParenthesizedParser.isExplicitTuple(this);
	}

	/**
	 * 顶层的 '(' 看起来是独立的值而不是行内说明时返回真；实现见 {@link ParenthesizedParser}。
	 * @see json_parser.py:296-297 top_level_parenthesized_can_start_value
	 * @see parser_parenthesized.py:82-168 top_level_parenthesized_can_start_value
	 */
	boolean topLevelParenthesizedCanStartValue() {
		return ParenthesizedParser.topLevelCanStartValue(this);
	}

	/**
	 * 解析括号：按 ')' 为右定界符解析数组；是显式元组或元素数不为 1 时返回数组，否则返回唯一的那个元素。
	 * 原版的 schema、path 参数只服务于 schema 路径，删去。
	 * @see json_parser.py:299-309 parse_parenthesized
	 */
	Object parseParenthesized() {
		boolean explicitTuple = this.parenthesizedIsExplicitTuple();
		this.index++;
		List<Object> values = this.parseArray(')');
		return explicitTuple || values.size() != 1 ? values : values.get(0);
	}

	/**
	 * 解析数字值；实现见 {@link NumberParser}。
	 * @see json_parser.py:33-34 parse_number
	 * @see parse_number.py:13-38 parse_number
	 */
	Object parseNumber() {
		return NumberParser.parse(this);
	}

	/**
	 * 解析注释（以 #、// 或块注释定界符起头）；实现见 {@link CommentParser}。
	 * @see json_parser.py:30-31 parse_comment
	 * @see parse_comment.py:10-77 parse_comment
	 */
	Object parseComment() {
		return CommentParser.parse(this);
	}

	/**
	 * Python 切片端点的钳制：负数加上长度（仍为负则取 0），超过长度取长度。
	 */
	private static int clamp(int index, int length) {
		return index < 0 ? Math.max(index + length, 0) : Math.min(index, length);
	}

}
