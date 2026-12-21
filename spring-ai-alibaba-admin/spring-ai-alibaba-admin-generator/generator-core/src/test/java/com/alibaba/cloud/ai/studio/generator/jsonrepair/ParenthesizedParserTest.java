package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

class ParenthesizedParserTest {

	private static Object repair(String s) {
		return JsonRepair.loads(s, true);
	}

	@Test
	void tuplesBecomeArrays() {
		assertEquals(List.of(Integer.valueOf(1), Integer.valueOf(2)), repair("(1, 2)"));
		assertEquals(List.of(Integer.valueOf(1), Integer.valueOf(2), Integer.valueOf(3)), repair("(1, 2, 3)"));
		assertEquals(new ArrayList<>(), repair("()"));
	}

	@Test
	void groupedValueUnwraps() {
		assertEquals(Integer.valueOf(1), repair("(1)"));
	}

	// (a) 里的 a 交给字符串解析（任务 4 才移植），所以这个测试到任务 4 再启用
	@Test
	@Disabled("字符串解析在任务 4 移植")
	void groupedBareWordUnwraps() {
		assertEquals("", repair("(a)"));
	}

}
