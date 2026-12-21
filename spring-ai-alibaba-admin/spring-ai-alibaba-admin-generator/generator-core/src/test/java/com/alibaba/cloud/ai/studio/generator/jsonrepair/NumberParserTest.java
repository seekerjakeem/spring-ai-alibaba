package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigInteger;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * {@link NumberParser} 的测试：直接调 {@link JsonParser#parseNumber()}，对应原版的 {@code JSONParser(s).parse_number()}。
 * 期望值都用原版 0.60.1 实跑核对过。
 */
class NumberParserTest {

	private static Object num(String s) {
		return new JsonParser(s).parseNumber();
	}

	@Test
	void intsAndFloatsAreBoxedLikeTheFastPath() {
		assertEquals(Integer.valueOf(123), num("123"));
		assertEquals(Integer.valueOf(-5), num("-5"));
		assertEquals(Long.valueOf(2147483648L), num("2147483648"));
		assertEquals(Double.valueOf(1.5), num("1.5"));
		assertEquals(Double.valueOf(100000.0), num("1e5"));
	}

	@Test
	void odditiesFollowTheUpstream() {
		assertEquals("1,5", num("1,5")); // 含逗号：原样返回字符串
		assertEquals(Integer.valueOf(1), num("1/")); // 末尾的非法字符被回滚一个，再按整数解析
		assertEquals(Integer.valueOf(5), num("5-")); // 悬空的符号同理
		assertEquals(Integer.valueOf(1), num("1e"));
		assertEquals(Integer.valueOf(1000), num("1_000")); // 数字间的单个下划线被忽略
		assertEquals(Integer.valueOf(7), num("007"));
		assertEquals(Double.valueOf(-0.5), num("-.5"));
		assertEquals(new BigInteger("123456789012345678901234567890"), num("123456789012345678901234567890"));
	}

	// 数组里逗号是元素分隔符，不并入数字：游标停在逗号上，交给调用方
	@Test
	void commaIsNotAbsorbedInsideAnArray() {
		JsonParser p = new JsonParser("1, 5");
		p.context.set(ContextValues.ARRAY);
		assertEquals(Integer.valueOf(1), p.parseNumber());
		assertEquals(1, p.index);
	}

	// 末尾的非法字符被回滚后留在原地：游标指着它，交给调用方
	@Test
	void trailingInvalidCharacterIsLeftToTheCaller() {
		JsonParser p = new JsonParser("1/");
		assertEquals(Integer.valueOf(1), p.parseNumber());
		assertEquals(1, p.index);
		JsonParser q = new JsonParser("1e5e");
		assertEquals(Double.valueOf(100000.0), q.parseNumber());
		assertEquals(3, q.index);
	}

	// int() / float() 转换不了的文本原样返回（对应原版的 ValueError 分支）
	@Test
	void textThatCannotBeConvertedIsReturnedAsIs() {
		assertEquals("1.2.3", num("1.2.3"));
		assertEquals("--5", num("--5"));
		assertEquals(".", num("."));
		assertEquals("", num(""));
	}

	// 带小数点或指数的写法一律按 float() 转换：下划线被去掉，超出范围的指数得到无穷
	@Test
	void floatFormsFollowPythonFloat() {
		assertEquals(Double.valueOf(1.0e-5), num("1e-5"));
		assertEquals(Double.valueOf(0.0), num("0."));
		assertEquals(Double.valueOf(1000.0), num("1_000.0"));
		assertEquals(Double.POSITIVE_INFINITY, num("1e999"));
	}

	// 数字后面紧跟的字符按码点判断。非 BMP 字母 𝐀（U+1D400）、𠀀（U+20000）是字母：数字解析按吃进的字符数回滚，
	// 让位给字符串解析（任务 4 之前是占位异常）。非 BMP 数字 𝟏（U+1D7CF）与 emoji 不是字母：数字照常返回
	@Test
	void astralCharacterAfterDigitsFollowsTheCodePointModel() {
		String a = "𝐀";
		for (ContextValues ctx : new ContextValues[] { ContextValues.ARRAY, ContextValues.OBJECT_VALUE }) {
			for (String text : List.of("123" + a, "123𠀀", "1.5" + a, "123" + a + "x", "-2" + a)) {
				JsonParser p = new JsonParser(text);
				p.context.set(ctx);
				assertThrows(UnsupportedOperationException.class, p::parseNumber, ctx + " " + text);
				assertEquals(0, p.index, ctx + " " + text); // 已回滚到数字开头
			}
			JsonParser underscore = new JsonParser("1_" + a);
			underscore.context.set(ctx);
			assertThrows(UnsupportedOperationException.class, underscore::parseNumber);
			assertEquals(1, underscore.index); // 原版按 number_str 的长度回滚：下划线不计入

			for (String text : List.of("123𝟏", "123😀")) {
				JsonParser p = new JsonParser(text);
				p.context.set(ctx);
				assertEquals(Integer.valueOf(123), p.parseNumber(), ctx + " " + text);
				assertEquals(3, p.index, ctx + " " + text);
			}
			JsonParser thenLetter = new JsonParser("12𝟏x");
			thenLetter.context.set(ctx);
			assertEquals(Integer.valueOf(12), thenLetter.parseNumber());
			assertEquals(2, thenLetter.index);
		}
		JsonParser asArray = new JsonParser("1,5" + a);
		asArray.context.set(ContextValues.ARRAY);
		assertEquals(Integer.valueOf(1), asArray.parseNumber()); // 数组里逗号不并入数字
		assertEquals(1, asArray.index);
		JsonParser asValue = new JsonParser("1,5" + a);
		asValue.context.set(ContextValues.OBJECT_VALUE);
		assertThrows(UnsupportedOperationException.class, asValue::parseNumber);
		assertEquals(0, asValue.index);
	}

}
