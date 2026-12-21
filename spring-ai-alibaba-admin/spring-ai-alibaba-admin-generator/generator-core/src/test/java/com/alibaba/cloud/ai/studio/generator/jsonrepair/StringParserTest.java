package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

// 字符串解析的入口部分（任务 4a）：简单的双引号字符串在这里直接返回结果。
// 带转义的、单引号的字符串需要扫描循环（任务 4b），不在这个测试里
class StringParserTest {

	private static Object repair(String s) {
		return JsonRepair.loads(s, true);
	}

	@Test
	void simpleDoubleQuotedStringsAreReturnedDirectly() {
		assertEquals(List.of("a", "b"), repair("[\"a\", \"b\"]"));
		assertEquals(List.of(""), repair("[\"\"]"));
		assertEquals(List.of("a"), repair("[\"a\"]"));
		assertEquals(List.of("a", "b"), repair("[\"a\",\"b\"]"));
		assertEquals(List.of("a", "b"), repair("[\"a\" , \"b\"]"));
	}

	@Test
	void trailingSeparatorAfterTheLastStringIsTolerated() {
		assertEquals(List.of("a", "b"), repair("[\"a\", \"b\",]"));
	}

	@Test
	void nonBmpAndCjkCharactersSurviveTheFastPath() {
		// 𝐀 U+1D400、𝟏 U+1D7CF、😀 U+1F600、𠀀 U+20000
		assertEquals(List.of("𝐀", "𝟏", "😀", "𠀀"),
				repair("[\"𝐀\", \"𝟏\", \"😀\", \"𠀀\"]"));
		assertEquals(List.of("中文 é 😀"), repair("[\"中文 é 😀\"]"));
	}

	@Test
	void lowercaseLiteralsAreRecognisedByTheEntryPath() {
		// 列表里有 null，不能用 List.of（它不接受 null 元素），所以用 Arrays.asList
		assertEquals(java.util.Arrays.asList(Boolean.TRUE, Boolean.FALSE, null), repair("[true, false, null]"));
	}
}
