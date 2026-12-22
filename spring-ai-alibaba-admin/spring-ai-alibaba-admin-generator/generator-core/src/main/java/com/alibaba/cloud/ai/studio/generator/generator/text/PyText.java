/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.alibaba.cloud.ai.studio.generator.generator.text;

import com.alibaba.cloud.ai.studio.generator.jsonrepair.PyStr;

/**
 * Python {@code str.strip / lstrip / rstrip} 的 Java 等价物（无参数形式，去掉的是空白）。
 *
 * <p>
 * <b>不能用 {@link String#strip()} 代替</b>：Java 的 {@code String.strip()} 只去掉码点
 * {@code <= U+0020} 的空白，而 Python 的空白集还要宽（含不换行空格 U+00A0、U+2007、U+202F、U+0085 等）。
 * 实测 {@code "  x\t\n".strip()} 会留下 U+00A0，而 Python 的 {@code "  x\t\n".strip()} 得到 {@code "x"}。
 * Dify 的响应解析正是靠这一步先去掉正文前的 U+00A0 才能认出 {@code <think>} 信封，
 * 所以这里按码点逐个判定，空白判定复用 {@link PyStr#isSpace(String)}（与 jsonrepair 包用同一张表，
 * 不重复实现）。
 *
 * <p>
 * 按<b>码点</b>而不是 {@code char} 遍历：代理对（非 BMP 字符）在 Java 里占两个 {@code char}，
 * 按 {@code char} 走会把它们从中间拆开。
 *
 * @see Python 内置 str.strip() / str.lstrip() / str.rstrip()（无参数形式）
 */
public final class PyText {

	private PyText() {
	}

	/**
	 * {@code str.strip()}：去掉两端的空白。
	 *
	 * @param s 输入；{@code null} 与空串同义（返回 {@code ""}）
	 * @return 去掉两端空白后的字符串
	 */
	public static String strip(String s) {
		return rstrip(lstrip(s));
	}

	/**
	 * {@code str.lstrip()}：去掉开头的空白。
	 *
	 * @param s 输入；{@code null} 与空串同义（返回 {@code ""}）
	 * @return 去掉开头空白后的字符串
	 */
	public static String lstrip(String s) {
		if (s == null || s.isEmpty()) {
			return "";
		}
		int start = 0;
		int length = s.length();
		while (start < length) {
			int codePoint = s.codePointAt(start);
			int next = start + Character.charCount(codePoint);
			if (!PyStr.isSpace(s.substring(start, next))) {
				break;
			}
			start = next;
		}
		return s.substring(start);
	}

	/**
	 * {@code str.rstrip()}：去掉结尾的空白。
	 *
	 * @param s 输入；{@code null} 与空串同义（返回 {@code ""}）
	 * @return 去掉结尾空白后的字符串
	 */
	public static String rstrip(String s) {
		if (s == null || s.isEmpty()) {
			return "";
		}
		int end = s.length();
		while (end > 0) {
			int codePoint = s.codePointBefore(end);
			int start = end - Character.charCount(codePoint);
			if (!PyStr.isSpace(s.substring(start, end))) {
				break;
			}
			end = start;
		}
		return s.substring(0, end);
	}

}
