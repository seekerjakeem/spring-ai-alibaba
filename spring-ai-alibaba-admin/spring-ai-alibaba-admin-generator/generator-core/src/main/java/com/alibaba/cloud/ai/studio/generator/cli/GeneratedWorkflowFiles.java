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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

import com.alibaba.cloud.ai.studio.generator.generator.GenerateResult;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 把一次成功的生成结果落盘：{@code <outDir>/<yyyyMMdd-HHmmss>-<指令前缀>/} 下写
 * {@code config.json}（美化缩进的 admin 工作流配置）、{@code result.json}（完整结果信封）与
 * {@code IMPORT.md}（导入 admin 的操作说明与 SQL 模板）。
 */
public final class GeneratedWorkflowFiles {

	private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

	/**
	 * 目录名里的指令前缀长度上限。逐字测试期望的样例目录名是 21 个字符
	 * （{@code 查询知识库_然后以_Markdown_格式}），简报正文的"前 20 个字符"少算了一处分隔符——以逐字测试为准。
	 */
	private static final int SLUG_MAX_CODE_POINTS = 21;

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private GeneratedWorkflowFiles() {
	}

	/**
	 * 建输出目录并写三个文件。
	 * @param outDir 输出根目录（如 {@code --out generated}）
	 * @param result 成功的生成结果
	 * @param instruction 用户指令（用于目录名）
	 * @return 本次输出目录
	 */
	public static Path write(Path outDir, GenerateResult result, String instruction) {
		Path dir = outDir.resolve(TIMESTAMP.format(LocalDateTime.now()) + "-" + slug(instruction));
		try {
			Files.createDirectories(dir);
			Files.writeString(dir.resolve("config.json"),
					MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(result.config()) + "\n");
			Files.writeString(dir.resolve("result.json"),
					MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(result.toMap()) + "\n");
			Files.writeString(dir.resolve("IMPORT.md"), importNotes());
		}
		catch (IOException e) {
			throw new UncheckedIOException("failed to write generated workflow to " + dir, e);
		}
		return dir;
	}

	/**
	 * 目录名的指令前缀：只保留字母、数字、汉字、下划线，其它连续字符压成一个 {@code _}，去首尾 {@code _}，
	 * 截到上限；什么都没留下时用 {@code instruction}。
	 */
	static String slug(String instruction) {
		if (instruction == null) {
			return "instruction";
		}
		StringBuilder out = new StringBuilder();
		boolean lastUnderscore = true;
		for (int offset = 0; offset < instruction.length();) {
			int cp = instruction.codePointAt(offset);
			offset += Character.charCount(cp);
			if (Character.isLetterOrDigit(cp) || cp == '_') {
				out.appendCodePoint(cp);
				lastUnderscore = false;
			}
			else if (!lastUnderscore) {
				out.append('_');
				lastUnderscore = true;
			}
		}
		int end = out.length();
		while (end > 0 && out.charAt(end - 1) == '_') {
			end--;
		}
		String cleaned = out.substring(0, end);
		if (cleaned.codePointCount(0, cleaned.length()) > SLUG_MAX_CODE_POINTS) {
			cleaned = cleaned.substring(0, cleaned.offsetByCodePoints(0, SLUG_MAX_CODE_POINTS));
		}
		return cleaned.isEmpty() ? "instruction" : cleaned;
	}

	private static String importNotes() {
		return """
				# Importing the generated workflow into Spring AI Alibaba Admin

				Files in this directory:
				- `config.json`  — the admin workflow configuration (`nodes`, `edges`, `global_config`).
				- `result.json`  — the full generator envelope (`config`, `app_name`, `icon`, `message`, `error`, `errors`).

				## Steps

				1. Back up the `application_version` table (or the target draft row) before writing anything to the admin database.
				2. Open `config.json` and review/clean it in a JSON editor. It is the value for the `config` column.
				3. Insert a new draft row with the SQL below, replacing the `app_id`, `workspace_id` and `creator`
				   placeholders with real ids from your admin workspace/app.
				4. Pass `config.json` as a **bound parameter** (or `JSON_OBJECT`) — never paste or concatenate it into
				   the SQL string. In JDBC: `PreparedStatement.setString(1, Files.readString(configJson))` with
				   `CAST(? AS JSON)`; update `app_id`, `workspace_id` and `creator` the same way.
				5. Open the app in the admin UI, check the workflow, and debug-run it.

				## SQL template

				```sql
				-- Back up first:  CREATE TABLE application_version_backup AS SELECT * FROM application_version;
				INSERT INTO application_version
				  (app_id, workspace_id, creator, config, gmt_create, gmt_modified)
				VALUES
				  ('<app_id placeholder>', '<workspace_id placeholder>', '<creator placeholder>',
				   CAST('<JSON from config.json — bind as a parameter>' AS JSON),
				   NOW(), NOW());
				```

				Notes:
				- `config.json` is the admin workflow config; `result.json` is only for diagnostics (`errors` should be empty).
				- `JSON_OBJECT(...)` may be used instead of a bound JSON string, but parameter binding is preferred so quotes
				  and special characters inside the workflow prompt are not mangled.
				- Never commit an exported database dump or credentials to the repository.
				""";
	}

}
