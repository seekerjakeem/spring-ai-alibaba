package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

// 字符串解析的扫描部分（任务 4b）：转义、单引号和弯引号、相邻的字符串、裸词
class StringParserBodyTest {

	private static Object repair(String s) {
		return JsonRepair.loads(s, true);
	}

	@Test
	void singleAndSmartQuotesActAsDelimiters() {
		assertEquals(List.of("it's", "x"), repair("['it\\'s', 'x']"));
		assertEquals(List.of("a", "b"), repair("[\u201ca\u201d, \u201cb\u201d]"));
	}

	// 两个字符串之间漏了逗号
	@Test
	void adjacentStringsAreSeparated() {
		assertEquals(List.of("a", "b"), repair("[\"a\" \"b\"]"));
	}

	@Test
	void escapeSequencesAreNormalized() {
		assertEquals(List.of("é"), repair("[\"\\u00e9\"]"));
		assertEquals(List.of("A"), repair("[\"\\x41\"]")); // 十六进制的两位转义
		assertEquals(List.of("\\u00zz"), repair("[\"\\u00zz\"]")); // 不是合法的十六进制，原样保留
		assertEquals(List.of("line\nbreak\ttab\"quote\\slash\\/)"), repair("[\"line\\nbreak\\ttab\\\"quote\\\\slash\\/)]")); // 原版保留 "\/" 的反斜杠
		assertEquals(List.of("\ud800"), repair("[\"\\ud800\"]")); // 孤立代理项
		assertEquals(List.of("\uD835\uDC00"), repair("[\"\\ud835\\udc00\"]")); // 用转义写出的非 BMP 字符
	}

	@Test
	void rawNewlinesAreKept() {
		assertEquals(List.of("a\nb"), repair("[\"a\nb\"]"));
	}

	// 大写的 None 不是空值：原版把它当作缺少引号的字符串
	@Test
	void capitalisedNoneIsABareWord() {
		assertEquals(Arrays.asList(Boolean.TRUE, Boolean.FALSE, "None"), repair("[True, False, None]"));
	}

	@Test
	void bareWordsBecomeStrings() {
		assertEquals(List.of("foo", "bar"), repair("[foo, bar]"));
		assertEquals(List.of("𝐀"), repair("[𝐀]"));
		assertEquals(List.of("123𝐀"), repair("[123𝐀]")); // 数字后面跟字母：数字解析让位给字符串解析
		assertEquals(List.of("𝐀\n𠀀"), repair("[𝐀\n𠀀]"));
	}
}
