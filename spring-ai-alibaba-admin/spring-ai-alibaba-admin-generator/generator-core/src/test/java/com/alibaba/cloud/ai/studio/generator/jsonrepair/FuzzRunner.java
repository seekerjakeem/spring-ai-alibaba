/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), json_repair/json_repair.py
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;

/**
 * 差分模糊测试的 Java 侧批处理入口（不是测试类，没有 @Test 方法）。
 *
 * <p>
 * 读取输入文件，对每条输入调用 {@link JsonRepair#loads(String, boolean)}，把结果逐行写进输出文件；
 * Python 脚本 {@code tools/fuzz_json_repair.py} 负责生成输入、调用原版并比较两侧的输出。
 *
 * <p>
 * 输入文件每行是一条 {@code json.dumps(input, ensure_ascii=True)}（纯 ASCII 的 JSON 字符串），
 * 逐行用 Jackson 读回成 {@link String}，这样换行、引号、非 ASCII 字符都能安全传输。空行跳过。
 *
 * <p>
 * 输出文件与输入逐行对应（跳过的空行不占行），每行是一条制表符分隔的结果：
 * <ul>
 * <li>成功：{@code V<TAB>shape<TAB>json}</li>
 * <li>抛出的异常的原因链里含有 {@link UnsupportedOperationException}（用到了还没有移植的解析器）：
 * {@code E<TAB>UnsupportedOperationException}</li>
 * <li>抛出其它异常：{@code E<TAB>最外层异常的简单类名}</li>
 * </ul>
 * {@code shape} 是结果的类型签名，规则与黄金语料的 {@code shape} 字段相同（见 {@link #shape(Object)}）；
 * {@code json} 是结果的 JSON 文本，用与 {@code JsonRepairGoldenTest} 的 {@code TREE_MAPPER} 相同的配置写出。
 *
 * <p>
 * 运行方式（不要用 Maven 的 exec 插件：模块的 pom 没有声明它）。先编译模块（在
 * {@code spring-ai-alibaba-admin/} 目录下）：
 *
 * <pre>
 * mvn -o -pl :spring-ai-alibaba-admin-generator-core test-compile
 * </pre>
 *
 * 然后直接用 {@code java} 运行。类路径由模块的 {@code target/classes}、{@code target/test-classes}
 * 和 Jackson 的三个 jar 组成，jar 取自本机 Maven 仓库 {@code ~/.m2/repository/com/fasterxml/jackson/core/}
 * 下的 2.17.3 版本（模块使用的版本）：
 *
 * <pre>
 * java -cp "&lt;模块目录&gt;/target/classes:&lt;模块目录&gt;/target/test-classes:\
 * $HOME/.m2/repository/com/fasterxml/jackson/core/jackson-databind/2.17.3/jackson-databind-2.17.3.jar:\
 * $HOME/.m2/repository/com/fasterxml/jackson/core/jackson-core/2.17.3/jackson-core-2.17.3.jar:\
 * $HOME/.m2/repository/com/fasterxml/jackson/core/jackson-annotations/2.17.3/jackson-annotations-2.17.3.jar" \
 * com.alibaba.cloud.ai.studio.generator.jsonrepair.FuzzRunner &lt;输入文件&gt; &lt;输出文件&gt;
 * </pre>
 */
public final class FuzzRunner {

	/** 成功结果的标记。 */
	private static final String OK = "V";

	/** 抛出异常的结果的标记。 */
	private static final String ERROR = "E";

	/** 读取输入文件每行的 mapper：默认配置即可，一行就是一个 JSON 字符串字面量。 */
	private static final ObjectMapper LINE_MAPPER = new ObjectMapper();

	/**
	 * 写出结果的 mapper，配置与 {@code JsonRepairGoldenTest} 里的 {@code TREE_MAPPER} 相同：
	 * 允许非数值的数字（{@code NaN}、{@code Infinity}），并且把它们写成不带引号的形式。
	 */
	private static final ObjectMapper TREE_MAPPER = JsonMapper.builder()
		.enable(JsonReadFeature.ALLOW_NON_NUMERIC_NUMBERS)
		.disable(JsonWriteFeature.WRITE_NAN_AS_STRINGS)
		// 非 ASCII 字符一律写成"反斜杠加 u 加四位十六进制"的转义：结果里可能出现孤立的代理项（输入把一对代理项写成两个转义时，
		// 原版得到两个独立的码点），直接按 UTF-8 写文件会因无法编码而失败。Python 一侧读回转义后得到相同的字符
		.enable(JsonWriteFeature.ESCAPE_NON_ASCII)
		.build();

