package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;

/**
 * 黄金语料回放：原版 0.60.1 对每条输入的输出已记录在 golden.json，这里逐条复现。
 *
 * <p>
 * 系统属性 {@code golden.filter}（正则，整体匹配 input）选择用例；不带时回放全量。
 * 移植完成前（{@link GoldenCases#PORT_COMPLETE} 为 false）不带过滤式的回放整体跳过，在测试摘要里显示为 skipped：
 * 未移植的解析器必然失败，不能让默认构建一直红着、掩盖真正的回归。带过滤式时照常回放，各任务按移植进度换过滤式。
 * {@code error} 非空的记录必须抛 {@link JsonRepairException}；其余记录的结果与 {@code output}
 * 的 JSON 树相等。
 */
public class JsonRepairGoldenTest {

	/** 选择用例的系统属性：正则，整体匹配 input。 */
	private static final String FILTER_PROPERTY = "golden.filter";

	/**
	 * 系统属性：为真时回放跳过严格解析的快路径，每条输入都直接走修复解析器。
	 *
	 * <p>
	 * <b>不要用它做验收。</b> 黄金语料记录的是原版默认调用（先尝试严格解析）的结果，所以验收标准是不带本属性的默认回放。
	 * 强制跳过快路径后，有些输入走的就不是记录输出时的那条路径，结果本来就会不同：原版自己对同一个输入在两条路径上
	 * 给出的结果就不一样（2026-12-21 实测，全部语料里有 35 条这样的输入，例如输入 {@code 1} 默认得到整数 1，
	 * 强制走修复解析则得到空字符串）。带着本属性回放时，这 35 条会失败，这不是移植的问题。
	 *
	 * <p>
	 * 本属性的用途有限：只在原版两条路径结果相同的输入上，用来确认修复解析器也给出了同样的结果。
	 * 要验证修复解析器本身，用差分模糊测试（{@code tools/fuzz_json_repair.py}），它直接拿原版的修复路径做比较。
	 */
		private static final String SKIP_FAST_PATH_PROPERTY = "golden.skipFastPath";

	/**
	 * 选择用例的系统属性：逗号分隔的用例编号。设置时优先于 {@link #FILTER_PROPERTY}。
	 * 各任务的黄金子集用它在原版上插桩统计后按编号回放。
	 */
	private static final String IDS_PROPERTY = "golden.ids";

	/**
	 * 闸门关闭（{@link GoldenCases#PORT_COMPLETE} 为 false）且不带过滤式时，工厂方法只送出这一个占位用例，
	 * 让测试方法被调用一次并在里面 assume 跳过，于是跳过在测试摘要里计成 1 个 skipped。
	 * 不能把 assume 写在 @MethodSource 方法里：那只会让参数化容器中止，surefire 摘要显示
	 * Tests run: 0、Skipped: 0，等于静默通过。
	 */
	private static final GoldenCases.GoldenCase SKIPPED_CASE = new GoldenCases.GoldenCase(-1, "", null, null, null, null);

	/**
	 * 把 actual 写回 JSON 文本再读成树。NaN / ±Infinity 不能加引号（否则读回来是字符串）；
	 * null 成员必须保留（不能开 NON_NULL 包含策略，否则 {@code {"a": null}} 会被写成 {@code {}}）。
	 */
	private static final ObjectMapper TREE_MAPPER = JsonMapper.builder()
			.enable(JsonReadFeature.ALLOW_NON_NUMERIC_NUMBERS)
			.disable(JsonWriteFeature.WRITE_NAN_AS_STRINGS)
			.build();

	static Stream<GoldenCases.GoldenCase> cases() {
		// 不带过滤式（filter 为 null，不过滤）：移植完成后回放全量；完成前只送出占位用例，由测试方法 assume 跳过。
		// 带过滤式：照常回放选中的子集
		String ids = System.getProperty(IDS_PROPERTY);
		if (ids != null && !ids.isBlank()) {
			// 按编号选择：各任务的子集是在原版上逐条插桩统计出来的，用编号回放比用正则按字符形状圈定可靠
			return GoldenCases.loadByIds(parseIds(ids, IDS_PROPERTY)).stream();
		}
		String filter = System.getProperty(FILTER_PROPERTY);
		if (filter == null && !GoldenCases.PORT_COMPLETE) {
			return Stream.of(SKIPPED_CASE);
		}
		return GoldenCases.load(filter).stream();
	}

	/**
	 * 解析 {@code golden.ids}：逗号分隔的用例编号，允许空白；不是整数时直接报错，不让一个写错的编号悄悄选中零条用例
	 * （选中零条时测试摘要显示 Tests run: 0，看起来和通过一样）。
	 */
	private static int[] parseIds(String ids, String property) {
		return java.util.Arrays.stream(ids.split(",")).map(String::strip).filter(s -> !s.isEmpty()).mapToInt(s -> {
			try {
				return Integer.parseInt(s);
			}
			catch (NumberFormatException e) {
				throw new IllegalArgumentException("-" + property + " must be comma-separated integers, but was: " + ids, e);
			}
		}).toArray();
	}

