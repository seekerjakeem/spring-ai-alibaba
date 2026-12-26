/*
 * Copyright 2025-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.alibaba.cloud.ai.studio.generator.cli;

import java.nio.file.Files;
import java.nio.file.Path;

import com.alibaba.cloud.ai.studio.generator.generator.GenerateResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertTrue;

class GeneratedWorkflowFilesTest {

	@Test
	void writesConfigResultAndImportNotes(@TempDir Path dir) throws Exception {
		Path out = GeneratedWorkflowFiles.write(dir, GenerateResult.empty(), "查询知识库，然后以 Markdown 格式输出答案");
		String config = Files.readString(out.resolve("config.json"));
		String result = Files.readString(out.resolve("result.json"));
		assertTrue(config.contains("\"nodes\""));
		// 美化缩进（多行 + 缩进），不是压缩成一行（审查 M2：去掉美化缩进的变异存活）
		assertTrue(config.split("\n").length > 3, config);
		assertTrue(config.contains("\n  "), config);
		assertTrue(result.contains("\"errors\""));
		// result.json 也是美化缩进（复审 Low：只钉了 config.json 的缩进，result.json 去美化的变异存活）
		assertTrue(result.split("\n").length > 3, result);
		assertTrue(result.contains("\n  "), result);
		// result.json 键序：config → app_name → icon → message → error → errors
		assertTrue(result.indexOf("\"config\"") < result.indexOf("\"app_name\"")
				&& result.indexOf("\"app_name\"") < result.indexOf("\"icon\"")
				&& result.indexOf("\"icon\"") < result.indexOf("\"message\"")
				&& result.indexOf("\"message\"") < result.indexOf("\"error\"")
				&& result.indexOf("\"error\"") < result.indexOf("\"errors\""), result);
		String notes = Files.readString(out.resolve("IMPORT.md"));
		assertTrue(notes.contains("INSERT INTO application_version"));
		assertTrue(notes.contains("config.json"));
		// 占位符与备份提醒（导入稿不能声称可直接执行）
		assertTrue(notes.contains("app_id") && notes.contains("workspace_id") && notes.contains("creator"), notes);
		assertTrue(notes.contains("Back up") || notes.contains("back up"), notes);
		assertTrue(out.getFileName().toString().matches("\\d{8}-\\d{6}-查询知识库_然后以_Markdown_格式"));
	}

	/** 什么都没留下（全标点）时目录名用 {@code instruction}；超长指令按 21 码点截断。 */
	@Test
	void slugFallbacksAndCap(@TempDir Path dir) throws Exception {
		Path blank = GeneratedWorkflowFiles.write(dir, GenerateResult.empty(), "，。！");
		assertTrue(blank.getFileName().toString().matches("\\d{8}-\\d{6}-instruction"),
				blank.getFileName().toString());
		Path longName = GeneratedWorkflowFiles.write(dir, GenerateResult.empty(), "字".repeat(50));
		assertTrue(longName.getFileName().toString().matches("\\d{8}-\\d{6}-" + "字".repeat(21)),
				longName.getFileName().toString());
	}

}
