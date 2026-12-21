package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * {@link JsonParser} 的取字符 / 空白辅助方法测试，对照 json_parser.py。
 */
class JsonParserHelpersTest {

	@Test
	void charHelpersMatchPython() {
		JsonParser p = new JsonParser("a b{\nc"); // a(0) 空格(1) b(2) {(3) 换行(4) c(5)
		assertEquals("a", p.getCharAt(0));
		assertNull(p.getCharAt(-1));
		assertEquals("c", p.getCharAt(5));
		assertEquals(2, p.scrollWhitespaces(1)); // 从下标 1 的空格滚到 b：偏移 2（原版返回的是下标偏移，不是跳过的个数）
		assertEquals(0, p.index); // scroll 不移动 index
		p.index = 3;
		p.skipWhitespaces();
		assertEquals(3, p.index);
		p.index = 1;
		p.skipWhitespaces();
		assertEquals(2, p.index);
		assertEquals(3, p.skipToCharacter("c", 0)); // b → c 的距离
		assertEquals(4, p.skipToCharacter("z", 0)); // 找不到 → 到末尾的距离
		JsonParser q = new JsonParser("a\\\"b\"c"); // a \ " b " c
		assertEquals(4, q.skipToCharacter("\"", 0)); // 被转义的引号不算
		assertEquals(3, q.skipToCharacter("b", 0));
		// 原版 skip_to_character 对 str 参数只认整体（"'\"" 找不到这样的两个字符连在一起），对 list 参数才逐个成员匹配
		JsonParser r = new JsonParser("a\"bc");
		assertEquals(4, r.skipToCharacter("'\"", 0)); // str 形式：找不到 → 到末尾的距离
		assertEquals(1, r.skipToCharacter(List.of("'", "\""), 0)); // list 形式：引号是目标
	}

	// skip_to_character 的两种参数形式（原版实跑）：str 整体是一个目标，list 的每个成员整体是一个目标
	@Test
	void skipToCharacterDistinguishesStringAndListTargets() {
		JsonParser p = new JsonParser("a\"bc");
		assertEquals(4, p.skipToCharacter("'\"", 0)); // str：没有连续的 '\"" → 到末尾
		assertEquals(4, p.skipToCharacter("'", 0)); // str：找不到单引号
		assertEquals(1, p.skipToCharacter(List.of("\"", "'"), 0)); // list：引号在 1，单引号在 2
		assertEquals(4, p.skipToCharacter(List.of("x"), 0)); // list：找不到 x → 到末尾

		JsonParser q = new JsonParser("\uD83D\uDE00x y"); // 😀 x 空格 y
		assertEquals(3, q.skipToCharacter(List.of("y", "z"), 0)); // 下标按码点计
		assertEquals(4, q.skipToCharacter(List.of("\"", "\\"), 0));
		assertEquals(0, q.skipToCharacter(List.of("\uD83D\uDE00"), 0)); // 非 BMP 成员整体比较能命中
		assertEquals(1, q.skipToCharacter(List.of("x"), 0));
		assertEquals(4, q.skipToCharacter(List.of("\uD83D\uDE00x"), 0)); // 多字符的成员不会命中单个字符

		JsonParser mixed = new JsonParser("a\uD83D\uDE00b\uD840\uDC00c"); // a 😀 b 𠀀 c
		assertEquals(5, mixed.skipToCharacter(List.of("\"", "\\"), 0));
		JsonParser escaped = new JsonParser("\uD83D\uDE00\\x\\\"y"); // 😀 \ x \ " y
		assertEquals(6, escaped.skipToCharacter(List.of("\"", "\\"), 0)); // 引号和反斜杠都被转义，不算
	}

