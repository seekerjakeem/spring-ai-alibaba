package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;

/**
 * 黄金语料：原版 json-repair 0.60.1 对每条输入的实际输出（类路径 {@code /jsonrepair/golden.json}，
 * 由 {@code tools/gen_json_repair_golden.py} 生成）。
 */
final class GoldenCases {

	/**
	 * 移植是否完成。任务 1–4 里为 false：未移植的解析器必然让大部分用例失败，所以不带过滤式时
	 * {@code JsonRepairGoldenTest} 整体跳过回放（在测试摘要里显示为 skipped），默认构建保持绿色；
	 * 任务 5 移植完成后改为 true，默认构建回放全部 2023 条（其中末尾 45 条是含非 BMP 字符的用例）。
	 */
	public static final boolean PORT_COMPLETE = false;

	private static final ObjectMapper MAPPER = JsonMapper.builder().build();

	/**
	 * 一条黄金用例：{@code output} 与 {@code error} 二者其一；{@code shape} 是结果的类型签名
	 * （{@code int} / {@code float} / {@code str} / ...），只用于报告。
	 */
	record GoldenCase(int i, String input, String error, String output, String outputError, String shape) {

		// 参数化测试的显示名用 "golden {0}"：JUnit 5.11 的占位符按 MessageFormat 解析，只能写参数序号，
		// 不能写 {0.i} 取字段，所以靠这个紧凑的 toString 把用例显示成 "#<序号>"
		@Override
		public String toString() {
			return "#" + i;
		}

	}

	private GoldenCases() {
	}

	/**
	 * 按编号选择用例，按 {@code i} 升序返回；语料里不存在的编号被忽略。
	 *
	 * <p>
	 * 各任务用它来确定自己的黄金子集：子集里的用例是"原版对它们只走到已经移植的解析器"的那些。
	 * 这个集合是在原版上逐条插桩统计出来的（记录每个解析器的入口），不是按输入的字符形状用正则猜的：
	 * 字符形状相同的输入可能走到不同的解析器，按字符筛选既会放进不该进的，也会漏掉该进的。
	 * @param ids 要选中的用例编号
	 * @return 选中的用例，按编号升序
	 */
	static List<GoldenCase> loadByIds(int[] ids) {
		Set<Integer> wanted = new HashSet<>();
		for (int id : ids) {
			wanted.add(id);
		}
		return load(null).stream().filter(c -> wanted.contains(c.i())).toList();
	}

	/**
	 * 读取全部用例，按 {@code i} 升序；{@code filterRegex} 非 null 时只保留 {@code input} 被它整体匹配
	 * （{@link Matcher#matches()}）的记录，传 null 表示不过滤。
	 * 整体匹配而不是查找：各任务的过滤式都带 {@code ^…$} 锚点，{@code find()} 还会把输入末尾的换行当成匹配边界。
	 * 不过滤时不要改用 {@code ".*"}：整体匹配下 {@code .} 不匹配换行，会漏掉 163 条含换行的输入。
	 * {@code outputError} 非空（原版结果无法序列化）的记录丢弃——当前语料里没有。
	 */
	static List<GoldenCase> load(String filterRegex) {
		Pattern filter = filterRegex == null ? null : Pattern.compile(filterRegex);
		List<GoldenCase> cases = new ArrayList<>();
		try (InputStream in = GoldenCases.class.getResourceAsStream("/jsonrepair/golden.json")) {
			if (in == null) {
				throw new IllegalStateException("golden corpus not found on the classpath: /jsonrepair/golden.json");
			}
			for (JsonNode node : MAPPER.readTree(in)) {
				GoldenCase c = new GoldenCase(node.get("i").asInt(), node.get("input").asText(), text(node, "error"), text(node, "output"),
						text(node, "output_error"), text(node, "shape"));
				if (c.outputError() != null) {
					continue;
				}
				if (filter == null || filter.matcher(c.input()).matches()) {
					cases.add(c);
				}
			}
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		cases.sort(Comparator.comparingInt(GoldenCase::i));
		return cases;
	}

	private static String text(JsonNode node, String field) {
		JsonNode value = node.get(field);
		return value == null || value.isNull() ? null : value.asText();
	}

}
