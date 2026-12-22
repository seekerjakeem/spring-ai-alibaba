package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

// 对象解析（任务 5）。期望值都是原版 0.60.1 的实际结果
class ObjectParserTest {

	private static Object repair(String s) {
		return JsonRepair.loads(s, true);
	}

	private static Map<String, Object> obj(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	@Test
	void objectsRepairTheirShape() {
		assertEquals(obj("a", Integer.valueOf(1)), repair("{a: 1}"));
		assertEquals(obj("a", Integer.valueOf(1)), repair("{'a': 1}"));
		assertEquals(obj("a", Integer.valueOf(1), "b", Integer.valueOf(2)), repair("{\"a\": 1, \"b\": 2,}"));
		assertEquals(obj("key", ""), repair("{\"key\": \"\""));
		assertEquals(obj("a", ""), repair("{\"a\": }"));
		assertEquals(obj("a", "b"), repair("{\"a\": \"b"));
		assertEquals(obj("a", "y"), repair("{'a': 'x', 'a': 'y'}")); // 重复的键：保留最新的
	}

	@Test
	void missingCommasAndComments() {
		assertEquals(obj("a", Integer.valueOf(1), "b", Integer.valueOf(2)), repair("{\"a\": 1 \"b\": 2}"));
		assertEquals(obj("a", Integer.valueOf(1), "b", Integer.valueOf(2)), repair("{\"a\": 1, , \"b\": 2}"));
		assertEquals(obj("a", "b"), repair("{\"a\" \"b\"}"));
		assertEquals(obj("a", Integer.valueOf(1)), repair("{\"a\": 1 // comment\n}"));
	}

	@Test
	void valuesOfEveryKind() {
		assertEquals(obj("a", Double.valueOf(1.5), "b", Integer.valueOf(-2), "c", Double.valueOf(1000.0)),
				repair("{\"a\": 1.5, \"b\": -2, \"c\": 1e3}"));
		Map<String, Object> expected = obj("a", null, "b", Boolean.TRUE, "c", Boolean.FALSE);
		assertEquals(expected, repair("{\"a\": null, \"b\": true, \"c\": false}"));
		assertEquals(obj("a", obj("b", obj("c", Integer.valueOf(1)))), repair("{\"a\": {\"b\": {\"c\": 1}}}"));
		assertEquals(obj("list", List.of(Integer.valueOf(1), Integer.valueOf(2), Integer.valueOf(3)), "end", Boolean.TRUE),
				repair("{\"list\": [1,2,3] \"end\": true}"));
	}

	@Test
	void unterminatedObjects() {
		assertEquals(obj("a", Integer.valueOf(1)), repair("{\"a\": 1"));
		assertEquals(obj("a", Integer.valueOf(1)), repair("{\"a\": 1,"));
	}

	// 两个相邻的对象：顶层把它们合并成一个数组
	@Test
	void adjacentObjectsBecomeAnArray() {
		assertEquals(List.of(obj("a", Integer.valueOf(1)), obj("b", Integer.valueOf(2))), repair("{\"a\": 1} {\"b\": 2}"));
		assertEquals(List.of(obj("a", Integer.valueOf(1)), obj("b", Integer.valueOf(2))), repair("[{\"a\": 1}, {\"b\": 2}]"));
	}

	// 对象里只有非 BMP 字符做键或做值
	@Test
	void nonBmpKeysAndValues() {
		assertEquals(obj("k", "1𝐀"), repair("{\"k\": 1𝐀}"));
		assertEquals(obj("𝐀", Integer.valueOf(1)), repair("{𝐀: 1}"));
		assertEquals(obj("k", ""), repair("{\"k\": 😀}"));
	}

	// 空对象的三种处理方式（_classify_empty_object_repair），分类结果是控制者在原版上插桩确认的
	@Test
	void emptyObjectsAreRepaired() {
		// "keep"：花括号里只有空白或注释，保持为空对象
		assertEquals(obj(), repair("{ }"));
		assertEquals(obj(), repair("{/* c */}"));
		// "object"：输入以转义的引号开头（像一个被转义的对象键），改写输入后重新解析成对象
		assertEquals(obj("a", Integer.valueOf(1)), repair("{\\\"a\\\": 1}"));
		assertEquals(obj("a", Integer.valueOf(1), "b", Integer.valueOf(2)), repair("{\\\"a\\\": 1, \\\"b\\\": 2}"));
		// "array"：花括号里的内容不像对象，按数组重新解析
		assertEquals(new ArrayList<>(), repair("{,}"));
		assertEquals(List.of("a"), repair("{ \"a\" }"));
		assertEquals(List.of("a\": 1}"), repair("{\"a\\\": 1}"));
	}

	// 花括号里的值冒号后面是转义序列（不在字符串里）：原版不把它当成字符转义
	@Test
	void escapeSequenceOutsideAStringIsNotDecoded() {
		assertEquals(obj("k", "u00e9"), repair("{\"k\": \\u00e9}"));
	}

	// 在数组里的对象出现重复键
	@Test
	void duplicateKeyInsideAnArray() {
		assertEquals(List.of(obj("a", Integer.valueOf(2))), repair("[{\"a\": 1, \"a\": 2}]"));
	}

	// 键是空字符串时不做"数组续行"的并入：原版的条件是 `not prev_key`，空字符串在 Python 里是假值，所以跳过
	@Test
	void arrayContinuationIsSkippedWhenThePreviousKeyIsEmpty() {
		assertEquals(obj("", List.of(Integer.valueOf(1))), repair("{\"\": [1], [2]}"));
		assertEquals(obj("", List.of(Integer.valueOf(1), Integer.valueOf(2))), repair("{\"\": [1, 2], [3, 4]}"));
		assertEquals(obj("a", List.of(Integer.valueOf(1)), "", List.of(Integer.valueOf(2))), repair("{\"a\": [1], \"\": [2]}"));
		// 上一个键不是空字符串时照常并入
		assertEquals(obj("a", List.of(Integer.valueOf(1), Integer.valueOf(2))), repair("{\"a\": [1], [2]}"));
	}

}
