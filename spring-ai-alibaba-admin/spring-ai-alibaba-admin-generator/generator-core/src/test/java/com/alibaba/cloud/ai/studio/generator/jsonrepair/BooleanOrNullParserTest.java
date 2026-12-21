package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

/**
 * {@link BooleanOrNullParser} 的测试。
 * 期望值都用原版 0.60.1 实跑核对过。
 */
class BooleanOrNullParserTest {

	// 经 parse_string 的整体入口：任务 4 移植字符串解析之后启用
	@Test
	@Disabled("字符串解析在任务 4 移植")
	void literalsAreRecognisedCaseInsensitively() {
		assertEquals(Boolean.TRUE, new JsonParser("True").parseString());
	}

	@Test
	void helperParsesLiterals() {
		assertEquals(Boolean.TRUE, BooleanOrNullParser.parse(new JsonParser("True")));
		assertEquals(Boolean.FALSE, BooleanOrNullParser.parse(new JsonParser("FALSE")));
		assertNull(BooleanOrNullParser.parse(new JsonParser("null")));
		JsonParser incomplete = new JsonParser("nix");
		assertEquals("", BooleanOrNullParser.parse(incomplete)); // 不完整则回滚并返回空串
		assertEquals(0, incomplete.index); // 游标已回滚到起点
		assertThrows(IllegalStateException.class, () -> BooleanOrNullParser.parse(new JsonParser("x")));
	}

	// 认出字面量后游标恰好停在它后面（parse_string 依赖这一点接着解析）；对不上时游标退回起点
	@Test
	void cursorStopsAfterTheLiteralOrRollsBackToTheStart() {
		JsonParser complete = new JsonParser("trueX");
		assertEquals(Boolean.TRUE, BooleanOrNullParser.parse(complete));
		assertEquals(4, complete.index);

		JsonParser partial = new JsonParser(" nulx");
		partial.index = 1;
		assertEquals("", BooleanOrNullParser.parse(partial));
		assertEquals(1, partial.index);
	}

}
