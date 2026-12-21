package com.alibaba.cloud.ai.studio.generator.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// 命令行校验工具：退出码与输出格式
class ValidateConfigCliTest {

	// 一份能通过引擎校验的最小配置（Start → End），已实测
	private static final String PASSING = "{\"nodes\": ["
			+ "{\"id\": \"Start_abcd\", \"type\": \"Start\", \"config\": {\"node_param\": {}}},"
			+ "{\"id\": \"End_abcd\", \"type\": \"End\", \"config\": {\"node_param\": {\"output_type\": \"text\", \"text_template\": \"done\"}}}"
			+ "], \"edges\": [{\"id\": \"Start_abcd-End_abcd\", \"source\": \"Start_abcd\", \"source_handle\": \"Start_abcd\", \"target\": \"End_abcd\", \"target_handle\": \"End_abcd\"}], \"global_config\": {}}";

	// End 节点没有输出：引擎校验会拒绝，错误信息含 "[output] is empty"，已实测
	private static final String FAILING = "{\"nodes\": ["
			+ "{\"id\": \"Start_abcd\", \"type\": \"Start\", \"config\": {\"node_param\": {}}},"
			+ "{\"id\": \"End_abcd\", \"type\": \"End\", \"config\": {\"node_param\": {\"output_type\": \"text\"}}}"
			+ "], \"edges\": [{\"id\": \"Start_abcd-End_abcd\", \"source\": \"Start_abcd\", \"source_handle\": \"Start_abcd\", \"target\": \"End_abcd\", \"target_handle\": \"End_abcd\"}], \"global_config\": {}}";

	@Test
	void exitCodeIsZeroWhenAllPassAndOneOtherwise(@TempDir Path dir) throws Exception {
		Path pass = Files.writeString(dir.resolve("pass.json"), PASSING);
		Path fail = Files.writeString(dir.resolve("fail.json"), FAILING);
		assertEquals(0, ValidateConfigCli.run(new String[] { pass.toString() }, new PrintStream(new ByteArrayOutputStream())));
		assertEquals(1, ValidateConfigCli.run(new String[] { fail.toString() }, new PrintStream(new ByteArrayOutputStream())));
		assertEquals(1, ValidateConfigCli.run(new String[] { pass.toString(), fail.toString() }, new PrintStream(new ByteArrayOutputStream())));
	}

	@Test
	void outputNamesEachFileAndListsErrors(@TempDir Path dir) throws Exception {
		Path pass = Files.writeString(dir.resolve("pass.json"), PASSING);
		Path fail = Files.writeString(dir.resolve("fail.json"), FAILING);
		ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		int code = ValidateConfigCli.run(new String[] { pass.toString(), fail.toString() }, new PrintStream(buffer, true, StandardCharsets.UTF_8));
		String out = buffer.toString(StandardCharsets.UTF_8);
		assertEquals(1, code);
		assertTrue(out.contains(pass.toString() + ": 通过"), out);
		assertTrue(out.contains(fail.toString() + ": 未通过"), out);
		assertTrue(out.contains("[output] is empty"), out);   // 引擎返回的错误信息
		// 未通过的结果后面，错误行是缩进的
		for (String line : out.split("\n")) {
			if (line.contains("[output] is empty")) {
				assertTrue(line.startsWith("  "), "error lines are indented: " + line);
			}
		}
	}

	@Test
	void noArgumentsPrintsUsageAndReturnsTwo() {
		ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		int code = ValidateConfigCli.run(new String[0], new PrintStream(buffer, true, StandardCharsets.UTF_8));
		assertEquals(2, code);
		assertTrue(buffer.toString(StandardCharsets.UTF_8).contains("用法"), buffer::toString);
	}

	@Test
	void unreadableFileFailsWithoutStoppingLaterFiles(@TempDir Path dir) throws Exception {
		Path missing = dir.resolve("missing.json");
		Path pass = Files.writeString(dir.resolve("pass.json"), PASSING);
		ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		int code = ValidateConfigCli.run(new String[] { missing.toString(), pass.toString() }, new PrintStream(buffer, true, StandardCharsets.UTF_8));
		String out = buffer.toString(StandardCharsets.UTF_8);
		assertEquals(1, code);
		assertTrue(out.contains(missing.toString() + ": 读取失败"), out);
		assertTrue(out.contains(pass.toString() + ": 通过"), out);   // 后面的文件照常处理
		assertFalse(out.contains("Exception"), out);   // 输出里没有异常类名
	}

	@Test
	void blankFileDoesNotPass(@TempDir Path dir) throws Exception {
		Path blank = Files.writeString(dir.resolve("blank.json"), "   ");
		ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		int code = ValidateConfigCli.run(new String[] { blank.toString() }, new PrintStream(buffer, true, StandardCharsets.UTF_8));
		assertEquals(1, code);
		assertTrue(buffer.toString(StandardCharsets.UTF_8).contains(blank.toString() + ": 未通过"));
	}

}