	// 顶层多值合并前的前瞻：下一个非空白字符、或上一个非空白字符是逗号，就算逗号分隔
	@Test
	void commaLookaheadMatchesPython() {
		JsonParser p = new JsonParser("1, 2");
		p.index = 1;
		assertTrue(p.nextTopLevelValueIsCommaSeparated()); // 下一个非空白字符是逗号
		p.index = 3;
		assertTrue(p.nextTopLevelValueIsCommaSeparated()); // 上一个非空白字符是逗号
		JsonParser q = new JsonParser("1 2");
		q.index = 1;
		assertFalse(q.nextTopLevelValueIsCommaSeparated());
		q.index = 0;
		assertFalse(q.nextTopLevelValueIsCommaSeparated()); // 开头没有上一个字符
		JsonParser s = new JsonParser("1 2 ");
		s.index = 3;
		assertFalse(s.nextTopLevelValueIsCommaSeparated()); // 一直空白到末尾
		JsonParser t = new JsonParser("1,");
		t.index = 2;
		assertTrue(t.nextTopLevelValueIsCommaSeparated());
	}

	// Python 的 None in STRING_DELIMITERS 为假：getCharAt() 越界返回的 null 不能让 List.of(...).contains(null) 抛 NPE
	@Test
	void stringDelimiterMembershipIsNullSafe() {
		for (String delimiter : ParserConstants.STRING_DELIMITERS) {
			assertTrue(ParserConstants.isStringDelimiter(delimiter), delimiter);
		}
		assertFalse(ParserConstants.isStringDelimiter(null));
		assertFalse(ParserConstants.isStringDelimiter("a"));
	}

	// 字符模型按码点：Python 的字符串是码点序列，emoji 是一个字符（原版 JSONParser("😀x y")：len 4，get_char_at(0) 是 U+1F600）
	@Test
	void codePointModelMatchesPython() {
		JsonParser p = new JsonParser("😀x y");
		assertEquals(4, p.length());
		assertEquals("😀", p.getCharAt(0));
		assertEquals("x", p.getCharAt(1));
		assertEquals(" ", p.getCharAt(2));
		assertEquals("y", p.getCharAt(3));
		assertNull(p.getCharAt(4));
		assertNull(p.getCharAt(5));
		assertEquals("😀", p.charAt(0)); // 绝对下标
		assertEquals("y", p.charAt(3));
		assertNull(p.charAt(4));
		assertNull(p.charAt(-1)); // 负下标不回绕
		assertEquals(0, p.scrollWhitespaces(0));
		assertEquals(1, p.scrollWhitespaces(1));
		assertEquals(3, p.scrollWhitespaces(2));
		assertEquals(3, p.skipToCharacter("y", 0));
		assertEquals(4, p.skipToCharacter("z", 0)); // 找不到：到末尾的码点距离
		assertEquals(4, p.skipToCharacter("\"\\", 0));
		assertEquals(1, p.skipToCharacter("x", 1));
		p.skipWhitespaces();
		assertEquals(0, p.index);

		JsonParser q = new JsonParser(" 😀 x");
		assertEquals(1, q.scrollWhitespaces(0));
		assertEquals(1, q.scrollWhitespaces(1));
		assertEquals(3, q.scrollWhitespaces(2));
		assertEquals(3, q.skipToCharacter("x", 1));
		q.skipWhitespaces();
		assertEquals(1, q.index);

		JsonParser r = new JsonParser("😀\\x\\\"y"); // 😀 \ x \ " y
		assertEquals(6, r.length());
		assertEquals(5, r.skipToCharacter("y", 0));
		assertEquals(6, r.skipToCharacter("z", 0));
		assertEquals(6, r.skipToCharacter("\"\\", 0)); // 引号被转义，不算
		assertEquals(6, r.skipToCharacter("x", 1)); // x 被转义，不算
	}

