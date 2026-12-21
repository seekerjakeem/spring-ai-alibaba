package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * {@link CommentParser} 的测试：整体入口走 {@link JsonRepair#loads(String, boolean)} 的修复路径，
 * 各上下文下的停点直接调 {@link JsonParser#parseComment()}。
 * 期望值都用原版 0.60.1 实跑核对过。
 */
class CommentParserTest {

	// 注释被跳过，剩下没有任何结构，于是得到空串
	@Test
	void commentsAreSkipped() {
		for (String s : new String[] { "# just a comment", "// just a comment", "/* block */", "/* pre */ \"after\"" })
			assertEquals("", JsonRepair.loads(s, true), s);
	}

	// 一长串顶层注释、孤立的斜杠与没有闭合的块注释都不会卡住解析，最后同样得到空串
	@Test
	void commentRunsAndOddSlashesEndInAnEmptyString() {
		for (String s : new String[] { "/", "/x", "/*", "/* unclosed", "# a\n// b\n/* c */  ", "/* a */ /* b */ x" })
			assertEquals("", JsonRepair.loads(s, true), s);
	}

	// 上下文非空时注释到结构的定界符为止：数组是 ']'，对象值是 '}'，对象键是 ':'；游标停在定界符上
	@Test
	void lineCommentsStopAtTheDelimiterOfTheSurroundingStructure() {
		JsonParser array = new JsonParser("# a] b");
		array.context.set(ContextValues.ARRAY);
		assertEquals("", array.parseComment());
		assertEquals(3, array.index);

		JsonParser objectValue = new JsonParser("# a} b");
		objectValue.context.set(ContextValues.OBJECT_VALUE);
		assertEquals("", objectValue.parseComment());
		assertEquals(3, objectValue.index);

		JsonParser objectKey = new JsonParser("# a: b");
		objectKey.context.set(ContextValues.OBJECT_KEY);
		assertEquals("", objectKey.parseComment());
		assertEquals(3, objectKey.index);

		// '}' 只对对象值生效：对象键里的注释不因它停下
		JsonParser keyOnly = new JsonParser("# a} b");
		keyOnly.context.set(ContextValues.OBJECT_KEY);
		assertEquals("", keyOnly.parseComment());
		assertEquals(6, keyOnly.index);
	}

	// 以 // 开头的行注释只认换行，不看上下文里的定界符
	@Test
	void doubleSlashCommentEndsAtTheLineBreakOnly() {
		JsonParser line = new JsonParser("// a] b");
		line.context.set(ContextValues.ARRAY);
		assertEquals("", line.parseComment());
		assertEquals(7, line.index);
	}

	// 块注释在结束定界符之后立刻停下：起始定界符里的 '*' 也算数，所以 "/*/" 本身就是一个闭合的注释；
	// 没有闭合就吃到末尾
	@Test
	void blockCommentEndsRightAfterItsClosingDelimiter() {
		JsonParser immediate = new JsonParser("/*/ x");
		immediate.context.set(ContextValues.ARRAY);
		assertEquals("", immediate.parseComment());
		assertEquals(3, immediate.index);

		JsonParser empty = new JsonParser("/**/ x");
		empty.context.set(ContextValues.ARRAY);
		assertEquals("", empty.parseComment());
		assertEquals(4, empty.index);

		JsonParser body = new JsonParser("/* a *// b");
		body.context.set(ContextValues.ARRAY);
		assertEquals("", body.parseComment());
		assertEquals(7, body.index);

		JsonParser unclosed = new JsonParser("/* a");
		unclosed.context.set(ContextValues.ARRAY);
		assertEquals("", unclosed.parseComment());
		assertEquals(4, unclosed.index);
	}

}
