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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 解析模型 API 密钥：环境变量 → Claude Code 的 settings.json → {@code --api-key-file}。
 *
 * <p>
 * 顺序：{@code SAAGEN_LLM_API_KEY}（非空白才算）→ settings 的 {@code env.ANTHROPIC_AUTH_TOKEN}（非空白才算）→
 * 文件内容去首尾空白（非空白才算）。都没有时抛 {@link IllegalStateException}。
 *
 * <p>
 * 保密：本类不记录、不打印任何密钥；异常文案固定为三选一的提示，不含密钥内容。
 */
public final class ApiKeyResolver {

	/** 环境变量名。 */
	public static final String ENV_VAR = "SAAGEN_LLM_API_KEY";

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private ApiKeyResolver() {
	}

	/**
	 * 解析密钥。
	 * @param settingsJson Claude Code 的 settings.json 路径；{@code null} 时用 {@code ~/.claude/settings.json}
	 * @param apiKeyFile 密钥文件路径；{@code null} 表示不尝试
	 * @param env 环境变量查取函数（测试注入用）
	 * @return 非空白的密钥文本
	 * @throws IllegalStateException 三个来源都没有可用密钥
	 */
	public static String resolve(Path settingsJson, Path apiKeyFile, Function<String, String> env) {
		if (env != null) {
			String fromEnv = env.apply(ENV_VAR);
			if (fromEnv != null && !fromEnv.isBlank()) {
				return fromEnv.strip();
			}
		}
		Path settings = settingsJson != null ? settingsJson
				: Path.of(System.getProperty("user.home"), ".claude", "settings.json");
		String fromSettings = tokenFromSettings(settings);
		if (fromSettings != null) {
			return fromSettings;
		}
		if (apiKeyFile != null) {
			try {
				String content = Files.readString(apiKeyFile).strip();
				if (!content.isBlank()) {
					return content;
				}
			}
			catch (IOException ignored) {
				// 文件不存在或不可读：跳过该来源，最终按三选一提示报错
			}
		}
		throw new IllegalStateException(
				"No API key: set SAAGEN_LLM_API_KEY, or log in with Claude Code, or pass --api-key-file");
	}

	/** 读 settings.json 的 {@code env.ANTHROPIC_AUTH_TOKEN}；文件缺失或不是合法 JSON 返回 null。 */
	private static String tokenFromSettings(Path settings) {
		try {
			if (!Files.isRegularFile(settings)) {
				return null;
			}
			JsonNode root = MAPPER.readTree(Files.readString(settings));
			JsonNode token = root.path("env").path("ANTHROPIC_AUTH_TOKEN");
			if (token.isTextual() && !token.asText().isBlank()) {
				return token.asText().strip();
			}
		}
		catch (Exception ignored) {
			// 不是合法 JSON 或读不了：跳过该来源，不抛
		}
		return null;
	}

}
