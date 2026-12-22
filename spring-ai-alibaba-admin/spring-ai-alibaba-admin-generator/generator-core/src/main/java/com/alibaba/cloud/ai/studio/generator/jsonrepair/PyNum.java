/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), Python 内置 int() / float()（parse_number.py:35-36 调用）
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import java.math.BigInteger;
import java.util.regex.Pattern;

/**
 * Python 的 int() / float() 的 Java 等价物：先校验写法，再转换；写法不合法时抛 {@link NumberFormatException}
 * （对应 Python 的 ValueError）。
 *
 * <p>
 * 单独校验的原因是两边的接受范围不同：Python 接受 {@code +5}、{@code 1_000}、{@code 5.}、{@code .5}，
 * 而 Double.parseDouble 还接受 {@code 1d}、{@code 0x1p3} 这类 Python 拒绝的写法。
 * 原版只会把 NUMBER_CHARS 里的字符组成的文本传进来，所以不处理 {@code inf} / {@code nan} 这类拼写，
 * 也不接受非 ASCII 的数字字符（Python 的 int() 能认 "١٢٣"，这里的 \d 只匹配 ASCII）。
 *
 * <p>
 * 整数按范围装箱：能放进 int 用 Integer，否则能放进 long 用 Long，否则 BigInteger（与快路径的 Jackson 一致）。
 */
final class PyNum {

	/** Python 允许在两个数字之间写单个下划线：1_000、1_0e3。 */
	private static final Pattern UNDERSCORE_BETWEEN_DIGITS = Pattern.compile("(?<=\\d)_(?=\\d)");

	/**
	 * CPython 默认的 int 与十进制字符串互转的位数上限（{@code sys.get_int_max_str_digits()}）。
	 * @see Python 内置 int()（位数超限时抛 ValueError）
	 */
	private static final int CPYTHON_DIGIT_LIMIT = 4300;

	private static final Pattern INT_SYNTAX = Pattern.compile("[+-]?\\d+");

	private static final Pattern FLOAT_SYNTAX = Pattern.compile("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?");

	private PyNum() {
	}

	/**
	 * int(s)：两端空白忽略；接受正负号与前导零；返回 Integer / Long / BigInteger。
	 *
	 * <p>
	 * 位数超过 CPython 的上限（{@link #CPYTHON_DIGIT_LIMIT}）时抛 {@link NumberFormatException}
	 * （对应 Python 的 {@code int()} 抛的 {@code ValueError}），让 {@link NumberParser#parse} 落到
	 * "转换不了就把文本原样返回"的分支。位数按去掉正负号后的长度算，前导零也算（原版把整个数字串交给
	 * {@code int()}，由 CPython 判断）。
	 *
	 * @see Python 内置 int()（parse_number.py:36 调用）
	 */
	static Object parseInt(String s) {
		String digits = removeUnderscores(s.strip());
		if (!INT_SYNTAX.matcher(digits).matches()) {
			throw new NumberFormatException("not an int: \"" + s + "\"");
		}
		int signOffset = digits.startsWith("+") || digits.startsWith("-") ? 1 : 0;
		if (digits.length() - signOffset > CPYTHON_DIGIT_LIMIT) {
			throw new NumberFormatException("int string conversion is limited to " + CPYTHON_DIGIT_LIMIT + " digits: \"" + s + "\"");
		}
		BigInteger value = new BigInteger(digits);
		if (value.bitLength() <= 31) {
			return value.intValue();
		}
		if (value.bitLength() <= 63) {
			return value.longValue();
		}
		return value;
	}

	/**
	 * float(s)：两端空白忽略；接受 .5、5.、1e3 这类写法；返回 Double（超出范围时为无穷，与 Python 一致）。
	 * @see Python 内置 float()（parse_number.py:35 调用）
	 */
	static Object parseFloat(String s) {
		String number = removeUnderscores(s.strip());
		if (!FLOAT_SYNTAX.matcher(number).matches()) {
			throw new NumberFormatException("not a float: \"" + s + "\"");
		}
		return Double.parseDouble(number);
	}

	private static String removeUnderscores(String s) {
		return UNDERSCORE_BETWEEN_DIGITS.matcher(s).replaceAll("");
	}

}