	// 显示名模式按 MessageFormat 解析，占位符只能写 {0} 这样的参数序号，不能写 {0.i} 取字段（会报
	// "can't parse argument number"）；GoldenCase.toString() 返回 "#<序号>"，所以这里是 "golden {0}"
	@ParameterizedTest(name = "golden {0}")
	@MethodSource("cases")
	void matchesOriginalLibrary(GoldenCases.GoldenCase c) throws Exception {
		if (c == SKIPPED_CASE) {
			// 占位用例只在闸门关闭时出现，所以走到这里一定跳过；任务 5 把 PORT_COMPLETE 改成 true 后恢复全量回放
			Assumptions.assumeTrue(GoldenCases.PORT_COMPLETE,
					"json-repair port not complete yet; pass -Dgolden.filter=<regex> to replay a subset");
			return;
		}
		if (c.error() != null) {
			assertThrows(JsonRepairException.class, () -> repair(c.input()), "expected error: " + c.error());
			return;
		}
		Object actual;
		try {
			actual = repair(c.input());
		}
		catch (JsonRepairException e) {
			fail(describe(c) + " raised JsonRepairException: " + e.getMessage() + " (cause: " + e.getCause() + ")", e);
			return;
		}
		assertJsonTreesEqual(c.output(), actual, c);
	}

	// 按是否跳过快路径，把输入交给 JsonRepair
	private static Object repair(String input) {
		return Boolean.parseBoolean(System.getProperty(SKIP_FAST_PATH_PROPERTY)) ? JsonRepair.loads(input, true)
				: JsonRepair.loads(input);
	}

	// 用 ObjectMapper 把 actual 写成文本再读成树，与 output 的树比较；不等则 fail
	private static void assertJsonTreesEqual(String output, Object actual, GoldenCases.GoldenCase c) throws Exception {
		JsonNode expected = TREE_MAPPER.readTree(output);
		JsonNode actualTree = TREE_MAPPER.readTree(TREE_MAPPER.writeValueAsString(actual));
		String difference = firstDifference(expected, actualTree, "$");
		if (difference != null) {
			fail(describe(c) + ": " + difference + "; actual = " + TREE_MAPPER.writeValueAsString(actual));
		}
	}

	/** 递归比较两棵树，返回第一处差异的描述；完全一致时返回 null。 */
	private static String firstDifference(JsonNode expected, JsonNode actual, String path) {
		if (expected == null || actual == null) {
			return path + ": expected " + expected + " but got " + actual;
		}
		if (expected.equals(actual)) {
			return null;
		}
		if (expected.isNumber() && actual.isNumber()) {
			return sameNumber(expected, actual) ? null : path + ": expected " + expected + " but got " + actual;
		}
		if (expected.isObject() && actual.isObject()) {
			Set<String> names = new LinkedHashSet<>();
			expected.fieldNames().forEachRemaining(names::add);
			actual.fieldNames().forEachRemaining(names::add);
			for (String name : names) {
				String difference = firstDifference(expected.get(name), actual.get(name), path + "." + name);
				if (difference != null) {
					return difference;
				}
			}
			return null;
		}
		if (expected.isArray() && actual.isArray()) {
			for (int i = 0; i < Math.max(expected.size(), actual.size()); i++) {
				String difference = firstDifference(expected.get(i), actual.get(i), path + "[" + i + "]");
				if (difference != null) {
					return difference;
				}
			}
			return null;
		}
		return path + ": expected " + expected + " but got " + actual;
	}

	/**
	 * 数值按值比较（转 BigDecimal 后 compareTo）；NaN 与 NaN、无穷与同号无穷相等。
	 * 另外整数与浮点数的种类必须一致：Python 分 int 与 float，json 文本里整数字面量与
	 * 带小数点 / 指数的字面量不会混用，{@code 1} 对上 {@code 1.0} 说明修复路径的装箱错了。
	 */
	private static boolean sameNumber(JsonNode expected, JsonNode actual) {
		if (expected.isFloatingPointNumber() != actual.isFloatingPointNumber()) {
			return false;
		}
		double expectedValue = expected.doubleValue();
		double actualValue = actual.doubleValue();
		if (Double.isNaN(expectedValue) || Double.isNaN(actualValue)) {
			return Double.isNaN(expectedValue) && Double.isNaN(actualValue);
		}
		if (Double.isInfinite(expectedValue) || Double.isInfinite(actualValue)) {
			return expectedValue == actualValue;
		}
		return expected.decimalValue().compareTo(actual.decimalValue()) == 0;
	}

	// 消息带用例序号、类型签名和 input 的前 120 个字符
	private static String describe(GoldenCases.GoldenCase c) {
		String input = c.input();
		return "golden #" + c.i() + " shape=" + c.shape() + " input=" + (input.length() <= 120 ? input : input.substring(0, 120) + "...");
	}

}
