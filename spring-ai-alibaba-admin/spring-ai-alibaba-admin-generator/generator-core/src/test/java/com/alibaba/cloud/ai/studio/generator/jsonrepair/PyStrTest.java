package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@link PyStr}：Python 字符串方法语义的测试，期望值取自 Python 的实际行为。
 */
class PyStrTest {

	// Python 的 isspace() 比 Java 的 Character.isWhitespace 宽：含不换行空格 U+00A0、U+2007、U+202F
	@Test
	void spaceMatchesPythonIsspace() {
		for (String ch : new String[] { " ", "\t", "\n", "\r", "\u000b", "\u000c", "\u001c", "\u001f", "\u0085", "\u00a0", "\u1680", "\u2000", "\u2007", "\u2028", "\u2029", "\u202f", "\u205f", "\u3000" })
			assertTrue(PyStr.isSpace(ch), "U+" + Integer.toHexString(ch.charAt(0)));
		for (String ch : new String[] { "\u200b", "\ufeff", "a", "0" })
			assertFalse(PyStr.isSpace(ch), "U+" + Integer.toHexString(ch.charAt(0)));
	}

	@Test
	void sliceMatchesPythonSemantics() {
		assertEquals("bc", PyStr.slice("abcd", 1, 3));
		assertEquals("c", PyStr.slice("abcd", -2, -1));
		assertEquals("cd", PyStr.slice("abcd", 2, 9));
		assertEquals("", PyStr.slice("abcd", 3, 1));
		assertEquals("d", PyStr.slice("abcd", -1, null));
		assertEquals("ab", PyStr.slice("abcd", null, 2));
		assertEquals("", PyStr.slice("", -5, 5));
	}

	// Python 切片的下标按码点计："a😀b𠀀c" 在 Python 里长 5（Java 的 UTF-16 长度是 7）
	@Test
	void sliceCountsCodePoints() {
		String s = "a😀b𠀀c";
		assertEquals(7, s.length());
		assertEquals("a", PyStr.slice(s, null, 1));
		assertEquals("😀b", PyStr.slice(s, 1, 3));
		assertEquals("𠀀c", PyStr.slice(s, -2, null));
		assertEquals("a😀", PyStr.slice(s, -99, 2));
		assertEquals("", PyStr.slice(s, 4, 2));
		assertEquals(s, PyStr.slice(s, null, null));
	}

	// 原版把这些方法用在单个字符上；getCharAt() 越界时返回 null，Python 对"没有字符"的等价物是 ""，
	// 各 is…() 一律返回 False，所以空串与 null 都是假
	@Test
	void otherHelpersMatchPython() {
		assertTrue(PyStr.isDigit("5"));
		assertTrue(PyStr.isDigit("٥")); // 阿拉伯-印度数字（Nd）
		assertFalse(PyStr.isDigit("a"));
		assertFalse(PyStr.isDigit("5a"));
		assertTrue(PyStr.isAlpha("Z"));
		assertTrue(PyStr.isAlpha("中"));
		assertFalse(PyStr.isAlpha("5"));
		assertTrue(PyStr.isAlNum("a5"));
		assertTrue(PyStr.isAlNum("5a"));
		assertFalse(PyStr.isAlNum("_"));
		assertFalse(PyStr.isAlNum("5 "));
		assertFalse(PyStr.isSpace(""));
		assertFalse(PyStr.isDigit(""));
		assertFalse(PyStr.isAlpha(""));
		assertFalse(PyStr.isAlNum(""));
		assertEquals("abcé中", PyStr.lower("AbCÉ中"));
		assertEquals("ABCÉSS", PyStr.upper("AbCéß"));
		assertEquals("a", PyStr.removeSuffix("abc", "bc"));
		assertEquals("", PyStr.removeSuffix("abc", "abc"));
		assertEquals("abc", PyStr.removeSuffix("abc", "")); // 空后缀：原样返回
		assertEquals("abc", PyStr.removeSuffix("abc", "x"));
		assertTrue(PyStr.startsWith("abc", "ab"));
		assertFalse(PyStr.startsWith("abc", "bc"));
		assertTrue(PyStr.in("b", "a", "b"));
		assertFalse(PyStr.in("c", "a", "b"));
	}

	// getCharAt() 越界返回 null（对应 Python 的 None）：后续任务会把它的结果直接传给这些方法，
	// 不能抛 NullPointerException，要像 Python 那样得到 False
	@Test
	void nullIsNotASpace() {
		assertFalse(PyStr.isSpace(null));
	}

	@Test
	void nullIsNotADigit() {
		assertFalse(PyStr.isDigit(null));
	}

	@Test
	void nullIsNotAnAlpha() {
		assertFalse(PyStr.isAlpha(null));
	}

	@Test
	void nullIsNotAlNum() {
		assertFalse(PyStr.isAlNum(null));
	}

	// 与 Python 的 str.isdigit / isalpha / isalnum 逐个字符一致。期望值都是 Python 的实际结果。
	// 其中几种是 Java 的 Character.isDigit / isLetter 会判错的：
	//   上标数字、带圈数字（U+00B2、U+2460）是数字；罗马数字、分数、计数单位（U+2167、U+00BC、U+09F4、U+0BF0）不是数字，
	//   但属于"字母数字"；emoji 两者都不是。
	@Test
	void digitAlphaAlNumMatchPythonPerCharacter() {
		check("\u0078", true, false, true, "letter x");
		check("\u00B2", false, true, true, "SUPERSCRIPT TWO");
		check("\u00B9", false, true, true, "SUPERSCRIPT ONE");
		check("\u2460", false, true, true, "CIRCLED DIGIT ONE");
		check("\u2167", false, false, true, "ROMAN NUMERAL EIGHT");
		check("\u00BC", false, false, true, "VULGAR FRACTION ONE QUARTER");
		check("\u09F4", false, false, true, "BENGALI CURRENCY NUMERATOR ONE");
		check("\u0BF0", false, false, true, "TAMIL NUMBER TEN");
		check("\u3007", false, false, true, "IDEOGRAPHIC NUMBER ZERO");
		check("\u0663", false, true, true, "ARABIC-INDIC DIGIT THREE");
		check("\uD835\uDFCF", false, true, true, "MATH BOLD DIGIT ONE");
		check("\uD835\uDC00", true, false, true, "MATH BOLD CAPITAL A");
		check("\uD83D\uDE00", false, false, false, "GRINNING FACE");
		check("\u0035", false, true, true, "ascii digit");
		check("\u4E2D", true, false, true, "CJK");
		check("\u00E9", true, false, true, "e-acute");
		check("\u005F", false, false, false, "underscore");
		check("\u2070", false, true, true, "SUPERSCRIPT ZERO");
		check("\u24EA", false, true, true, "CIRCLED DIGIT ZERO");
	}

	private static void check(String ch, boolean isAlpha, boolean isDigit, boolean isAlNum, String name) {
		assertEquals(isAlpha, PyStr.isAlpha(ch), "isalpha(" + name + ")");
		assertEquals(isDigit, PyStr.isDigit(ch), "isdigit(" + name + ")");
		assertEquals(isAlNum, PyStr.isAlNum(ch), "isalnum(" + name + ")");
	}

}