	private FuzzRunner() {
	}

	/** 参数：{@code args[0]} 输入文件，{@code args[1]} 输出文件 */
	public static void main(String[] args) throws Exception {
		if (args.length != 2) {
			System.err.println("usage: FuzzRunner <input file> <output file>");
			System.exit(2);
		}
		Path input = Path.of(args[0]);
		Path output = Path.of(args[1]);
		List<String> lines = new ArrayList<>();
		for (String line : Files.readAllLines(input, StandardCharsets.UTF_8)) {
			if (line.isBlank()) {
				continue;
			}
			lines.add(run(decode(line)));
		}
		Files.write(output, lines, StandardCharsets.UTF_8);
	}

	/** 把输入文件的一行（{@code json.dumps} 出来的 JSON 字符串字面量）读回成 {@link String}。 */
	private static String decode(String line) throws JsonProcessingException {
		return LINE_MAPPER.readValue(line, String.class);
	}

	/** 对一条输入调用 {@link JsonRepair#loads(String, boolean)}，返回一行结果。 */
	private static String run(String input) {
		try {
			Object value = JsonRepair.loads(input, true);
			return OK + "\t" + shape(value) + "\t" + TREE_MAPPER.writeValueAsString(value);
		}
		catch (Throwable e) { // 一个输入的异常不影响后面的输入；StackOverflowError 等错误也要记下来
			if (hasUnsupportedOperationCause(e)) {
				return ERROR + "\t" + UnsupportedOperationException.class.getSimpleName();
			}
			return ERROR + "\t" + e.getClass().getSimpleName();
		}
	}

	/**
	 * 沿异常的原因链（{@link Throwable#getCause()}）逐个检查，是否有 {@link UnsupportedOperationException}。
	 *
	 * <p>
	 * {@link JsonRepair#loads} 会把解析过程中抛出的异常包装成 {@link JsonRepairException}，真正的原因在
	 * {@code getCause()} 里：输入需要还没有移植的解析器时，最外层是 {@code JsonRepairException}，
	 * 它的原因才是 {@code UnsupportedOperationException}。所以不能只看最外层的类型。
	 * 循环而不是递归，并带上步数上限，防止原因链意外成环时死循环。
	 */
	private static boolean hasUnsupportedOperationCause(Throwable e) {
		Throwable current = e;
		for (int depth = 0; current != null && depth < 100; depth++) {
			if (current instanceof UnsupportedOperationException) {
				return true;
			}
			current = current.getCause();
		}
		return false;
	}

	/**
	 * 结果的类型签名，规则与黄金语料的 {@code shape} 字段完全相同：
	 * {@code null} → {@code null}；{@code Boolean} → {@code bool}；整数 → {@code int}；浮点 → {@code float}；
	 * 字符串 → {@code str}；字典 → {@code dict{键签名:值签名,...}}（按键的迭代顺序）；列表 → {@code list[元素签名,...]}。
	 * 类型用 {@link PyObj#pyType(Object)} 判断：{@code Integer}、{@code Long}、{@code BigInteger} 都是 {@code int}，
	 * {@code Double} 是 {@code float}。
	 */
	static String shape(Object value) {
		if (value instanceof Map<?, ?> map) {
			StringBuilder sb = new StringBuilder("dict{");
			boolean first = true;
			for (Map.Entry<?, ?> entry : map.entrySet()) {
				if (!first) {
					sb.append(',');
				}
				first = false;
				sb.append(shape(entry.getKey())).append(':').append(shape(entry.getValue()));
			}
			return sb.append('}').toString();
		}
		if (value instanceof List<?> list) {
			StringBuilder sb = new StringBuilder("list[");
			boolean first = true;
			for (Object item : list) {
				if (!first) {
					sb.append(',');
				}
				first = false;
				sb.append(shape(item));
			}
			return sb.append(']').toString();
		}
		if (value == null) {
			// 与黄金语料的 shape 和 Python 一侧一致：空值记作 "null"（PyObj.pyType 把它叫 "none"，那是 Python 的 NoneType）
			return "null";
		}
		return PyObj.pyType(value);
	}

}
