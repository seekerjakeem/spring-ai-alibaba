package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;

import com.alibaba.cloud.ai.studio.generator.jsonrepair.ObjectValueContext.InlineContainerUpdate;

/**
 * 上游 json-repair 0.60.1 测试集里可以搬运的 97 个函数，逐条改写成这个模块的具名测试。
 *
 * <p>
 * 用例清单不是手工圈定的：{@code tools/upstream_test_inventory.py} 扫描 {@code tests/} 下的六个测试模块，
 * 凡是函数体不依赖移植没有的东西的就列出来（97 个），其余 15 个被排除。下面按来源文件分组，逐个函数记下
 * 排除的原因：
 *
 * <ul>
 * <li><b>tests/test_json_repair.py</b>（共 13 个函数，搬运 9 个，排除 4 个）
 * <ul>
 * <li>{@code test_valid_json_fast_path_does_not_initialize_repair_parser}：用 {@code monkeypatch} 替换模块里的
 * {@code JSONParser}，移植没有这个名字可以替换（移植的分流写在 {@link JsonRepair#loads} 里）。</li>
 * <li>{@code test_ensure_ascii}：断言 {@code ensure_ascii=False}，是 {@code json.dumps} 的参数，移植只做
 * {@code loads()} 路径，没有字符串返回形式。</li>
 * <li>{@code test_stream_stable}：断言 {@code stream_stable=True} 的模式，移植不含这个模式。</li>
 * <li>{@code test_logging}：断言修复日志，移植不含日志。</li>
 * </ul>
 * </li>
 * <li><b>tests/test_parse_string.py</b>（共 77 个函数，搬运 73 个，排除 4 个）
 * <ul>
 * <li>{@code test_parse_string_logs_invalid_code_fences}、{@code test_parse_string_fast_path_keeps_clean_values_log_free}、
 * {@code test_parse_string_fast_path_falls_back_for_escapes_with_logs}：都断言修复日志。</li>
 * <li>{@code test_parse_string_fast_path_string_wrapper_fallbacks}：用 {@code StringFileWrapper}，
 * 移植没有文件包装类型。</li>
 * </ul>
 * </li>
 * <li><b>tests/test_parse_object.py</b>（共 7 个函数，搬运 4 个，排除 3 个）：
 * {@code test_parse_object_preserves_backslash_escaped_keys}、
 * {@code test_parse_object_empty_object_classifier_keeps_objectish_inputs}、
 * {@code test_parse_object_empty_object_classifier_keeps_array_fallback_for_backslash_noise}（都断言修复日志）。</li>
 * <li><b>tests/test_parse_array.py</b>（共 8 个函数，搬运 7 个，排除 1 个）：
 * {@code test_parse_array_mismatched_parenthesis_still_logs_missing_bracket} 断言修复日志。</li>
 * <li><b>tests/test_parse_comment.py</b>（共 5 个函数，搬运 2 个，排除 3 个）：
 * {@code test_line_comment_brackets_do_not_trigger_empty_object_array_fallback}、
 * {@code test_block_comment_brackets_do_not_trigger_empty_object_array_fallback}、
 * {@code test_parse_many_top_level_comments_without_recursion_error}（都断言修复日志）。</li>
 * <li><b>tests/test_parse_number.py</b>（共 2 个函数，搬运 2 个，一个都没排除）。</li>
 * </ul>
 *
 * <p>
 * 排除的 15 个按原因汇总：11 个断言修复日志、1 个依赖文件包装类型（{@code StringFileWrapper}）、
 * 1 个运行时替换代码（{@code monkeypatch}）、1 个 {@code ensure_ascii} 参数、1 个 {@code stream_stable} 模式。
 * 这些都不搬的理由是同一个：移植只做 {@code loads()} 路径（无 schema、非 strict、非 stream_stable、不开日志、
 * 不读文件、没有自定义序列化参数），上面每一类的断言都落在没被移植的那部分上。清单工具只统计上面这六个文件；
 * {@code tests/test_type_inference.py} 不在这个统计里。
 *
 * <p>
 * 断言按上游的两种写法改写：上游用 {@code return_objects=True} 比较 Python 值时，这里比较 Java 值；
 * 上游比较 "JSON 文本" 时，两边都规范化成 JSON 树再比（{@link JsonTreeComparison}），不做逐字比较
 * （Python 与 Java 打印浮点数的形式不同）。
 *
 * <p>
 * 上游直接调用解析器内部函数的用例（{@code JSONParser(...)}、{@code parse_string()}、
 * {@code _skip_inline_container(...)} 等）改成本模块里对应的方法：{@code new JsonParser(text)}、
 * {@code parser.parseString()}、{@code StringParser.skipInlineContainer(parser, idx)} 等等。
 */
class UpstreamCasesTest {

	/**
	 * 把结果写回 JSON 文本再读成树，配置与 {@link JsonRepairGoldenTest} 的 TREE_MAPPER 相同：
	 * 允许非数值的数字（{@code NaN}、{@code Infinity}）并按不加引号的形式写出。
	 */
	private static final ObjectMapper TREE_MAPPER = JsonMapper.builder()
		.enable(JsonReadFeature.ALLOW_NON_NUMERIC_NUMBERS)
		.disable(JsonWriteFeature.WRITE_NAN_AS_STRINGS)
		.build();

	/**
	 * 走 {@link com.alibaba.cloud.ai.studio.generator.jsonrepair.JsonRepair#loads(String)}
	 * （与上游默认的 {@code repair_json} 同一条路径）。这个内部类就叫 JsonRepair（与上游文件名对应），
	 * 会遮蔽同名的顶层类，所以这里写全限定名。
	 */
	private static Object repair(String json) {
		return com.alibaba.cloud.ai.studio.generator.jsonrepair.JsonRepair.loads(json);
	}

	/** 走修复路径（上游的 {@code loads(..., skip_json_loads=True)}）。 */
	private static Object repairSkipFastPath(String json) {
		return com.alibaba.cloud.ai.studio.generator.jsonrepair.JsonRepair.loads(json, true);
	}

	/** 上游断言 "输出等于这段 JSON 文本"：把实际结果与期望文本都规范化成 JSON 树再比。 */
	private static void assertRepairsTo(String expectedJson, String input) {
		assertRepairsToWith(repair(input), expectedJson, input);
	}

	/** 上游断言 "输出等于这段 JSON 文本"，但走修复路径（{@code skip_json_loads=True}）。 */
	private static void assertRepairsToSkipFastPath(String expectedJson, String input) {
		assertRepairsToWith(repairSkipFastPath(input), expectedJson, input);
	}

	/** 上游断言 "输出等于这段 JSON 文本"，默认路径与修复路径都要给同一个结果。 */
	private static void assertRepairsBothWaysTo(String expectedJson, String input) {
		assertRepairsToWith(repair(input), expectedJson, input);
		assertRepairsToWith(repairSkipFastPath(input), expectedJson, input);
	}

	/**
	 * {@link #assertRepairsTo} 的实体：把实际结果与期望文本都规范化成 JSON 树再比，不做逐字比较
	 * （Python 与 Java 打印浮点数的形式不同）。
	 */
	private static void assertRepairsToWith(Object actual, String expectedJson, String input) {
		JsonNode expected;
		try {
			expected = TREE_MAPPER.readTree(expectedJson);
		}
		catch (Exception e) {
			throw new AssertionError("expected text is not valid JSON: " + expectedJson, e);
		}
		JsonNode actualTree;
		try {
			actualTree = TREE_MAPPER.readTree(TREE_MAPPER.writeValueAsString(actual));
		}
		catch (Exception e) {
			throw new AssertionError("could not serialize the result of " + input, e);
		}
		String difference = JsonTreeComparison.firstDifference(expected, actualTree, "$");
		if (difference != null) {
			fail("input=" + input + ": " + difference);
		}
	}

	/** 上游的 {@code _assert_object_repairs}：默认路径与修复路径给出同一个对象。 */
	private static void assertRepairsBothWays(Map<String, Object> expected, String raw) {
		assertEquals(expected, repair(raw), raw);
		assertEquals(expected, repairSkipFastPath(raw), raw);
	}

