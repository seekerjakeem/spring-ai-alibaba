package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 验证 {@link FuzzRunner} 的输出格式（不依赖原版，也不需要外部文件）：
 * 成功的结果写成 {@code V<TAB>shape<TAB>json}；用到还没有移植的解析器时，异常的原因链里是
 * {@link UnsupportedOperationException}，写成 {@code E<TAB>UnsupportedOperationException}。
 */
class FuzzRunnerTest {

	/** 把输入写成 JSON 字符串字面量（带引号并转义），与输入文件的格式一致。 */
	private static final ObjectMapper MAPPER = new ObjectMapper();

	@Test
	void writesOneTabSeparatedResultPerInputLine(@TempDir Path dir) throws Exception {
		Path input = dir.resolve("inputs.jsonl");
		Path output = dir.resolve("outputs.tsv");
		Files.write(input,
				List.of(json("[]"), json("[1, 2"), json("{\"a\":")).stream().map(s -> s + "\n").toList(),
				StandardCharsets.UTF_8);

		FuzzRunner.main(new String[] { input.toString(), output.toString() });

		List<String> lines = Files.readAllLines(output, StandardCharsets.UTF_8);
		assertEquals(3, lines.size());
		assertEquals("V\tlist[]\t[]", lines.get(0));
		assertEquals("V\tlist[int,int]\t[1,2]", lines.get(1));
		assertEquals("E\tUnsupportedOperationException", lines.get(2));
	}

	private static String json(String input) throws Exception {
		return MAPPER.writeValueAsString(input);
	}

}
