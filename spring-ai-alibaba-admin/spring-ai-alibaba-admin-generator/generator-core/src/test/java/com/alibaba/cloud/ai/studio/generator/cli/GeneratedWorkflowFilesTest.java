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
		assertTrue(Files.readString(out.resolve("config.json")).contains("\"nodes\""));
		assertTrue(Files.readString(out.resolve("result.json")).contains("\"errors\""));
		String notes = Files.readString(out.resolve("IMPORT.md"));
		assertTrue(notes.contains("INSERT INTO application_version"));
		assertTrue(notes.contains("config.json"));
		assertTrue(out.getFileName().toString().matches("\\d{8}-\\d{6}-查询知识库_然后以_Markdown_格式"));
	}

}
