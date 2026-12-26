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

import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CliOptionsTest {

	@Test
	void parsesEveryOption() {
		CliOptions o = CliOptions.parse("--instruction", "查询知识库，然后以 Markdown 格式输出答案", "--model", "GLM-5.3-Flash",
				"--provider", "9ec8c04a", "--base-url", "https://example.invalid/v1", "--generator-model", "GLM-5.4",
				"--ideal-output", "一段 Markdown", "--resources", "docs/workspace-resources.json", "--out",
				"target/generated-test", "--reply-language", "en", "--api-key-file", "/tmp/k", "--param",
				"temperature=0.3", "--param", "thinking={\"type\":\"disabled\"}", "--max-attempts", "2");
		assertEquals("查询知识库，然后以 Markdown 格式输出答案", o.instruction());
		assertEquals("GLM-5.4", o.generatorModel());
		assertEquals(Path.of("docs/workspace-resources.json"), o.resources());
		assertEquals("en", o.replyLanguage());
		assertEquals(0.3, o.extraParams().get("temperature"));
		assertEquals(Map.of("type", "disabled"), o.extraParams().get("thinking"));
		assertEquals(2, o.maxAttempts());
	}

	@Test
	void defaultsAndValidation() {
		CliOptions o = CliOptions.parse("--instruction", "x", "--model", "m", "--provider", "p");
		assertEquals("https://open.bigmodel.cn/api/paas/v4", o.baseUrl());
		assertEquals(Path.of("generated"), o.out());
		assertEquals("zh-CN", o.replyLanguage());
		assertEquals(3, o.maxAttempts());
		assertThrows(IllegalArgumentException.class, () -> CliOptions.parse("--instruction", "x"), "--model is required");
		assertThrows(IllegalArgumentException.class,
				() -> CliOptions.parse("--instruction", "x", "--model", "m", "--provider", "p", "--max-attempts", "4"));
		assertThrows(IllegalArgumentException.class,
				() -> CliOptions.parse("--instruction", "x", "--model", "m", "--provider", "p", "--bogus"));
	}

}
