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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ApiKeyResolverTest {

	@Test
	void precedenceIsEnvThenClaudeCodeSettingsThenFile(@TempDir Path dir) throws Exception {
		Path settings = dir.resolve("settings.json");
		Files.writeString(settings, "{\"env\":{\"ANTHROPIC_AUTH_TOKEN\":\"from-settings\"}}");
		Path file = dir.resolve("key");
		Files.writeString(file, " from-file\n");
		assertEquals("from-env", ApiKeyResolver.resolve(settings, file,
				name -> "SAAGEN_LLM_API_KEY".equals(name) ? "from-env" : null));
		assertEquals("from-settings", ApiKeyResolver.resolve(settings, file, name -> null));
		assertEquals("from-file", ApiKeyResolver.resolve(dir.resolve("missing.json"), file, name -> null));
		assertThrows(IllegalStateException.class,
				() -> ApiKeyResolver.resolve(dir.resolve("missing.json"), null, name -> null));
		assertFalse(ApiKeyResolver.resolve(settings, file, name -> null).isBlank());
	}

	/** 坏掉的 settings JSON、空白的环境变量都跳过该来源；密钥文件的空白被去掉。 */
	@Test
	void malformedSettingsAndBlankEnvFallThrough(@TempDir Path dir) throws Exception {
		Path badSettings = dir.resolve("bad.json");
		Files.writeString(badSettings, "{not json");
		Path file = dir.resolve("key");
		Files.writeString(file, "  secret-from-file  \n");
		// env 返回空白 → 跳过 → settings 坏 JSON → 跳过 → 用文件（trim）
		assertEquals("secret-from-file", ApiKeyResolver.resolve(badSettings, file, name -> "   "));
		// settings 的 token 是空白串 → 跳过 → 用文件
		Path blankSettings = dir.resolve("blank.json");
		Files.writeString(blankSettings, "{\"env\":{\"ANTHROPIC_AUTH_TOKEN\":\"   \"}}");
		assertEquals("secret-from-file", ApiKeyResolver.resolve(blankSettings, file, name -> null));
	}

}