	// 判断"是不是字母 / 数字"的对象是一个完整码点：𝐀（U+1D400）是字母，𝟏（U+1D7CF）是数字，😀 都不是。
	// 修复前 getCharAt 只给半个代理项，这些判断全是 false
	@Test
	void predicatesSeeTheWholeCodePoint() {
		assertTrue(PyStr.isAlpha(new JsonParser("𝐀").getCharAt(0)));
		assertTrue(PyStr.isDigit(new JsonParser("𝟏").getCharAt(0)));
		assertTrue(PyStr.isAlNum("𝐀"));
		assertFalse(PyStr.isAlpha("😀"));
		assertFalse(PyStr.isDigit("😀"));
		assertFalse(PyStr.isAlNum("😀"));
	}

	// 游标挨着 emoji 时的逗号前瞻 / 回看（下标按码点）
	@Test
	void commaLookaheadAroundANonBmpCharacter() {
		JsonParser nextIsComma = new JsonParser("😀, x");
		nextIsComma.index = 1;
		assertTrue(nextIsComma.nextTopLevelValueIsCommaSeparated()); // 下一个字符是逗号
		nextIsComma.index = 3;
		assertTrue(nextIsComma.nextTopLevelValueIsCommaSeparated()); // 上一个非空白字符是逗号
		JsonParser emojiIsTheNeighbour = new JsonParser("😀 x");
		emojiIsTheNeighbour.index = 1;
		assertFalse(emojiIsTheNeighbour.nextTopLevelValueIsCommaSeparated());
		JsonParser commaBeforeSpace = new JsonParser(", 😀 x");
		commaBeforeSpace.index = 4;
		assertFalse(commaBeforeSpace.nextTopLevelValueIsCommaSeparated()); // 回看跳过空格后停在 emoji 上，不是逗号
	}

	// Python 切片语义，下标按码点计：原版 "a😀b𠀀c" 有 5 个码点（Java 的 UTF-16 长度是 7）
	@Test
	void sliceCountsCodePoints() {
		String s = "a😀b𠀀c";
		JsonParser p = new JsonParser(s);
		assertEquals(5, p.length());
		assertEquals("c", p.getCharAt(4));
		assertEquals(5, p.skipToCharacter("y", 0));
		assertEquals("😀b", p.slice(1, 3));
		assertEquals("𠀀c", p.slice(-2, null));
		assertEquals("b𠀀c", p.slice(2, null));
		assertEquals("a😀", p.slice(null, 2));
		assertEquals("", p.slice(4, 2));
		assertEquals(s, p.slice(0, 99));
		assertEquals("a😀", p.slice(-99, 2));
	}

	// str.find 的下标按码点计：原版 "\"😀x\\\"y\"z" 有 8 个码点（Java 的 UTF-16 长度是 9）
	@Test
	void findCountsCodePoints() {
		JsonParser p = new JsonParser("\"😀x\\\"y\"z"); // " 😀 x \ " y " z
		assertEquals(8, p.length());
		assertEquals(0, p.find("\"", 0));
		assertEquals(4, p.find("\"", 1));
		assertEquals(6, p.find("\"", 5));
		assertEquals(-1, p.find("\"", 7));
		assertEquals(-1, p.find("\"", 99));
		assertEquals(5, p.find("y\"", 0));
		assertEquals(-1, p.find("x\"y", 0));
		assertEquals(1, p.find("😀", 0));
		assertEquals(2, p.find("x", 0));
		p.index = 2;
		assertEquals(0, p.find("\"", 0)); // 起点是绝对下标，与游标无关
	}

	// 原版改写 self.json_str 之后：游标不动，长度与下标都按新文本的码点计
	@Test
	void replacingTheInputRebuildsTheCodePoints() {
		JsonParser p = new JsonParser("a😀b");
		p.index = 3;
		p.replaceJsonStr("x 𝐀");
		assertEquals(3, p.index);
		assertEquals(3, p.length());
		assertEquals("x", p.charAt(0));
		assertEquals("𝐀", p.charAt(2));
		assertNull(p.charAt(3));
		assertNull(p.getCharAt(0)); // 相对没动的游标：已在末尾
		assertEquals("x ", p.slice(0, 2));
	}

}
