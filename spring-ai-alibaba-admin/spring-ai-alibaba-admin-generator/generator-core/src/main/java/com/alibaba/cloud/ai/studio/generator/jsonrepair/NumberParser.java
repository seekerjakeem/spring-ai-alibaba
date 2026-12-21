/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), json_repair/parse_number.py
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

/**
 * 数字解析：原版把各解析方法拆在单独的文件里，这是 {@code parse_number} 那一个。
 * 数字里允许出现的字符（{@link ParserConstants#NUMBER_CHARS}）收在 {@link ParserConstants} 里。
 *
 * @see parse_number.py:6 NUMBER_CHARS
 * @see parse_number.py:13-38 parse_number
 */
final class NumberParser {

	private NumberParser() {
	}

	/**
	 * 解析数字值：{@code <number>} 是按若干种写法之一表达的合法实数。
	 *
	 * <p>
	 * 从游标处逐个吃进 {@link ParserConstants#NUMBER_CHARS} 里的字符（下划线直接跳过）；在数组里逗号是分隔符，不吃进数字。
	 * 数字后面紧跟字母，说明这其实是字符串：游标退回，交给 {@link JsonParser#parseString()}。
	 * 以 {@code -eE/,} 结尾的数字回滚一个字符再转换；{@code int()} / {@code float()} 转换失败
	 * （对应 Python 的 ValueError）时返回文本本身。
	 *
	 * @param self 解析器（原版的 self）
	 * @return 整数按范围装箱成 Integer / Long / BigInteger，带小数点或指数的是 Double；
	 *         含逗号或转换不了的文本原样返回（String）
	 * @see parse_number.py:13-38 parse_number
	 */
	static Object parse(JsonParser self) {
		StringBuilder numberStr = new StringBuilder();
		String ch = self.getCharAt(0);
		boolean isArray = self.context.current == ContextValues.ARRAY;
		while (ch != null && ParserConstants.NUMBER_CHARS.contains(ch) && (!isArray || !",".equals(ch))) {
			if (!"_".equals(ch)) {
				numberStr.append(ch);
			}
			self.index++;
			ch = self.getCharAt(0);
		}
		if (PyStr.isAlpha(self.getCharAt(0))) {
			// 这其实是字符串，抱歉
			self.index -= numberStr.length();
			return self.parseString();
		}
		String number = numberStr.toString();
		if (!number.isEmpty() && PyStr.in(number.substring(number.length() - 1), "-", "e", "E", "/", ",")) {
			// 数字以对数字 / 货币来说非法的字符结尾：回滚一个
			number = number.substring(0, number.length() - 1);
			self.index--;
		}
		try {
			if (number.contains(",")) {
				return number;
			}
			if (number.contains(".") || number.contains("e") || number.contains("E")) {
				return PyNum.parseFloat(number);
			}
			return PyNum.parseInt(number);
		}
		catch (NumberFormatException e) {
			// 对应原版的 except ValueError
			return number;
		}
	}

}
