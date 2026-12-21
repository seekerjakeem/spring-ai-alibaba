/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), Python 内置 str 方法（json_parser.py、parse_string.py、parse_object.py 等对单字符调用）
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import java.util.Locale;
import java.util.Objects;
import java.util.function.IntPredicate;

/**
 * Python 字符串方法的 Java 等价物。原版大量对单字符调用 isspace / isdigit / isalpha / isalnum，
 * 并依赖切片的负下标与钳制语义，这些在 Java 里没有直接对应，统一收在这里。
 *
 * <p>
 * 四个判断方法都按 Python 的语义实现：非空且每个字符都满足条件才算真（空串一律为假）。
 * 参数为 null（{@code getCharAt()} 越界时的返回值，对应 Python 的 None）时同样返回 false，不抛异常：
 * Python 对"没有字符"的等价物是 {@code ""}，各 {@code is…()} 对它都是假。
 *
 * <p>
 * 与 Python 的已知差异（接受）：isDigit / isAlpha / isAlNum 用 Java 的 Character 判断，在生僻字符上
 * 与 Python 不同——例如 "²" 在 Python 里 isdigit() 为真，而 Character.isDigit 为假；罗马数字这类
 * isnumeric 字符在 Python 里 isalnum() 为真，在 Java 里为假。isSpace 没有这个差异。
 */
final class PyStr {

	private PyStr() {
	}

	/**
	 * str.isspace()：非空且每个字符都是空白。范围是 Unicode 的空格 / 行 / 段分隔符，加上
	 * U+0009–U+000D、U+001C–U+001F、U+0085，与 CPython 的空白字符表一致；比
	 * {@link Character#isWhitespace(char)} 宽（含不换行空格 U+00A0、U+2007、U+202F）。
	 * @see Python 内置 str.isspace()（json_parser.py:149、:245、:257 等处调用）
	 */
	static boolean isSpace(String s) {
		return matchesAll(s, PyStr::isSpaceCodePoint);
	}

	/**
	 * str.isdigit()：非空且每个字符都是数字。
	 * @see Python 内置 str.isdigit()（json_parser.py:197、parser_parenthesized.py:105 等处调用）
	 */
	static boolean isDigit(String s) {
		return matchesAll(s, Character::isDigit);
	}

	/**
	 * str.isalpha()：非空且每个字符都是字母。
	 * @see Python 内置 str.isalpha()（json_parser.py:193、parse_number.py:23 等处调用）
	 */
	static boolean isAlpha(String s) {
		return matchesAll(s, Character::isLetter);
	}

	/**
	 * str.isalnum()：非空且每个字符都是字母或数字。
	 * @see Python 内置 str.isalnum()（parse_string.py:119、:137 等处调用）
	 */
	static boolean isAlNum(String s) {
		return matchesAll(s, codePoint -> Character.isLetter(codePoint) || Character.isDigit(codePoint));
	}

	/**
	 * Python 切片 {@code s[start:end]}：端点为 null 表示这一侧不设限；负下标从末尾数；
	 * 越界钳制到 [0, 长度]；起点不小于终点时得到空串。
	 *
	 * <p>
	 * 下标按码点计：Python 的 len 与下标数的都是码点，emoji 这类非 BMP 字符在 Java 里却占 2 个 char，
	 * 所以先拆成码点再切，不能直接 substring。
	 * @see Python 内置切片（parse_object.py、parse_string.py 等处的 self.json_str[a:b]）
	 */
	static String slice(String s, Integer start, Integer end) {
		int[] codePoints = s.codePoints().toArray();
		int length = codePoints.length;
		int from = clamp(start == null ? 0 : start, length);
		int to = clamp(end == null ? length : end, length);
		return from >= to ? "" : new String(codePoints, from, to - from);
	}

	/**
	 * str.lower()。
	 * @see Python 内置 str.lower()（parse_string.py:138、parse_boolean_or_null.py:9、:22 调用）
	 */
	static String lower(String s) {
		return s.toLowerCase(Locale.ROOT);
	}

	/**
	 * str.upper()。
	 * @see Python 内置 str.upper()
	 */
	static String upper(String s) {
		return s.toUpperCase(Locale.ROOT);
	}

	/**
	 * str.removesuffix(suffix)：以非空的 suffix 结尾才去掉它，否则原样返回。
	 * @see Python 内置 str.removesuffix()（parse_object.py:90 调用）
	 */
	static String removeSuffix(String s, String suffix) {
		return !suffix.isEmpty() && s.endsWith(suffix) ? s.substring(0, s.length() - suffix.length()) : s;
	}

	/**
	 * str.startswith(prefix)。
	 * @see Python 内置 str.startswith()（parse_object.py:94 调用）
	 */
	static boolean startsWith(String s, String prefix) {
		return s.startsWith(prefix);
	}

	/**
	 * {@code ch in [a, b, ...]}。
	 * @see Python 的 in 运算符（json_parser.py:200、parse_string.py:138 等处的列表字面量）
	 */
	static boolean in(String ch, String... options) {
		for (String option : options) {
			if (Objects.equals(ch, option)) {
				return true;
			}
		}
		return false;
	}

	private static boolean matchesAll(String s, IntPredicate test) {
		// null 与空串同义（Python 的 ""）：各 is…() 都为假
		if (s == null || s.isEmpty()) {
			return false;
		}
		for (int i = 0; i < s.length(); ) {
			int codePoint = s.codePointAt(i);
			if (!test.test(codePoint)) {
				return false;
			}
			i += Character.charCount(codePoint);
		}
		return true;
	}

	private static boolean isSpaceCodePoint(int codePoint) {
		int type = Character.getType(codePoint);
		return type == Character.SPACE_SEPARATOR || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR
				|| (codePoint >= 0x09 && codePoint <= 0x0D) || (codePoint >= 0x1C && codePoint <= 0x1F) || codePoint == 0x85;
	}

	private static int clamp(int index, int length) {
		return index < 0 ? Math.max(index + length, 0) : Math.min(index, length);
	}

}