	/** {@code LinkedHashMap} 字面量，保留键的插入顺序（与 Python 的 dict 一致）。 */
	private static Map<String, Object> obj(Object... kv) {
		Map<String, Object> map = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			map.put((String) kv[i], kv[i + 1]);
		}
		return map;
	}

	/** 列表字面量（上游的 list 期望值）。 */
	private static List<Object> list(Object... items) {
		return new ArrayList<>(List.of(items));
	}

	/** 上游 {@code _nested_repair_payload(depth)}：{@code ("{a: [" * depth) + "1" + ("]}" * depth)}。 */
	private static String nestedRepairPayload(int depth) {
		return "{a: [".repeat(depth) + "1" + "]}".repeat(depth);
	}

	/**
	 * 上游 {@code _find_real_recursion_payload()}：从小到大地找一个真的会让解析器递归过深的输入
	 * （原版判断 RecursionError，移植判断 Java 的 StackOverflowError）。
	 */
	private static String findRealRecursionPayload() {
		for (int depth = 1; depth <= 1 << 20; depth *= 2) {
			String payload = nestedRepairPayload(depth);
			try {
				new JsonParser(payload).parse();
			}
			catch (StackOverflowError e) {
				return payload;
			}
		}
		// 上游在这里 pytest.skip；照着跳过，不让一个跟运行环境有关的失败冒充回归
		Assumptions.assumeTrue(false, "Could not reproduce parser recursion on this runtime.");
		return null;
	}

    // ---------------------------------------------------------- tests/test_json_repair.py
    @Nested
    class JsonRepair {

        /**
         * 上游 {@code test_valid_json}。
         * @see tests/test_json_repair.py:12 test_valid_json
         */
        @Test
        void validJson() {
            assertRepairsTo("{\"name\": \"John\", \"age\": 30, \"city\": \"New York\"}", "{\"name\": \"John\", \"age\": 30, \"city\": \"New York\"}");
            assertRepairsTo("{\"employees\": [\"John\", \"Anna\", \"Peter\"]}", "{\"employees\":[\"John\", \"Anna\", \"Peter\"]} ");
            assertRepairsTo("{\"key\": \"value:value\"}", "{\"key\": \"value:value\"}");
            assertRepairsTo("{\"text\": \"The quick brown fox,\"}", "{\"text\": \"The quick brown fox,\"}");
            assertRepairsTo("{\"text\": \"The quick brown fox won't jump\"}", "{\"text\": \"The quick brown fox won't jump\"}");
            assertRepairsTo("{\"key\": \"\"}", "{\"key\": \"\"");
            assertRepairsTo("{\"key1\": {\"key2\": [1, 2, 3]}}", "{\"key1\": {\"key2\": [1, 2, 3]}}");
            assertRepairsTo("{\"key\": 12345678901234567890}", "{\"key\": 12345678901234567890}");
            assertRepairsTo("{\"key\": \"value\\u263a\"}", "{\"key\": \"value\u263a\"}");
            assertRepairsTo("{\"key\": \"value\\nvalue\"}", "{\"key\": \"value\\nvalue\"}");
        }

        /**
         * 上游 {@code test_multiple_jsons}。
         * @see tests/test_json_repair.py:37 test_multiple_jsons
         */
        @Test
        void multipleJsons() {
            assertRepairsTo("[]", "[]{}");
            assertRepairsTo("{\"key\": \"value\"}", "[]{\"key\":\"value\"}");
            assertRepairsTo("[{\"key\": \"value\"}, [1, 2, 3, true]]", "{\"key\":\"value\"}[1,2,3,True]");
            assertEquals(list(obj("key", "value"), obj("key", "value_after")), repair("{\"key\":\"value\"}, {\"key\":\"value_after\"}"), "{\"key\":\"value\"}, {\"key\":\"value_after\"}");
            assertRepairsTo("[{\"key\": \"value\"}, [1, 2, 3, true]]", "lorem ```json {\"key\":\"value\"} ``` ipsum ```json [1,2,3,True] ``` 42");
            assertRepairsTo("[{\"key\": \"value_after\"}]", "[{\"key\":\"value\"}][{\"key\":\"value_after\"}]");
        }

        /**
         * 上游 {@code test_top_level_separator_detects_pending_comma}。
         * @see tests/test_json_repair.py:52 test_top_level_separator_detects_pending_comma
         */
        @Test
        void topLevelSeparatorDetectsPendingComma() {
            JsonParser parser = new JsonParser(" , {\"key\": \"value\"}");
            assertTrue(parser.nextTopLevelValueIsCommaSeparated());
        }

        /**
         * 上游 {@code test_parenthesized_prose_does_not_hijack_fenced_json}。
         * @see tests/test_json_repair.py:58 test_parenthesized_prose_does_not_hijack_fenced_json
         */
        @Test
        void parenthesizedProseDoesNotHijackFencedJson() {
            assertRepairsTo("{\"key\": \"value\"}", "\n         **Decision**: bla, bla (some clarification):\n\n        ```json\n        {\n          \"key\": \"value\"\n        }\n        ```\n        ");
        }

        /**
         * 上游 {@code test_numbered_prose_line_does_not_hijack_fenced_json}。
         * @see tests/test_json_repair.py:75 test_numbered_prose_line_does_not_hijack_fenced_json
         */
        @Test
        void numberedProseLineDoesNotHijackFencedJson() {
            assertRepairsTo("{\"key\": \"value\"}", "\n        (1) Keep this note in the explanation.\n\n        ```json\n        {\n          \"key\": \"value\"\n        }\n        ```\n        ");
        }

        /**
         * 上游 {@code test_parenthesized_tuple_still_parses_when_it_is_the_fenced_json_payload}。
         * @see tests/test_json_repair.py:92 test_parenthesized_tuple_still_parses_when_it_is_the_fenced_json_payload
         */
        @Test
        void parenthesizedTupleStillParsesWhenItIsTheFencedJsonPayload() {
            assertEquals(list(Integer.valueOf(1), Integer.valueOf(2)), repair("\n        Here is the tuple payload:\n\n        ```json\n        (1, 2)\n        ```\n        "), "\n        Here is the tuple payload:\n\n        ```json\n        (1, 2)\n        ```\n        ");
        }

        /**
         * 上游 {@code test_repair_json_with_objects}。
         * @see tests/test_json_repair.py:105 test_repair_json_with_objects
         */
        @Test
        void repairJsonWithObjects() {
            assertEquals(list(), repair("[]"), "[]");
            assertEquals(obj(), repair("{}"), "{}");
            assertEquals(obj("key", Boolean.TRUE, "key2", Boolean.FALSE, "key3", null), repair("{\"key\": true, \"key2\": false, \"key3\": null}"), "{\"key\": true, \"key2\": false, \"key3\": null}");
            assertEquals(obj("name", "John", "age", Integer.valueOf(30), "city", "New York"), repair("{\"name\": \"John\", \"age\": 30, \"city\": \"New York\"}"), "{\"name\": \"John\", \"age\": 30, \"city\": \"New York\"}");
            assertEquals(list(Integer.valueOf(1), Integer.valueOf(2), Integer.valueOf(3), Integer.valueOf(4)), repair("[1, 2, 3, 4]"), "[1, 2, 3, 4]");
            assertEquals(obj("employees", list("John", "Anna", "Peter")), repair("{\"employees\":[\"John\", \"Anna\", \"Peter\"]} "), "{\"employees\":[\"John\", \"Anna\", \"Peter\"]} ");
            assertEquals(obj("resourceType", "Bundle", "id", "1", "type", "collection", "entry", list(obj("resource", obj("resourceType", "Patient", "id", "1", "name", list(obj("use", "official", "family", "Corwin", "given", list("Keisha", "Sunny"), "prefix", list("Mrs.")), obj("use", "maiden", "family", "Goodwin", "given", list("Keisha", "Sunny"), "prefix", list("Mrs."))))))), repair("\n{\n  \"resourceType\": \"Bundle\",\n  \"id\": \"1\",\n  \"type\": \"collection\",\n  \"entry\": [\n    {\n      \"resource\": {\n        \"resourceType\": \"Patient\",\n        \"id\": \"1\",\n        \"name\": [\n          {\"use\": \"official\", \"family\": \"Corwin\", \"given\": [\"Keisha\", \"Sunny\"], \"prefix\": [\"Mrs.\"},\n          {\"use\": \"maiden\", \"family\": \"Goodwin\", \"given\": [\"Keisha\", \"Sunny\"], \"prefix\": [\"Mrs.\"]}\n        ]\n      }\n    }\n  ]\n}\n"), "\n{\n  \"resourceType\": \"Bundle\",\n  \"id\": \"1\",\n  \"type\": \"collection\",\n  \"entry\": [\n    {\n      \"resource\": {\n        \"resourceType\": \"Patient\",\n        \"id\": \"1\",\n        \"name\": [\n          {\"use\": \"official\", \"family\": \"Corwin\", \"given\": [\"Keisha\", \"Sunny\"], \"prefix\": [\"Mrs.\"},\n          {\"use\": \"maiden\", \"family\": \"Goodwin\", \"given\": [\"Keisha\", \"Sunny\"], \"prefix\": [\"Mrs.\"]}\n        ]\n      }\n    }\n  ]\n}\n");
            assertEquals(obj("html", "<h3 id=\"aaa\">Waarom meer dan 200 Technical Experts - \"Passie voor techniek\"?</h3>"), repair("{\n\"html\": \"<h3 id=\"aaa\">Waarom meer dan 200 Technical Experts - \"Passie voor techniek\"?</h3>\"}"), "{\n\"html\": \"<h3 id=\"aaa\">Waarom meer dan 200 Technical Experts - \"Passie voor techniek\"?</h3>\"}");
            assertEquals(list(obj("foo", "Foo bar baz", "tag", "#foo-bar-baz"), obj("foo", "foo bar \"foobar\" foo bar baz.", "tag", "#foo-bar-foobar")), repair("\n        [\n            {\n                \"foo\": \"Foo bar baz\",\n                \"tag\": \"#foo-bar-baz\"\n            },\n            {\n                \"foo\": \"foo bar \"foobar\" foo bar baz.\",\n                \"tag\": \"#foo-bar-foobar\"\n            }\n        ]\n        "), "\n        [\n            {\n                \"foo\": \"Foo bar baz\",\n                \"tag\": \"#foo-bar-baz\"\n            },\n            {\n                \"foo\": \"foo bar \"foobar\" foo bar baz.\",\n                \"tag\": \"#foo-bar-foobar\"\n            }\n        ]\n        ");
        }

        /**
         * 上游 {@code test_repair_json_skip_json_loads}。
         * @see tests/test_json_repair.py:195 test_repair_json_skip_json_loads
         */
        @Test
        void repairJsonSkipJsonLoads() {
            assertRepairsToSkipFastPath("{\"key\": true, \"key2\": false, \"key3\": null}",
                    "{\"key\": true, \"key2\": false, \"key3\": null}");
            assertEquals(obj("key", Boolean.TRUE, "key2", Boolean.FALSE, "key3", null),
                    repairSkipFastPath("{\"key\": true, \"key2\": false, \"key3\": null}"),
                    "{\"key\": true, \"key2\": false, \"key3\": null}");
            assertRepairsToSkipFastPath("{\"key\": true, \"key2\": false, \"key3\": \"\"}",
                    "{\"key\": true, \"key2\": false, \"key3\": }");
            assertEquals(obj("key", Boolean.TRUE, "key2", Boolean.FALSE, "key3", ""),
                    repairSkipFastPath("{\"key\": true, \"key2\": false, \"key3\": }"),
                    "{\"key\": true, \"key2\": false, \"key3\": }");
        }

        /**
         * 上游 {@code test_repair_json_normalizes_real_parser_recursion_error}。
         * @see tests/test_json_repair.py:235 test_repair_json_normalizes_real_parser_recursion_error
         */
        @Test
        void repairJsonNormalizesRealParserRecursionError() {
            String payload = findRealRecursionPayload();
            assertThrows(JsonRepairException.class, () -> repair(payload));
        }

    }

    // ---------------------------------------------------------- tests/test_parse_string.py
    @Nested
    class ParseString {

        /**
         * 上游 {@code test_parse_string}。
         * @see tests/test_parse_string.py:26 test_parse_string
         */
        @Test
        void parseString() {
            assertEquals("", repair("\""), "\"");
            assertEquals("", repair("\n"), "\n");
            assertEquals("", repair(" "), " ");
            assertEquals("", repair("string"), "string");
            assertRepairsTo("{}", "stringbeforeobject {}");
        }

        /**
         * 上游 {@code test_missing_and_mixed_quotes}。
         * @see tests/test_parse_string.py:34 test_missing_and_mixed_quotes
         */
        @Test
        void missingAndMixedQuotes() {
            assertRepairsTo("{\"key\": \"string\", \"key2\": false, \"key3\": null, \"key4\": \"unquoted\"}", "{'key': 'string', 'key2': false, \"key3\": null, \"key4\": unquoted}");
            assertRepairsTo("{\"name\": \"John\", \"age\": 30, \"city\": \"New York\"}", "{\"name\": \"John\", \"age\": 30, \"city\": \"New York");
            assertRepairsTo("{\"name\": \"John\", \"age\": 30, \"city\": \"New York\"}", "{\"name\": \"John\", \"age\": 30, city: \"New York\"}");
            assertRepairsTo("{\"name\": \"John\", \"age\": 30, \"city\": \"New York\"}", "{\"name\": \"John\", \"age\": 30, \"city\": New York}");
            assertRepairsTo("{\"name\": \"John\", \"age\": 30, \"city\": \"New York\"}", "{\"name\": John, \"age\": 30, \"city\": \"New York\"}");
            assertRepairsTo("{\"slanted_delimiter\": \"value\"}", "{\u201cslanted_delimiter\u201d: \"value\"}");
            assertRepairsTo("{\"name\": \"John\", \"age\": 30, \"city\": \"New\"}", "{\"name\": \"John\", \"age\": 30, \"city\": \"New");
            assertRepairsTo("{\"name\": \"John\", \"age\": 30, \"city\": \"New York\", \"gender\": \"male\"}", "{\"name\": \"John\", \"age\": 30, \"city\": \"New York, \"gender\": \"male\"}");
            assertRepairsTo("[{\"key\": \"value\", \"notes\": \"lorem \\\"ipsum\\\", sic.\"}]", "[{\"key\": \"value\", COMMENT \"notes\": \"lorem \"ipsum\", sic.\" }]");
            assertRepairsTo("{\"key\": \"value\"}", "{\"key\": \"\"value\"}");
            assertRepairsTo("{\"key\": \"value\", \"5\": \"value\"}", "{\"key\": \"value\", 5: \"value\"}");
            assertRepairsTo("{\"foo\": \"\\\"bar\\\"\"}", "{\"foo\": \"\\\"bar\\\"\"");
            assertRepairsTo("{\" key\": \"val\"}", "{\"\" key\":\"val\"");
            assertRepairsTo("{\"key\": \"value\", \"key2\": \"value2\"}", "{\"key\": value \"key2\" : \"value2\" ");
            assertRepairsTo("{\"key\": \"lorem ipsum ... \\\"sic \\\" tamet. ...\"}", "{\"key\": \"lorem ipsum ... \"sic \" tamet. ...}");
            assertRepairsTo("{\"key\": \"value\"}", "{\"key\": value , }");
            assertRepairsTo("{\"comment\": \"lorem, \\\"ipsum\\\" sic \\\"tamet\\\". To improve\"}", "{\"comment\": \"lorem, \"ipsum\" sic \"tamet\". To improve\"}");
            assertRepairsTo("{\"key\": \"v\\\"alu\\\"e\"}", "{\"key\": \"v\"alu\"e\"} key:");
            assertRepairsTo("{\"key\": \"v\\\"alue\", \"key2\": \"value2\"}", "{\"key\": \"v\"alue\", \"key2\": \"value2\"}");
            assertRepairsTo("[{\"key\": \"v\\\"alu,e\", \"key2\": \"value2\"}]", "[{\"key\": \"v\"alu,e\", \"key2\": \"value2\"}]");
        }

        /**
         * 上游 {@code test_escaping}（第 7 条走跳过快路径，其余走默认路径）。
         * @see tests/test_parse_string.py:84 test_escaping
         */
        @Test
        void escaping() {
            assertEquals("", repair("'\"'"), "'\"'");
            assertRepairsTo("{\"key\": \"string\\\"\\n\\t\\\\le\"}", "{\"key\": 'string\"\n\t\\le'");
            assertRepairsTo(
                    "{\"real_content\": \"Some string: Some other string \\t Some string <a href=\\\"https://domain.com\\\">Some link</a>\"}",
                    "{\"real_content\": \"Some string: Some other string \\t Some string <a href=\\\"https://domain.com\\\">Some link</a>\"");
            assertRepairsTo("{\"key_1\": \"value\"}", "{\"key_1\n\": \"value\"}");
            assertRepairsTo("{\"key\\t_\": \"value\"}", "{\"key\t_\": \"value\"}");
            assertRepairsTo("{\"key\": \"value\"}", "{\"key\": 'value'}");
            assertRepairsToSkipFastPath("{\"key\": \"value\"}", "{\"key\": \"\\u0076\\u0061\\u006C\\u0075\\u0065\"}");
            assertRepairsTo("{\"key\": \"valu'e\"}", "{\"key\": \"valu\\'e\"}");
            assertRepairsTo("{\"key\": \"{\\\"key\\\": 1, \\\"key2\\\": 1}\"}", "{'key': \"{\\\"key\\\": 1, \\\"key2\\\": 1}\"}");
        }

        /**
         * 上游 {@code test_markdown}。
         * @see tests/test_parse_string.py:101 test_markdown
         */
        @Test
        void markdown() {
            assertRepairsTo("{\"content\": \"[LINK](\\\"https://google.com\\\")\"}", "{ \"content\": \"[LINK](\"https://google.com\")\" }");
            assertRepairsTo("{\"content\": \"[LINK](\"}", "{ \"content\": \"[LINK](\" }");
            assertRepairsTo("{\"content\": \"[LINK](\", \"key\": true}", "{ \"content\": \"[LINK](\", \"key\": true }");
        }

        /**
         * 上游 {@code test_leading_trailing_characters}。
         * @see tests/test_parse_string.py:110 test_leading_trailing_characters
         */
        @Test
        void leadingTrailingCharacters() {
            assertRepairsTo("{\"key\": \"value\"}", "````{ \"key\": \"value\" }```");
            assertRepairsTo("{\"a\": \"\", \"b\": [{\"c\": 1}]}", "{    \"a\": \"\",    \"b\": [ { \"c\": 1} ] \n}```");
            assertRepairsTo("{\"a\": \"b\"}", "Based on the information extracted, here is the filled JSON output: ```json { 'a': 'b' } ```");
            assertRepairsTo("{\"key\": \"value\"}", "\n                       The next 64 elements are:\n                       ```json\n                       { \"key\": \"value\" }\n                       ```");
        }

        /**
         * 上游 {@code test_fenced_json_wrapper_matches_plain_for_duplicate_keys}。
         * @see tests/test_parse_string.py:127 test_fenced_json_wrapper_matches_plain_for_duplicate_keys
         */
        @Test
        void fencedJsonWrapperMatchesPlainForDuplicateKeys() {
            String fenced = "\n    ```json\n    {\n    \"k\": [\n    {\n    \"b\":\"v2\",\n    \"b\":\"v2\"\n    }\n    ]\n    }\n    ```\n    ";
            String plain = "\n    {\n    \"k\": [\n    {\n    \"b\":\"v2\",\n    \"b\":\"v2\"\n    }\n    ]\n    }\n    ";
            assertEquals(repair(fenced), repair(plain));
        }

        /**
         * 上游 {@code test_string_json_llm_block}。
         * @see tests/test_parse_string.py:153 test_string_json_llm_block
         */
        @Test
        void stringJsonLlmBlock() {
            assertRepairsTo("{\"key\": \"``\"}", "{\"key\": \"``\"");
            assertRepairsTo("{\"key\": \"```json\"}", "{\"key\": \"```json\"");
            assertRepairsTo("{\"key\": {\"key\": [{\"key1\": 1}, {\"key2\": 2}]}}", "{\"key\": \"```json {\"key\": [{\"key1\": 1},{\"key2\": 2}]}```\"}");
            assertRepairsTo("{\"response\": \"```json{}\"}", "{\"response\": \"```json{}\"");
        }

        /**
         * 上游 {@code test_parse_string_keeps_literal_fenced_snippet_cases}：带 parametrize 的用例，19 组输入合成一个方法。
         * @see tests/test_parse_string.py:217 test_parse_string_keeps_literal_fenced_snippet_cases
         */
        @Test
        void parseStringKeepsLiteralFencedSnippetCases() {
            List<Object[]> cases = List.of(
                new Object[] { "{\n\"a\": \"\n```{}```\n\",\n\"b\": \"x\",\n}", obj("a", "\n```{}```", "b", "x") },
                new Object[] { "{\n\"a\": \"\n```{}```\n\"\n\",\n\"b\": \"x\",\n}", obj("a", "\n```{}```\n\"", "b", "x") },
                new Object[] { "{\n\"a\": \"\n```{}```\n\"\n\",\n'b': \"x\",\n}", obj("a", "\n```{}```\n\"", "b", "x") },
                new Object[] { "{\n\"a\": \"\n```{}```\n\"\n\", // c\n\"b\": \"x\",\n}", obj("a", "\n```{}```\n\"", "b", "x") },
                new Object[] { "{\n\"a\": \"\n```{}```\n\"\n\",\n b: \"x\",\n}", obj("a", "\n```{}```\n\"", "b", "x") },
                new Object[] { "{\"a\":\"```}```\"a\",\"b\":\"x\"}", obj("a", "```}```\"a", "b", "x") },
                new Object[] { "{\"a\":\"x}``` [1,2]\n\",\"b\":\"y\"}", obj("a", "x}``` [1,2]", "b", "y") },
                new Object[] { "{\"a\":\"x}``` [http://x]\n\",\"b\":\"y\"}", obj("a", "x}``` [http://x]", "b", "y") },
                new Object[] { "{\"a\":\"x}``` [foo[bar]\n\",\"b\":\"y\"}", obj("a", "x}``` [foo[bar]", "b", "y") },
                new Object[] { "{\"a\":\"x}``` [{\n\",\"b\":\"y\"}", obj("a", "x}``` [{", "b", "y") },
                new Object[] { "{\"a\":\"x}``` [foo, [bar]\n\",\"b\":\"y\"}", obj("a", "x}``` [foo, [bar]", "b", "y") },
                new Object[] { "{\"a\":\"x}``` [1,\"z\"]\n\",\"b\":\"y\"}", obj("a", "x}``` [1,\"z\"]", "b", "y") },
                new Object[] { "{\"a\":\"x}``` [1, [2]]\n\",\"b\":\"y\"}", obj("a", "x}``` [1, [2]]", "b", "y") },
                new Object[] { "{\"a\":\"x}``` [1,[2],k:v]\n\",\"b\":\"y\"}", obj("a", "x}``` [1,[2],k:v]", "b", "y") },
                new Object[] { "{\"a\":\"x}``` (1,(2),k:v)\n\",\"b\":\"y\"}", obj("a", "x}``` (1,(2),k:v)", "b", "y") },
                new Object[] { "{\"a\":\"x}``` [1,2],\n\",\"b\":\"y\"}", obj("a", "x}``` [1,2],", "b", "y") },
                new Object[] { "{\"a\":\"x}``` // c\n [1,2]\n\",\"b\":\"y\"}", obj("a", "x}``` // c\n [1,2]", "b", "y") },
                new Object[] { "{\"a\":\"x}``` // c\n [1,2],\n\",\"b\":\"y\"}", obj("a", "x}``` // c\n [1,2],", "b", "y") },
                new Object[] { "{\n\"a\": \"\n```c\nint main() {\n}\n```\nImplementation: \"xxx\", xxx\n\",\n\"b\": \"x\",\n}", obj("a", "\n```c\nint main() {\n}\n```\nImplementation: \"xxx\", xxx", "b", "x") });
            for (Object[] c : cases) {
                assertRepairsBothWays((Map<String, Object>) c[1], (String) c[0]);
            }
        }

        /**
         * 上游 {@code test_parse_string_stray_quote_line_before_trailing_comma_drops_stray_quote}。
         * @see tests/test_parse_string.py:221 test_parse_string_stray_quote_line_before_trailing_comma_drops_stray_quote
         */
        @Test
        void parseStringStrayQuoteLineBeforeTrailingCommaDropsStrayQuote() {
            assertRepairsBothWays(obj("a", "hello"), "{\"a\": \"hello\n\"\n\",}");
        }

        /**
         * 上游 {@code test_parse_string_stray_quote_line_before_trailing_comma_at_eof_drops_stray_quote}。
         * @see tests/test_parse_string.py:225 test_parse_string_stray_quote_line_before_trailing_comma_at_eof_drops_stray_quote
         */
        @Test
        void parseStringStrayQuoteLineBeforeTrailingCommaAtEofDropsStrayQuote() {
            assertRepairsBothWays(obj("a", "hello"), "{\"a\": \"hello\n\"\n\",");
        }

        /**
         * 上游 {@code test_parse_string_keeps_multiline_curly_quoted_prose_after_comma}。
         * @see tests/test_parse_string.py:229 test_parse_string_keeps_multiline_curly_quoted_prose_after_comma
         */
        @Test
        void parseStringKeepsMultilineCurlyQuotedProseAfterComma() {
            assertRepairsBothWays(obj("x", "a,\n \u201cterm\u201d: explanation", "y", Integer.valueOf(2)), "{\"x\": \"a,\n \u201cterm\u201d: explanation\", \"y\": 2}");
        }

        /**
         * 上游 {@code test_parse_string_keeps_low_smart_quote_span_closed_by_ascii_quote}。
         * @see tests/test_parse_string.py:233 test_parse_string_keeps_low_smart_quote_span_closed_by_ascii_quote
         */
        @Test
        void parseStringKeepsLowSmartQuoteSpanClosedByAsciiQuote() {
            assertRepairsBothWays(obj("text", "despre \u201eautocritic\u0103\" \u0219i autocompasiune"), "{\"text\": \"despre \u201eautocritic\u0103\" \u0219i autocompasiune\"}");
        }

        /**
         * 上游 {@code test_parse_string_keeps_low_smart_quote_span_closed_by_unicode_quote}。
         * @see tests/test_parse_string.py:240 test_parse_string_keeps_low_smart_quote_span_closed_by_unicode_quote
         */
        @Test
        void parseStringKeepsLowSmartQuoteSpanClosedByUnicodeQuote() {
            assertRepairsBothWays(obj("text", "despre \u201eautocritic\u0103\u201d \u0219i autocompasiune"), "{\"text\": \"despre \u201eautocritic\u0103\u201d \u0219i autocompasiune\"}");
        }

        /**
         * 上游 {@code test_parse_string_keeps_low_smart_quote_span_closed_by_escaped_ascii_quote}。
         * @see tests/test_parse_string.py:247 test_parse_string_keeps_low_smart_quote_span_closed_by_escaped_ascii_quote
         */
        @Test
        void parseStringKeepsLowSmartQuoteSpanClosedByEscapedAsciiQuote() {
            assertRepairsBothWays(obj("text", "aplica\u021bie \u201esham\"), a f\u0103cut"), "{\"text\": \"aplica\u021bie \u201esham\\\"), a f\u0103cut\"}");
        }

        /**
         * 上游 {@code test_parse_string_escaped_low_smart_quote_does_not_open_inner_span}。
         * @see tests/test_parse_string.py:254 test_parse_string_escaped_low_smart_quote_does_not_open_inner_span
         */
        @Test
        void parseStringEscapedLowSmartQuoteDoesNotOpenInnerSpan() {
            assertRepairsBothWays(obj("text", "a \u201e b", "y", Integer.valueOf(1)), "{\"text\": \"a \\\u201e b\", \"y\": 1}");
        }

        /**
         * 上游 {@code test_parse_boolean_or_null}。
         * @see tests/test_parse_string.py:261 test_parse_boolean_or_null
         */
        @Test
        void parseBooleanOrNull() {
            assertEquals("", repair("True"), "True");
            assertEquals("", repair("False"), "False");
            assertEquals("", repair("Null"), "Null");
            assertTrue(PyObj.truthy(repair("true")), "true");
            assertEquals(Boolean.FALSE, repair("false"), "false");
            assertNull(repair("null"));
            assertRepairsTo("{\"key\": true, \"key2\": false, \"key3\": null}", "  {\"key\": true, \"key2\": false, \"key3\": null}");
            assertRepairsTo("{\"key\": true, \"key2\": false, \"key3\": null}", "{\"key\": TRUE, \"key2\": FALSE, \"key3\": Null}   ");
        }

        /**
         * 上游 {@code test_parse_string_fast_path_rejects_ambiguous_top_level_trailing_text}。
         * @see tests/test_parse_string.py:289 test_parse_string_fast_path_rejects_ambiguous_top_level_trailing_text
         */
        @Test
        void parseStringFastPathRejectsAmbiguousTopLevelTrailingText() {
            JsonParser parser = new JsonParser("\"value\" trailing");
            assertNull(StringParser.tryParseSimpleQuotedString(parser));
        }

        /**
         * 上游 {@code test_parse_string_keeps_inline_object_literal_after_comma}：默认路径与跳过快路径都要给同一个结果。
         * @see tests/test_parse_string.py:294 test_parse_string_keeps_inline_object_literal_after_comma
         */
        @Test
        void parseStringKeepsInlineObjectLiteralAfterComma() {
            String raw = "{\"x\": \"However, the provided user answer is {\"blank_1\": \"music\"}, which is not a plain string\"}";
            String expected = "{\"x\": \"However, the provided user answer is {\\\"blank_1\\\": \\\"music\\\"}, which is not a plain string\"}";
            assertRepairsBothWaysTo(expected, raw);
        }

        /**
         * 上游 {@code test_parse_string_keeps_inline_object_literal_before_next_member}：带 parametrize 的用例，两组输入合成一个方法（默认路径与跳过快路径都要给同一个结果）。
         * @see tests/test_parse_string.py:302 test_parse_string_keeps_inline_object_literal_before_next_member
         */
        @Test
        void parseStringKeepsInlineObjectLiteralBeforeNextMember() {
            List<Object[]> cases = List.of(
                    new Object[] { "{\"x\": \"a, {\"k\": 1}, \"y\": 2}",
                            "{\"x\": \"a, {\\\"k\\\": 1}\", \"y\": 2}" },
                    new Object[] { "{\"x\": \"a, {\"k\": {\"n\": 1}}, \"y\": 2}",
                            "{\"x\": \"a, {\\\"k\\\": {\\\"n\\\": 1}}\", \"y\": 2}" });
            for (Object[] c : cases) {
                assertRepairsBothWaysTo((String) c[1], (String) c[0]);
            }
        }

        /**
         * 上游 {@code test_parse_string_object_value_brace_heuristics}：带 parametrize 的用例，四组输入合成一个方法（都走跳过快路径、比较对象）。
         * @see tests/test_parse_string.py:319 test_parse_string_object_value_brace_heuristics
         */
        @Test
        void parseStringObjectValueBraceHeuristics() {
            List<Object[]> cases = List.of(
                    new Object[] { "{\"key\": \"value}\\\\\\\"more\"}", obj("key", "value}\"more") },
                    new Object[] { "{\"key\": \"value} \"tail}", obj("key", "value} ") },
                    new Object[] { "{\"key\": \"value} \"tail\" more}", obj("key", "value} \"tail\" more") },
                    new Object[] { "{\"key\": \"value} key2: value2}", obj("key", "value") });
            for (Object[] c : cases) {
                assertEquals(c[1], repairSkipFastPath((String) c[0]), (String) c[0]);
            }
            // 上游这一组只断言修复路径。默认路径的结果不同：原版实测 repair_json 得
            // {'key': 'value}\"more'}，即值里保留一个反斜杠（修复路径则把它去掉）。
            // 所以这里补一条默认路径断言——上面那条输入要不是三个反斜杠就测不到这个差别。
            assertEquals(obj("key", "value}\\\"more"), repair("{\"key\": \"value}\\\\\\\"more\"}"));
        }

        /**
         * 上游 {@code test_parse_string_preserves_escaped_braces_after_comma_group}。
         * @see tests/test_parse_string.py:331 test_parse_string_preserves_escaped_braces_after_comma_group
         */
        @Test
        void parseStringPreservesEscapedBracesAfterCommaGroup() {
            String raw = "{ \"key\": \"\\\\{1,2\\\\} \\\\{3\\\\}\" }";
            assertEquals(obj("key", "\\{1,2\\} \\{3\\}"), repairSkipFastPath(raw), raw);
        }

        /**
         * 上游 {@code test_parse_string_preserves_latex_command_after_bracketed_comma}。
         * @see tests/test_parse_string.py:337 test_parse_string_preserves_latex_command_after_bracketed_comma
         */
        @Test
        void parseStringPreservesLatexCommandAfterBracketedComma() {
            String raw = "{ \"key\": \"x [0,2] f(-\\\\frac{3}{4})\" }";
            assertEquals(obj("key", "x [0,2] f(-\\frac{3}{4})"), repairSkipFastPath(raw), raw);
        }

        /**
         * 上游 {@code test_parse_string_keeps_latex_braces_before_inline_object_literal}。
         * @see tests/test_parse_string.py:343 test_parse_string_keeps_latex_braces_before_inline_object_literal
         */
        @Test
        void parseStringKeepsLatexBracesBeforeInlineObjectLiteral() {
            String raw = "{ \"llm_reason\": \"curve $C: \\\\frac{x^2}{m}$ answer is {\"blank_1\": \"5\"}, correct is 4.\", \"llm_answer\": \"4\" }";
            assertEquals(obj("llm_reason", "curve $C: \\frac{x^2}{m}$ answer is {\"blank_1\": \"5\"}, correct is 4.", "llm_answer", "4"),
                    repairSkipFastPath(raw), raw);
        }

        /**
         * 上游 {@code test_parse_string_missing_quotes_object_value_stops_at_quote_fragment}。
         * @see tests/test_parse_string.py:352 test_parse_string_missing_quotes_object_value_stops_at_quote_fragment
         */
        @Test
        void parseStringMissingQuotesObjectValueStopsAtQuoteFragment() {
            assertEquals(obj("0", "a"), repairSkipFastPath("{0:a\"0\""), "{0:a\"0\"");
        }

        /**
         * 上游 {@code test_brace_before_code_fence_helper_rejects_non_delimiter_after_quote}。
         * @see tests/test_parse_string.py:366 test_brace_before_code_fence_helper_rejects_non_delimiter_after_quote
         */
        @Test
        void braceBeforeCodeFenceHelperRejectsNonDelimiterAfterQuote() {
            JsonParser parser = new JsonParser("}```\"oops");
            assertFalse(StringParser.braceBeforeCodeFenceBelongsToString(parser, new StringParseState(), Integer.valueOf(1)));
        }

        /**
         * 上游 {@code test_brace_before_code_fence_helper_rejects_unterminated_container_after_fence}。
         * @see tests/test_parse_string.py:371 test_brace_before_code_fence_helper_rejects_unterminated_container_after_fence
         */
        @Test
        void braceBeforeCodeFenceHelperRejectsUnterminatedContainerAfterFence() {
            JsonParser parser = new JsonParser("}``` [1,2");
            assertFalse(StringParser.braceBeforeCodeFenceBelongsToString(parser, new StringParseState(), Integer.valueOf(1)));
        }

        /**
         * 上游 {@code test_brace_before_code_fence_helper_accepts_unbalanced_container_like_prose_after_fence}。
         * @see tests/test_parse_string.py:376 test_brace_before_code_fence_helper_accepts_unbalanced_container_like_prose_after_fence
         */
        @Test
        void braceBeforeCodeFenceHelperAcceptsUnbalancedContainerLikeProseAfterFence() {
            JsonParser parser = new JsonParser("}``` [{\n\", \"b\": 1");
            assertTrue(StringParser.braceBeforeCodeFenceBelongsToString(parser, new StringParseState(), Integer.valueOf(1)));
        }

        /**
         * 上游 {@code test_brace_before_code_fence_helper_accepts_later_closing_quote_after_quoted_prose}。
         * @see tests/test_parse_string.py:381 test_brace_before_code_fence_helper_accepts_later_closing_quote_after_quoted_prose
         */
        @Test
        void braceBeforeCodeFenceHelperAcceptsLaterClosingQuoteAfterQuotedProse() {
            JsonParser parser = new JsonParser("}```Implementation: \"xxx\", xxx\", \"b\": 1");
            assertTrue(StringParser.braceBeforeCodeFenceBelongsToString(parser, new StringParseState(), Integer.valueOf(1)));
        }

        /**
         * 上游 {@code test_brace_before_code_fence_helper_rejects_container_started_after_fence}。
         * @see tests/test_parse_string.py:386 test_brace_before_code_fence_helper_rejects_container_started_after_fence
         */
        @Test
        void braceBeforeCodeFenceHelperRejectsContainerStartedAfterFence() {
            JsonParser parser = new JsonParser("}``` [1,\"z\"], \"b\": 1");
            assertFalse(StringParser.braceBeforeCodeFenceBelongsToString(parser, new StringParseState(), Integer.valueOf(1)));
        }

        /**
         * 上游 {@code test_brace_before_code_fence_helper_rejects_container_closing_object_after_fence}。
         * @see tests/test_parse_string.py:391 test_brace_before_code_fence_helper_rejects_container_closing_object_after_fence
         */
        @Test
        void braceBeforeCodeFenceHelperRejectsContainerClosingObjectAfterFence() {
            JsonParser parser = new JsonParser("}``` [1,2]}");
            assertFalse(StringParser.braceBeforeCodeFenceBelongsToString(parser, new StringParseState(), Integer.valueOf(1)));
        }

        /**
         * 上游 {@code test_brace_before_code_fence_helper_accepts_literal_container_after_fence}。
         * @see tests/test_parse_string.py:396 test_brace_before_code_fence_helper_accepts_literal_container_after_fence
         */
        @Test
        void braceBeforeCodeFenceHelperAcceptsLiteralContainerAfterFence() {
            JsonParser parser = new JsonParser("}``` [1,2]\n\", \"b\": 1");
            assertTrue(StringParser.braceBeforeCodeFenceBelongsToString(parser, new StringParseState(), Integer.valueOf(1)));
        }

        /**
         * 上游 {@code test_brace_before_code_fence_helper_rejects_comment_prefixed_container_after_fence}。
         * @see tests/test_parse_string.py:401 test_brace_before_code_fence_helper_rejects_comment_prefixed_container_after_fence
         */
        @Test
        void braceBeforeCodeFenceHelperRejectsCommentPrefixedContainerAfterFence() {
            JsonParser parser = new JsonParser("}``` // c\n [1,\"z\"], \"b\": 1");
            assertFalse(StringParser.braceBeforeCodeFenceBelongsToString(parser, new StringParseState(), Integer.valueOf(1)));
        }

        /**
         * 上游 {@code test_brace_before_code_fence_helper_accepts_comment_prefixed_literal_container_after_fence}。
         * @see tests/test_parse_string.py:406 test_brace_before_code_fence_helper_accepts_comment_prefixed_literal_container_after_fence
         */
        @Test
        void braceBeforeCodeFenceHelperAcceptsCommentPrefixedLiteralContainerAfterFence() {
            JsonParser parser = new JsonParser("}``` // c\n [1,2]\n\", \"b\": 1");
            assertTrue(StringParser.braceBeforeCodeFenceBelongsToString(parser, new StringParseState(), Integer.valueOf(1)));
        }

        /**
         * 上游 {@code test_brace_before_code_fence_helper_accepts_literal_container_after_fence_with_trailing_comma}。
         * @see tests/test_parse_string.py:411 test_brace_before_code_fence_helper_accepts_literal_container_after_fence_with_trailing_comma
         */
        @Test
        void braceBeforeCodeFenceHelperAcceptsLiteralContainerAfterFenceWithTrailingComma() {
            JsonParser parser = new JsonParser("}``` [1,2],\n\", \"b\": 1");
            assertTrue(StringParser.braceBeforeCodeFenceBelongsToString(parser, new StringParseState(), Integer.valueOf(1)));
        }

        /**
         * 上游 {@code test_brace_before_code_fence_helper_accepts_comment_prefixed_literal_container_after_fence_with_trailing_comma}。
         * @see tests/test_parse_string.py:416 test_brace_before_code_fence_helper_accepts_comment_prefixed_literal_container_after_fence_with_trailing_comma
         */
        @Test
        void braceBeforeCodeFenceHelperAcceptsCommentPrefixedLiteralContainerAfterFenceWithTrailingComma() {
            JsonParser parser = new JsonParser("}``` // c\n [1,2],\n\", \"b\": 1");
            assertTrue(StringParser.braceBeforeCodeFenceBelongsToString(parser, new StringParseState(), Integer.valueOf(1)));
        }

        /**
         * 上游 {@code test_skip_inline_container_returns_same_index_for_non_container}。
         * @see tests/test_parse_string.py:421 test_skip_inline_container_returns_same_index_for_non_container
         */
        @Test
        void skipInlineContainerReturnsSameIndexForNonContainer() {
            JsonParser parser = new JsonParser("text");
            assertEquals(Integer.valueOf(0), StringParser.skipInlineContainer(parser, Integer.valueOf(0)));
        }

        /**
         * 上游 {@code test_starts_nested_inline_container_accepts_container_at_start}。
         * @see tests/test_parse_string.py:426 test_starts_nested_inline_container_accepts_container_at_start
         */
        @Test
        void startsNestedInlineContainerAcceptsContainerAtStart() {
            JsonParser parser = new JsonParser("[1, 2]");
            assertTrue(StringParser.startsNestedInlineContainer(parser, Integer.valueOf(0)));
        }

        /**
         * 上游 {@code test_starts_nested_inline_container_accepts_out_of_range_prefix_conservatively}。
         * @see tests/test_parse_string.py:431 test_starts_nested_inline_container_accepts_out_of_range_prefix_conservatively
         */
        @Test
        void startsNestedInlineContainerAcceptsOutOfRangePrefixConservatively() {
            JsonParser parser = new JsonParser("[1, 2]");
            assertTrue(StringParser.startsNestedInlineContainer(parser, Integer.valueOf(10)));
        }

        /**
         * 上游 {@code test_starts_nested_inline_container_rejects_unmatched_inner_array_after_comma}。
         * @see tests/test_parse_string.py:436 test_starts_nested_inline_container_rejects_unmatched_inner_array_after_comma
         */
        @Test
        void startsNestedInlineContainerRejectsUnmatchedInnerArrayAfterComma() {
            JsonParser parser = new JsonParser("[foo, [bar]");
            assertFalse(StringParser.startsNestedInlineContainer(parser, Integer.valueOf(6)));
        }

        /**
         * 上游 {@code test_starts_nested_inline_container_accepts_object_with_quoted_key_after_comma}。
         * @see tests/test_parse_string.py:441 test_starts_nested_inline_container_accepts_object_with_quoted_key_after_comma
         */
        @Test
        void startsNestedInlineContainerAcceptsObjectWithQuotedKeyAfterComma() {
            JsonParser parser = new JsonParser("[foo, {\"k\": 1}]");
            assertTrue(StringParser.startsNestedInlineContainer(parser, Integer.valueOf(6)));
        }

        /**
         * 上游 {@code test_starts_nested_inline_container_accepts_numeric_array_after_comma}。
         * @see tests/test_parse_string.py:446 test_starts_nested_inline_container_accepts_numeric_array_after_comma
         */
        @Test
        void startsNestedInlineContainerAcceptsNumericArrayAfterComma() {
            JsonParser parser = new JsonParser("[foo, [2]]");
            assertTrue(StringParser.startsNestedInlineContainer(parser, Integer.valueOf(6)));
        }

        /**
         * 上游 {@code test_starts_nested_inline_container_accepts_numeric_parenthesized_value_after_comma}。
         * @see tests/test_parse_string.py:451 test_starts_nested_inline_container_accepts_numeric_parenthesized_value_after_comma
         */
        @Test
        void startsNestedInlineContainerAcceptsNumericParenthesizedValueAfterComma() {
            JsonParser parser = new JsonParser("(foo, (2))");
            assertTrue(StringParser.startsNestedInlineContainer(parser, Integer.valueOf(6)));
        }

        /**
         * 上游 {@code test_starts_nested_inline_container_accepts_object_with_bare_key_after_colon}。
         * @see tests/test_parse_string.py:456 test_starts_nested_inline_container_accepts_object_with_bare_key_after_colon
         */
        @Test
        void startsNestedInlineContainerAcceptsObjectWithBareKeyAfterColon() {
            JsonParser parser = new JsonParser("{foo: {bar: 1}}");
            assertTrue(StringParser.startsNestedInlineContainer(parser, Integer.valueOf(6)));
        }

        /**
         * 上游 {@code test_starts_nested_inline_container_rejects_object_with_bare_key_after_comma}。
         * @see tests/test_parse_string.py:461 test_starts_nested_inline_container_rejects_object_with_bare_key_after_comma
         */
        @Test
        void startsNestedInlineContainerRejectsObjectWithBareKeyAfterComma() {
            JsonParser parser = new JsonParser("[foo, {bar}]");
            assertFalse(StringParser.startsNestedInlineContainer(parser, Integer.valueOf(6)));
        }

        /**
         * 上游 {@code test_starts_nested_inline_container_rejects_non_container_after_separator}。
         * @see tests/test_parse_string.py:466 test_starts_nested_inline_container_rejects_non_container_after_separator
         */
        @Test
        void startsNestedInlineContainerRejectsNonContainerAfterSeparator() {
            JsonParser parser = new JsonParser("[foo, xbar]");
            assertFalse(StringParser.startsNestedInlineContainer(parser, Integer.valueOf(6)));
        }

        /**
         * 上游 {@code test_starts_nested_inline_container_rejects_object_with_non_key_start_after_colon}。
         * @see tests/test_parse_string.py:471 test_starts_nested_inline_container_rejects_object_with_non_key_start_after_colon
         */
        @Test
        void startsNestedInlineContainerRejectsObjectWithNonKeyStartAfterColon() {
            JsonParser parser = new JsonParser("{foo: {-bar}}");
            assertFalse(StringParser.startsNestedInlineContainer(parser, Integer.valueOf(6)));
        }

        /**
         * 上游 {@code test_skip_inline_container_skips_nested_inline_container}。
         * @see tests/test_parse_string.py:476 test_skip_inline_container_skips_nested_inline_container
         */
        @Test
        void skipInlineContainerSkipsNestedInlineContainer() {
            JsonParser parser = new JsonParser("[{items: [1, 2]}] tail");
            assertEquals(Integer.valueOf(17), StringParser.skipInlineContainer(parser, Integer.valueOf(0)));
        }

        /**
         * 上游 {@code test_skip_inline_container_keeps_hash_like_literal_content}。
         * @see tests/test_parse_string.py:481 test_skip_inline_container_keeps_hash_like_literal_content
         */
        @Test
        void skipInlineContainerKeepsHashLikeLiteralContent() {
            JsonParser parser = new JsonParser("[# literal] tail");
            assertEquals(Integer.valueOf(11), StringParser.skipInlineContainer(parser, Integer.valueOf(0)));
        }

        /**
         * 上游 {@code test_skip_inline_container_keeps_line_comment_like_literal_content}。
         * @see tests/test_parse_string.py:486 test_skip_inline_container_keeps_line_comment_like_literal_content
         */
        @Test
        void skipInlineContainerKeepsLineCommentLikeLiteralContent() {
            JsonParser parser = new JsonParser("[http://x] tail");
            assertEquals(Integer.valueOf(10), StringParser.skipInlineContainer(parser, Integer.valueOf(0)));
        }

        /**
         * 上游 {@code test_skip_inline_container_keeps_block_comment_like_literal_content}。
         * @see tests/test_parse_string.py:491 test_skip_inline_container_keeps_block_comment_like_literal_content
         */
        @Test
        void skipInlineContainerKeepsBlockCommentLikeLiteralContent() {
            JsonParser parser = new JsonParser("[a/*b*/c] tail");
            assertEquals(Integer.valueOf(9), StringParser.skipInlineContainer(parser, Integer.valueOf(0)));
        }

        /**
         * 上游 {@code test_skip_inline_container_keeps_regex_like_literal_content}。
         * @see tests/test_parse_string.py:496 test_skip_inline_container_keeps_regex_like_literal_content
         */
        @Test
        void skipInlineContainerKeepsRegexLikeLiteralContent() {
            JsonParser parser = new JsonParser("[/a//b/] tail");
            assertEquals(Integer.valueOf(8), StringParser.skipInlineContainer(parser, Integer.valueOf(0)));
        }

        /**
         * 上游 {@code test_skip_inline_container_keeps_unmatched_inner_delimiter_as_literal_content}。
         * @see tests/test_parse_string.py:501 test_skip_inline_container_keeps_unmatched_inner_delimiter_as_literal_content
         */
        @Test
        void skipInlineContainerKeepsUnmatchedInnerDelimiterAsLiteralContent() {
            JsonParser parser = new JsonParser("[foo[bar] tail");
            assertEquals(Integer.valueOf(9), StringParser.skipInlineContainer(parser, Integer.valueOf(0)));
        }

        /**
         * 上游 {@code test_skip_inline_container_rejects_unterminated_container}。
         * @see tests/test_parse_string.py:506 test_skip_inline_container_rejects_unterminated_container
         */
        @Test
        void skipInlineContainerRejectsUnterminatedContainer() {
            JsonParser parser = new JsonParser("[1, 2");
            assertNull(StringParser.skipInlineContainer(parser, Integer.valueOf(0)));
        }

        /**
         * 上游 {@code test_skip_inline_container_rejects_unterminated_string_inside_container}。
         * @see tests/test_parse_string.py:511 test_skip_inline_container_rejects_unterminated_string_inside_container
         */
        @Test
        void skipInlineContainerRejectsUnterminatedStringInsideContainer() {
            JsonParser parser = new JsonParser("[\"unterminated");
            assertNull(StringParser.skipInlineContainer(parser, Integer.valueOf(0)));
        }

        /**
         * 上游 {@code test_skip_inline_container_rejects_unterminated_block_comment}。
         * @see tests/test_parse_string.py:516 test_skip_inline_container_rejects_unterminated_block_comment
         */
        @Test
        void skipInlineContainerRejectsUnterminatedBlockComment() {
            JsonParser parser = new JsonParser("[/* c");
            assertNull(StringParser.skipInlineContainer(parser, Integer.valueOf(0)));
        }

        /**
         * 上游 {@code test_update_inline_container_stack_starts_tracking_pending_container}。
         * @see tests/test_parse_string.py:521 test_update_inline_container_stack_starts_tracking_pending_container
         */
        @Test
        void updateInlineContainerStackStartsTrackingPendingContainer() {
            List<String> stack = new ArrayList<>();
            InlineContainerUpdate update = ObjectValueContext.updateInlineContainerStack("[", Boolean.TRUE, stack);
            assertFalse(update.pendingInlineContainer());
            assertFalse(update.keepChar());
            assertEquals(list("["), stack);
        }

        /**
         * 上游 {@code test_update_inline_container_stack_tracks_nested_container}。
         * @see tests/test_parse_string.py:532 test_update_inline_container_stack_tracks_nested_container
         */
        @Test
        void updateInlineContainerStackTracksNestedContainer() {
            List<String> stack = new ArrayList<>(List.of("["));
            InlineContainerUpdate update = ObjectValueContext.updateInlineContainerStack("{", Boolean.FALSE, stack);
            assertFalse(update.pendingInlineContainer());
            assertFalse(update.keepChar());
            assertEquals(list("[", "{"), stack);
        }

        /**
         * 上游 {@code test_update_inline_container_stack_keeps_closing_container_character}。
         * @see tests/test_parse_string.py:543 test_update_inline_container_stack_keeps_closing_container_character
         */
        @Test
        void updateInlineContainerStackKeepsClosingContainerCharacter() {
            List<String> stack = new ArrayList<>(List.of("["));
            InlineContainerUpdate update = ObjectValueContext.updateInlineContainerStack("]", Boolean.FALSE, stack);
            assertFalse(update.pendingInlineContainer());
            assertTrue(update.keepChar());
            assertEquals(list(), stack);
        }

        /**
         * 上游 {@code test_scan_string_body_keeps_closing_inline_container_character}。
         * @see tests/test_parse_string.py:554 test_scan_string_body_keeps_closing_inline_container_character
         */
        @Test
        void scanStringBodyKeepsClosingInlineContainerCharacter() {
            JsonParser parser = new JsonParser("]\"");
            parser.context.set(ContextValues.OBJECT_VALUE);
            StringParseState state = new StringParseState();
            state.stringAcc.append("x");
            state.inlineContainerStack.addAll(List.of("["));
            String ch = StringParser.scanStringBody(parser, state);
            assertEquals("\"", ch);
            assertEquals("x]", state.stringAcc.toString());
            assertEquals(list(), state.inlineContainerStack);
        }

        /**
         * 上游 {@code test_scan_string_body_closes_low_smart_quote_span_with_unicode_quote}。
         * @see tests/test_parse_string.py:566 test_scan_string_body_closes_low_smart_quote_span_with_unicode_quote
         */
        @Test
        void scanStringBodyClosesLowSmartQuoteSpanWithUnicodeQuote() {
            JsonParser parser = new JsonParser("\u201d\"");
            parser.context.set(ContextValues.OBJECT_VALUE);
            StringParseState state = new StringParseState();
            state.rstringDelimiter = "\"\0";
            state.stringAcc.append("prefix");
            String ch = StringParser.scanStringBody(parser, state);
            assertEquals("\"", ch);
            assertEquals("prefix\u201d", state.stringAcc.toString());
            assertEquals("\"", state.rstringDelimiter);
        }

        /**
         * 上游 {@code test_quoted_object_member_follows_rejects_unquoted_next_key}。
         * @see tests/test_parse_string.py:578 test_quoted_object_member_follows_rejects_unquoted_next_key
         */
        @Test
        void quotedObjectMemberFollowsRejectsUnquotedNextKey() {
            JsonParser parser = new JsonParser("\"\n\", bare");
            assertFalse(StringParser.quotedObjectMemberFollows(parser, Integer.valueOf(2)));
        }

        /**
         * 上游 {@code test_quoted_object_member_follows_rejects_unterminated_next_key}。
         * @see tests/test_parse_string.py:583 test_quoted_object_member_follows_rejects_unterminated_next_key
         */
        @Test
        void quotedObjectMemberFollowsRejectsUnterminatedNextKey() {
            JsonParser parser = new JsonParser("\"\n\", \"unterminated");
            assertFalse(StringParser.quotedObjectMemberFollows(parser, Integer.valueOf(2)));
        }

        /**
         * 上游 {@code test_quoted_object_member_follows_accepts_single_quoted_next_key}。
         * @see tests/test_parse_string.py:588 test_quoted_object_member_follows_accepts_single_quoted_next_key
         */
        @Test
        void quotedObjectMemberFollowsAcceptsSingleQuotedNextKey() {
            JsonParser parser = new JsonParser("\"\n\", 'b': 1");
            assertTrue(StringParser.quotedObjectMemberFollows(parser, Integer.valueOf(2)));
        }

        /**
         * 上游 {@code test_quoted_object_member_follows_accepts_curly_quoted_next_key}。
         * @see tests/test_parse_string.py:593 test_quoted_object_member_follows_accepts_curly_quoted_next_key
         */
        @Test
        void quotedObjectMemberFollowsAcceptsCurlyQuotedNextKey() {
            JsonParser parser = new JsonParser("\"\n\", \u201cb\u201d: 1");
            assertTrue(StringParser.quotedObjectMemberFollows(parser, Integer.valueOf(2)));
        }

        /**
         * 上游 {@code test_quoted_object_member_follows_accepts_comment_before_next_key}。
         * @see tests/test_parse_string.py:598 test_quoted_object_member_follows_accepts_comment_before_next_key
         */
        @Test
        void quotedObjectMemberFollowsAcceptsCommentBeforeNextKey() {
            JsonParser parser = new JsonParser("\"\n\", // c\n\"b\": 1");
            assertTrue(StringParser.quotedObjectMemberFollows(parser, Integer.valueOf(2)));
        }

        /**
         * 上游 {@code test_quoted_object_member_follows_accepts_hash_comment_before_next_key}。
         * @see tests/test_parse_string.py:603 test_quoted_object_member_follows_accepts_hash_comment_before_next_key
         */
        @Test
        void quotedObjectMemberFollowsAcceptsHashCommentBeforeNextKey() {
            JsonParser parser = new JsonParser("\"\n\", # c\n\"b\": 1");
            assertTrue(StringParser.quotedObjectMemberFollows(parser, Integer.valueOf(2)));
        }

        /**
         * 上游 {@code test_quoted_object_member_follows_accepts_block_comment_before_next_key}。
         * @see tests/test_parse_string.py:608 test_quoted_object_member_follows_accepts_block_comment_before_next_key
         */
        @Test
        void quotedObjectMemberFollowsAcceptsBlockCommentBeforeNextKey() {
            JsonParser parser = new JsonParser("\"\n\", /* c */ \"b\": 1");
            assertTrue(StringParser.quotedObjectMemberFollows(parser, Integer.valueOf(2)));
        }

        /**
         * 上游 {@code test_quoted_object_member_follows_accepts_comment_before_bare_next_key}。
         * @see tests/test_parse_string.py:613 test_quoted_object_member_follows_accepts_comment_before_bare_next_key
         */
        @Test
        void quotedObjectMemberFollowsAcceptsCommentBeforeBareNextKey() {
            JsonParser parser = new JsonParser("\"\n\", // c\n b: 1");
            assertTrue(StringParser.quotedObjectMemberFollows(parser, Integer.valueOf(2)));
        }

        /**
         * 上游 {@code test_quoted_object_member_follows_accepts_bare_next_key}。
         * @see tests/test_parse_string.py:618 test_quoted_object_member_follows_accepts_bare_next_key
         */
        @Test
        void quotedObjectMemberFollowsAcceptsBareNextKey() {
            JsonParser parser = new JsonParser("\"\n\",\n b: 1");
            assertTrue(StringParser.quotedObjectMemberFollows(parser, Integer.valueOf(2)));
        }

        /**
         * 上游 {@code test_quoted_object_member_follows_rejects_trailing_comma_endings}。
         * @see tests/test_parse_string.py:623 test_quoted_object_member_follows_rejects_trailing_comma_endings
         */
        @Test
        void quotedObjectMemberFollowsRejectsTrailingCommaEndings() {
            assertFalse(StringParser.quotedObjectMemberFollows(new JsonParser("\"\n\",}"), Integer.valueOf(2)));
            assertFalse(StringParser.quotedObjectMemberFollows(new JsonParser("\"\n\","), Integer.valueOf(2)));
        }

        /**
         * 上游 {@code test_quoted_object_member_follows_rejects_unclosed_block_comment_before_next_key}。
         * @see tests/test_parse_string.py:628 test_quoted_object_member_follows_rejects_unclosed_block_comment_before_next_key
         */
        @Test
        void quotedObjectMemberFollowsRejectsUnclosedBlockCommentBeforeNextKey() {
            JsonParser parser = new JsonParser("\"\n\", /* c");
            assertFalse(StringParser.quotedObjectMemberFollows(parser, Integer.valueOf(2)));
        }

        /**
         * 上游 {@code test_quoted_object_member_follows_rejects_array_after_comment}。
         * @see tests/test_parse_string.py:633 test_quoted_object_member_follows_rejects_array_after_comment
         */
        @Test
        void quotedObjectMemberFollowsRejectsArrayAfterComment() {
            JsonParser parser = new JsonParser("\"\n\", /* c */ [1, 2]");
            assertFalse(StringParser.quotedObjectMemberFollows(parser, Integer.valueOf(2)));
        }

        /**
         * 上游 {@code test_parse_string_empty_single_quoted_key}。
         * @see tests/test_parse_string.py:638 test_parse_string_empty_single_quoted_key
         */
        @Test
        void parseStringEmptySingleQuotedKey() {
            assertRepairsTo("{\"\": 1}", "{'': 1}");
        }

    }

    // ---------------------------------------------------------- tests/test_parse_object.py
    @Nested
    class ParseObject {

        /**
         * 上游 {@code test_parse_object}。
         * @see tests/test_parse_object.py:4 test_parse_object
         */
        @Test
        void parseObject() {
            assertEquals(obj(), repair("{}"), "{}");
            assertEquals(obj("key", "value", "key2", Integer.valueOf(1), "key3", Boolean.TRUE), repair("{ \"key\": \"value\", \"key2\": 1, \"key3\": True }"), "{ \"key\": \"value\", \"key2\": 1, \"key3\": True }");
            assertEquals(obj(), repair("{"), "{");
            assertEquals(obj("key", "value", "key2", Integer.valueOf(1), "key3", null), repair("{ \"key\": value, \"key2\": 1 \"key3\": null }"), "{ \"key\": value, \"key2\": 1 \"key3\": null }");
            assertRepairsTo("{}", "   {  }   ");
            assertRepairsTo("{}", "{");
            assertEquals("", repair("}"), "}");
            assertRepairsTo("{}", "{\"");
        }

        /**
         * 上游 {@code test_parse_object_edge_cases}：36 条断言，前 34 条走默认路径，最后 2 条走跳过快路径。
         * @see tests/test_parse_object.py:23 test_parse_object_edge_cases
         */
        @Test
        void parseObjectEdgeCases() {
            assertRepairsTo("{\"foo\": []}", "{foo: [}");
            assertRepairsTo("{\"\": \"value\"}", "{\"\": \"value\"");
            assertRepairsTo("{\"key\": \"v\\\"alue\\\"\"}", "{\"key\": \"v\"alue\"}");
            assertRepairsTo("{\"value_1\": true, \"value_2\": \"data\"}", "{\"value_1\": true, COMMENT \"value_2\": \"data\"}");
            assertRepairsTo("{\"value_1\": true, \"value_2\": \"data\"}", "{\"value_1\": true, SHOULD_NOT_EXIST \"value_2\": \"data\" AAAA }");
            assertRepairsTo("{\"\": true, \"key2\": \"value2\"}", "{\"\" : true, \"key2\": \"value2\"}");
            assertRepairsTo("{\"answer\": [{\"traits\": \"Female aged 60+\", \"answer1\": \"5\"}]}", "{\"\"answer\"\":[{\"\"traits\"\":''Female aged 60+'',\"\"answer1\"\":\"\"5\"\"}]}");
            assertRepairsTo("{\"words\": \"abcdef\", \"numbers\": 12345, \"words2\": \"ghijkl\"}", "{ \"words\": abcdef\", \"numbers\": 12345\", \"words2\": ghijkl\" }");
            assertRepairsTo("{\"number\": 1, \"reason\": \"According...\", \"ans\": \"YES\"}", "{\"number\": 1,\"reason\": \"According...\"\"ans\": \"YES\"}");
            assertRepairsTo("{\"a\": \"{ b\"}", "{ \"a\" : \"{ b\": {} }\" }");
            assertRepairsTo("{\"b\": \"xxxxx\"}", "{\"b\": \"xxxxx\" true}");
            assertRepairsTo("{\"key\": \"Lorem \\\"ipsum\\\" s,\"}", "{\"key\": \"Lorem \"ipsum\" s,\"}");
            assertRepairsTo("{\"lorem\": \"ipsum, sic, datum.\"}", "{\"lorem\": ipsum, sic, datum.\",}");
            assertRepairsTo("{\"lorem\": \"sic tamet.\", \"ipsum\": \"sic tamet\", \"sic\": \"ipsum\"}", "{\"lorem\": sic tamet. \"ipsum\": sic tamet, quick brown fox. \"sic\": ipsum}");
            assertRepairsTo("{\"lorem_ipsum\": \"sic tamet, quick brown fox.\"}", "{\"lorem_ipsum\": \"sic tamet, quick brown fox. }");
            assertRepairsTo("{\"key\": \"value\", \" key2\": \"value2\"}", "{\"key\":value, \" key2\":\"value2\" }");
            assertRepairsTo("{\"key\": \"value\", \"key2\": \"value2\"}", "{\"key\":value \"key2\":\"value2\" }");
            assertRepairsTo("{\"text\": \"words{words in brackets}more words\"}", "{'text': 'words{words in brackets}more words'}");
            assertRepairsTo("{\"text\": \"words{words in brackets}\"}", "{text:words{words in brackets}}");
            assertRepairsTo("{\"text\": \"words{words in brackets}m\"}", "{text:words{words in brackets}m}");
            assertRepairsTo("{\"key\": \"value, value2\"}", "{\"key\": \"value, value2\"```");
            assertRepairsTo("{\"key\": \"value\"}", "{\"key\": \"value}```");
            assertRepairsTo("{\"key\": \"value\", \"key2\": \"value2\"}", "{key:value,key2:value2}");
            assertRepairsTo("{\"key\": \"value\"}", "{\"key:\"value\"}");
            assertRepairsTo("{\"key\": \"value\"}", "{\"key:value}");
            assertRepairsTo("[{\"lorem\": {\"ipsum\": \"sic\"}}, {\"lorem\": {\"ipsum\": \"sic\"}}]", "[{\"lorem\": {\"ipsum\": \"sic\"}, \"\"\"\" \"lorem\": {\"ipsum\": \"sic\"}]");
            assertRepairsTo("{\"key\": [\"arrayvalue\", \"arrayvalue1\", \"arrayvalue2\"], \"key3\": \"value3\"}", "{ \"key\": [\"arrayvalue\"], [\"arrayvalue1\"], [\"arrayvalue2\"], \"key3\": \"value3\" }");
            assertRepairsTo("{\"key\": [[1, 2, 3], \"a\", \"b\", [4, 5, 6], [7, 8, 9]]}", "{ \"key\": [[1, 2, 3], \"a\", \"b\"], [[4, 5, 6], [7, 8, 9]] }");
            assertRepairsTo("{\"key\": [\"arrayvalue\"], \"key3\": \"value3\", \"arrayvalue1\": \"\"}", "{ \"key\": [\"arrayvalue\"], \"key3\": \"value3\", [\"arrayvalue1\"] }");
            assertRepairsTo("{\"key\": \"{\\\"key\\\":[\\\"value\\\"],\\\"key2\\\":\\\"value2\\\"}\"}", "{\"key\": \"{\\\\\"key\\\\\\\":[\\\"value\\\\\\\"],\\\"key2\\\":\"value2\"}\"}");
            assertRepairsTo("{\"key\": \"\", \"key2\": \"value2\"}", "{\"key\": , \"key2\": \"value2\"}");
            assertRepairsTo("{\"array\": [{\"key\": \"value\"}], \"key2\": \"value2\"}", "{\"array\":[{\"key\": \"value\"], \"key2\": \"value2\"}");
            assertRepairsTo("[{\"key\": \"value\"}, {\"key\": \"value\"}]", "[{\"key\":\"value\"}},{\"key\":\"value\"}]");
            assertRepairsTo("{\"key\": [{\"a\": {\"duplicated_key\": \"duplicated_value\"}}]}", "{'key': ['a':{'duplicated_key': 'duplicated_value', 'duplicated_key': 'duplicated_value'}]}");
            assertEquals(list(obj("b", "v2")), repairSkipFastPath("[{\"b\":\"v2\",\"b\":\"v2\"}]"), "[{\"b\":\"v2\",\"b\":\"v2\"}]");
            assertEquals(list("item1", "item2", "item3"), repairSkipFastPath("{'item1', 'item2', 'item3'}"), "{'item1', 'item2', 'item3'}");
        }

        /**
         * 上游 {@code test_parse_object_empty_object_array_fallback_preserves_legacy_key_context}。
         * @see tests/test_parse_object.py:137 test_parse_object_empty_object_array_fallback_preserves_legacy_key_context
         */
        @Test
        void parseObjectEmptyObjectArrayFallbackPreservesLegacyKeyContext() {
            assertEquals(list(list(Integer.valueOf(5))), repairSkipFastPath("[{5}s "), "[{5}s ");
        }

        /**
         * 上游 {@code test_parse_object_merge_at_the_end}。
         * @see tests/test_parse_object.py:141 test_parse_object_merge_at_the_end
         */
        @Test
        void parseObjectMergeAtTheEnd() {
            assertRepairsTo("{\"key\": \"value\", \"key2\": \"value2\"}", "{\"key\": \"value\"}, \"key2\": \"value2\"}");
            assertRepairsTo("{\"key\": \"value\", \"key2\": \"\"}", "{\"key\": \"value\"}, \"key2\": }");
            assertRepairsTo("{\"key\": \"value\"}", "{\"key\": \"value\"}, []");
            assertRepairsTo("[{\"key\": \"value\"}, [\"abc\"]]", "{\"key\": \"value\"}, [\"abc\"]");
            assertRepairsTo("{\"key\": \"value\"}", "{\"key\": \"value\"}, {}");
            assertRepairsTo("{\"key\": \"value\", \"\": \"value2\"}", "{\"key\": \"value\"}, \"\" : \"value2\"}");
            assertRepairsTo("{\"key\": \"value\", \"key2\": \"value2\"}", "{\"key\": \"value\"}, \"key2\" \"value2\"}");
            assertRepairsTo("{\"key1\": \"value1\", \"key2\": \"value2\", \"key3\": \"value3\"}", "{\"key1\": \"value1\"}, \"key2\": \"value2\", \"key3\": \"value3\"}");
        }

    }

    // ---------------------------------------------------------- tests/test_parse_array.py
    @Nested
    class ParseArray {

        /**
         * 上游 {@code test_parse_array}。
         * @see tests/test_parse_array.py:5 test_parse_array
         */
        @Test
        void parseArray() {
            assertEquals(list(), repair("[]"), "[]");
            assertEquals(list(Integer.valueOf(1), Integer.valueOf(2), Integer.valueOf(3), Integer.valueOf(4)), repair("[1, 2, 3, 4]"), "[1, 2, 3, 4]");
            assertEquals(list(), repair("["), "[");
            assertRepairsTo("[[1]]", "[[1\n\n]");
        }

        /**
         * 上游 {@code test_parse_array_edge_cases}。
         * @see tests/test_parse_array.py:12 test_parse_array_edge_cases
         */
        @Test
        void parseArrayEdgeCases() {
            assertRepairsTo("[]", "[{]");
            assertRepairsTo("[]", "[");
            assertRepairsTo("[]", "[\"");
            assertEquals("", repair("]"), "]");
            assertRepairsTo("[1, 2, 3]", "[1, 2, 3,");
            assertRepairsTo("[1, 2, 3]", "[1, 2, 3, ...]");
            assertRepairsTo("[1, 2, 3]", "[1, 2, ... , 3]");
            assertRepairsTo("[1, 2, \"...\", 3]", "[1, 2, '...', 3]");
            assertRepairsTo("[true, false, null]", "[true, false, null, ...]");
            assertRepairsTo("[\"a\", \"b\", \"c\", 1]", "[\"a\" \"b\" \"c\" 1");
            assertRepairsTo("{\"employees\": [\"John\", \"Anna\"]}", "{\"employees\":[\"John\", \"Anna\",");
            assertRepairsTo("{\"employees\": [\"John\", \"Anna\", \"Peter\"]}", "{\"employees\":[\"John\", \"Anna\", \"Peter");
            assertRepairsTo("{\"key1\": {\"key2\": [1, 2, 3]}}", "{\"key1\": {\"key2\": [1, 2, 3");
            assertRepairsTo("{\"key\": [\"value\"]}", "{\"key\": [\"value]}");
            assertRepairsTo("[\"lorem \\\"ipsum\\\" sic\"]", "[\"lorem \"ipsum\" sic\"]");
            assertRepairsTo("{\"key1\": [\"value1\", \"value2\"], \"key2\": [\"value3\", \"value4\"]}", "{\"key1\": [\"value1\", \"value2\"}, \"key2\": [\"value3\", \"value4\"]}");
            assertRepairsTo("{\"headers\": [\"A\", \"B\", \"C\"], \"rows\": [[\"r1a\", \"r1b\", \"r1c\"], [\"r2a\", \"r2b\", \"r2c\"], [\"r3a\", \"r3b\", \"r3c\"], [\"r4a\", \"r4b\", \"r4c\"], [\"r5a\", \"r5b\", \"r5c\"]]}", "{\"headers\": [\"A\", \"B\", \"C\"], \"rows\": [[\"r1a\", \"r1b\", \"r1c\"], [\"r2a\", \"r2b\", \"r2c\"], \"r3a\", \"r3b\", \"r3c\"], [\"r4a\", \"r4b\", \"r4c\"], [\"r5a\", \"r5b\", \"r5c\"]]}");
            assertRepairsTo("{\"key\": [\"value\", \"value1\", \"value2\"]}", "{\"key\": [\"value\" \"value1\" \"value2\"]}");
            assertRepairsTo("{\"key\": [\"lorem \\\"ipsum\\\" dolor \\\"sit\\\" amet, \\\"consectetur\\\" \", \"lorem \\\"ipsum\\\" dolor\", \"lorem\"]}", "{\"key\": [\"lorem \"ipsum\" dolor \"sit\" amet, \"consectetur\" \", \"lorem \"ipsum\" dolor\", \"lorem\"]}");
            assertRepairsTo("{\"k\\\"e\\\"y\": \"value\"}", "{\"k\"e\"y\": \"value\"}");
            assertRepairsTo("[{\"key\": \"value\"}]", "[\"key\":\"value\"}]");
            assertRepairsTo("[{\"key\": \"value\"}]", "[\"key\":\"value\"]");
            assertRepairsTo("[{\"key\": \"value\"}]", "[ \"key\":\"value\"]");
            assertRepairsTo("[{\"key\": \"value\"}, [\"key\"]]", "[{\"key\": \"value\", \"key");
            assertRepairsTo("[\"key1\", \"key2\"]", "{'key1', 'key2'}");
        }

        /**
         * 上游 {@code test_parse_array_python_tuple_literals}。
         * @see tests/test_parse_array.py:53 test_parse_array_python_tuple_literals
         */
        @Test
        void parseArrayPythonTupleLiterals() {
            assertEquals(list("a", "b", "c"), repair("(\"a\", \"b\", \"c\")"), "(\"a\", \"b\", \"c\")");
            assertEquals(list(list(Integer.valueOf(1), Integer.valueOf(2)), list(Integer.valueOf(3), Integer.valueOf(4))), repair("((1, 2), (3, 4))"), "((1, 2), (3, 4))");
            assertEquals(obj("coords", list(Integer.valueOf(1), Integer.valueOf(2)), "ok", Boolean.TRUE), repair("{\"coords\": (1, 2), \"ok\": true}"), "{\"coords\": (1, 2), \"ok\": true}");
            assertEquals(obj("empty", list()), repair("{\"empty\": ()}"), "{\"empty\": ()}");
        }

        /**
         * 上游 {@code test_parse_array_parenthesized_scalar_keeps_scalar_shape}。
         * @see tests/test_parse_array.py:60 test_parse_array_parenthesized_scalar_keeps_scalar_shape
         */
        @Test
        void parseArrayParenthesizedScalarKeepsScalarShape() {
            assertEquals(Integer.valueOf(1), repair("(1)"), "(1)");
            assertEquals("x", repair("(\"x\")"), "(\"x\")");
            assertEquals(obj("scalar_group", Integer.valueOf(1)), repair("{\"scalar_group\": (1)}"), "{\"scalar_group\": (1)}");
            assertEquals(obj("string_group", "x"), repair("{\"string_group\": (\"x\")}"), "{\"string_group\": (\"x\")}");
        }

        /**
         * 上游 {@code test_parenthesized_tuple_classifier_handles_nested_delimiters_and_missing_close}。
         * @see tests/test_parse_array.py:74 test_parenthesized_tuple_classifier_handles_nested_delimiters_and_missing_close
         */
        @Test
        void parenthesizedTupleClassifierHandlesNestedDelimitersAndMissingClose() {
            JsonParser parser = new JsonParser("({\"text\": \"a\\\\b\", \"items\": [1]})");
            assertFalse(parser.parenthesizedIsExplicitTuple());
            parser = new JsonParser("(1");
            assertFalse(parser.parenthesizedIsExplicitTuple());
        }

        /**
         * 上游 {@code test_top_level_parenthesized_value_gate_rejects_prose_and_accepts_standalone_jsonish_values}。
         * @see tests/test_parse_array.py:82 test_top_level_parenthesized_value_gate_rejects_prose_and_accepts_standalone_jsonish_values
         */
        @Test
        void topLevelParenthesizedValueGateRejectsProseAndAcceptsStandaloneJsonishValues() {
            JsonParser parser = new JsonParser("(");
            assertFalse(parser.topLevelParenthesizedCanStartValue());
            parser = new JsonParser("(note)\n{\"key\": 1}");
            assertFalse(parser.topLevelParenthesizedCanStartValue());
            parser = new JsonParser("(1");
            assertTrue(parser.topLevelParenthesizedCanStartValue());
            parser = new JsonParser("([\"a\\\\b\"], {\"k\": 1})\n");
            assertTrue(parser.topLevelParenthesizedCanStartValue());
        }

        /**
         * 上游 {@code test_parse_array_missing_quotes}。
         * @see tests/test_parse_array.py:96 test_parse_array_missing_quotes
         */
        @Test
        void parseArrayMissingQuotes() {
            assertRepairsTo("[\"value1\", \"value2\", \"value3\"]", "[\"value1\" value2\", \"value3\"]");
            assertRepairsTo("{\"bad_one\": [\"Lorem Ipsum\", \"consectetur\", \"comment\"], \"good_one\": [\"elit\", \"sed\", \"tempor\"]}", "{\"bad_one\":[\"Lorem Ipsum\", \"consectetur\" comment\" ], \"good_one\":[ \"elit\", \"sed\", \"tempor\"]}");
            assertRepairsTo("{\"bad_one\": [\"Lorem Ipsum\", \"consectetur\", \"comment\"], \"good_one\": [\"elit\", \"sed\", \"tempor\"]}", "{\"bad_one\": [\"Lorem Ipsum\",\"consectetur\" comment],\"good_one\": [\"elit\",\"sed\",\"tempor\"]}");
        }

    }

    // ---------------------------------------------------------- tests/test_parse_comment.py
    @Nested
    class ParseComment {

        /**
         * 上游 {@code test_parse_comment}。
         * @see tests/test_parse_comment.py:4 test_parse_comment
         */
        @Test
        void parseComment() {
            assertEquals("", repair("/"), "/");
            assertTrue(PyObj.truthy(repair("/* comment */ {\"key\": \"value\"}")), "/* comment */ {\"key\": \"value\"}");
            assertRepairsTo("{\"key\": {\"key2\": \"value2\"}}", "{ \"key\": { \"key2\": \"value2\" // comment }, \"key3\": \"value3\" }");
            assertRepairsTo("{\"key\": {\"key2\": \"value2\"}, \"key3\": \"value3\"}", "{ \"key\": { \"key2\": \"value2\" // comment\n}, \"key3\": \"value3\" }");
            assertRepairsTo("{\"key\": {\"key2\": \"value2\"}, \"key3\": \"value3\"}", "{ \"key\": { \"key2\": \"value2\" # comment }, \"key3\": \"value3\" }");
            assertRepairsTo("{\"key\": {\"key2\": \"value2\"}, \"key3\": \"value3\"}", "{ \"key\": { \"key2\": \"value2\" /* comment */ }, \"key3\": \"value3\" }");
            assertRepairsTo("[\"value\", \"value2\"]", "[ \"value\", /* comment */ \"value2\" ]");
            assertRepairsTo("{\"key\": \"value\"}", "{ \"key\": \"value\" /* comment");
        }

        /**
         * 上游 {@code test_line_comment_brackets_do_not_close_array_items}：多行输入逐字符照搬（含缩进与换行）。
         * @see tests/test_parse_comment.py:38 test_line_comment_brackets_do_not_close_array_items
         */
        @Test
        void lineCommentBracketsDoNotCloseArrayItems() {
            String raw = "\n    {\n        \"Changes\": [\n            //object a\n            {\n                \"Action\": \"1\"\n            },\n            //object b ]\n            {\n                \"Action\": \"2\"\n            },\n            //object c ]\n            {\n                \"Action\": \"3\"\n            }\n        ]\n    }\n    ";
            assertEquals(obj("Changes", list(obj("Action", "1"), obj("Action", "2"), obj("Action", "3"))),
                    repairSkipFastPath(raw), raw);
        }

    }

    // ---------------------------------------------------------- tests/test_parse_number.py
    @Nested
    class ParseNumber {

        /**
         * 上游 {@code test_parse_number}。
         * @see tests/test_parse_number.py:4 test_parse_number
         */
        @Test
        void parseNumber() {
            assertEquals(Integer.valueOf(1), repair("1"), "1");
            assertEquals(Double.valueOf(1.2), repair("1.2"), "1.2");
            assertEquals(obj("value", Integer.valueOf(82461110)), repair("{\"value\": 82_461_110}"), "{\"value\": 82_461_110}");
            assertEquals(obj("value", Double.valueOf(1234.56)), repair("{\"value\": 1_234.5_6}"), "{\"value\": 1_234.5_6}");
        }

        /**
         * 上游 {@code test_parse_number_edge_cases}。
         * @see tests/test_parse_number.py:11 test_parse_number_edge_cases
         */
        @Test
        void parseNumberEdgeCases() {
            assertRepairsTo("{\"test_key\": [\"test_value\", \"test_value2\"]}", " - { \"test_key\": [\"test_value\", \"test_value2\"] }");
            assertRepairsTo("{\"key\": \"1/3\"}", "{\"key\": 1/3}");
            assertRepairsTo("{\"key\": 0.25}", "{\"key\": .25}");
            assertRepairsTo("{\"here\": \"now\", \"key\": \"1/3\", \"foo\": \"bar\"}", "{\"here\": \"now\", \"key\": 1/3, \"foo\": \"bar\"}");
            assertRepairsTo("{\"key\": \"12345/67890\"}", "{\"key\": 12345/67890}");
            assertRepairsTo("[105, 12]", "[105,12");
            assertRepairsTo("{\"key\": \"105,12\"}", "{\"key\", 105,12,");
            assertRepairsTo("{\"key\": \"1/3\", \"foo\": \"bar\"}", "{\"key\": 1/3, \"foo\": \"bar\"}");
            assertRepairsTo("{\"key\": \"10-20\"}", "{\"key\": 10-20}");
            assertRepairsTo("{\"key\": \"1.1.1\"}", "{\"key\": 1.1.1}");
            assertRepairsTo("[]", "[- ");
            assertRepairsTo("{\"key\": 1.0}", "{\"key\": 1. }");
            assertRepairsTo("{\"key\": 10000000000.0}", "{\"key\": 1e10 }");
            assertRepairsTo("{\"key\": 1}", "{\"key\": 1e }");
            assertRepairsTo("{\"key\": \"1notanumber\"}", "{\"key\": 1notanumber }");
            assertRepairsTo("{\"rowId\": \"57eeeeb1-450b-482c-81b9-4be77e95dee2\"}", "{\"rowId\": 57eeeeb1-450b-482c-81b9-4be77e95dee2}");
            assertRepairsTo("[1, \"2notanumber\"]", "[1, 2notanumber]");
        }

    }


}
