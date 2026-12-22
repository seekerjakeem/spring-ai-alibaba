package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * {@link JsonRepair#loads} 整体入口的测试：快路径与修复路径之间的分流。
 */
class JsonRepairTest {

	// 没有任何结构的输入：修复路径逐字符跳过，最后返回空串（与原版一致）
	@Test
	void repairPathReturnsEmptyStringForInputWithoutStructure() {
		for (String s : new String[] { "", "   \n\t ", "just words", "True", "f8" })
			assertEquals("", JsonRepair.loads(s), s);
	}

	// 顶层上下文为空时，数字和引号都不会起头解析，于是被当作悬空片段跳过
	@Test
	void repairPathSkipsDanglingTokens() {
		assertEquals("", JsonRepair.loads("01"));
		assertEquals("", JsonRepair.loads("\"a\nb\""));
	}

	// 原版 loads("null") 走的是 json.loads 快路径并返回 None，不能落进修复路径变成空串；
	// 跳过快路径时修复解析器只是逐字符跳过，得到的才是空串
	@Test
	void jsonNullLiteralIsReturnedAsNull() {
		assertNull(JsonRepair.loads("null"));
		assertNull(JsonRepair.loads(" null\n"));
		assertEquals("", JsonRepair.loads("null", true));
	}

	// 修复解析器失败时，异常被包成 JsonRepairException，消息里只有异常类名、不含输入内容。
	// 超深嵌套会让解析器栈溢出（原版对同样的输入抛 ValueError：超过支持的递归深度）。
	// 递归深度限制两边不同（原版约 331 个裸 [ 就超限，移植取决于 Java 栈大小），所以这里断言的是"被包装"而不是深度本身。
	@Test
	void parserFailuresAreWrappedWithoutLeakingTheInput() {
		String deep = "[".repeat(20000);
		JsonRepairException e = assertThrows(JsonRepairException.class, () -> JsonRepair.loads(deep, true));
		assertFalse(e.getMessage().contains("["));
		assertThrows(JsonRepairException.class, () -> JsonRepair.loads(deep, true));
	}

	@Test
	void invalidFallsThroughToRepair() {
		assertEquals(Map.of("a", 1), JsonRepair.loads("{\"a\":1} x"));
		assertEquals(Map.of("a", 1), JsonRepair.loads("{\"a\":1,}"));
	}

}
