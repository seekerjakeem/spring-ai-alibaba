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
import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 命令行参数解析结果：自然语言指令、选定的 admin 模型三元组、驱动生成的模型、资源目录与输出目录等。
 *
 * <p>
 * 解析是纯函数、不碰环境变量与文件系统；参数不认识或缺必填项时抛
 * {@link IllegalArgumentException}，文案附带 {@link #usage()} 用法说明。{@code --help} 抛
 * {@link HelpRequested}（由 {@link GenerateWorkflowCli} 捕获后打印用法并返回 0）。
 */
public record CliOptions(String instruction, String idealOutput, String model, String provider, String baseUrl,
		String generatorModel, Path resources, Path out, String replyLanguage, Path apiKeyFile,
		Map<String, Object> extraParams, int maxAttempts) {

	/** 默认的 OpenAI 兼容服务地址（智谱 GLM 开放平台）。 */
	public static final String DEFAULT_BASE_URL = "https://open.bigmodel.cn/api/paas/v4";

	/** 默认输出目录。 */
	public static final String DEFAULT_OUT = "generated";

	/** 默认回复语言。 */
	public static final String DEFAULT_REPLY_LANGUAGE = "zh-CN";

	/** 默认最大尝试次数（与 BuilderLoop 的预算一致）。 */
	public static final int DEFAULT_MAX_ATTEMPTS = 3;

	/** 最大尝试次数的上限（与 BuilderLoop.MAX_GENERATION_ATTEMPTS 一致）。 */
	public static final int MAX_ATTEMPTS_LIMIT = 3;

	private static final ObjectMapper MAPPER = new ObjectMapper();

	/** {@code --help} 被请求：打印用法并以 0 退出，不是错误。 */
	static final class HelpRequested extends IllegalArgumentException {

		HelpRequested() {
			super(usage());
		}

	}

	/**
	 * 解析命令行参数。
	 * @param args 原始参数
	 * @return 解析好的选项
	 * @throws CliOptions.HelpRequested 参数里有 {@code --help}
	 * @throws IllegalArgumentException 缺必填项、参数不认识、参数值非法
	 */
	public static CliOptions parse(String... args) {
		String instruction = null;
		String idealOutput = "";
		String model = null;
		String provider = null;
		String baseUrl = DEFAULT_BASE_URL;
		String generatorModel = null;
		Path resources = null;
		Path out = Path.of(DEFAULT_OUT);
		String replyLanguage = DEFAULT_REPLY_LANGUAGE;
		Path apiKeyFile = null;
		Map<String, Object> extraParams = new LinkedHashMap<>();
		int maxAttempts = DEFAULT_MAX_ATTEMPTS;

		int i = 0;
		while (i < args.length) {
			String flag = args[i];
			switch (flag) {
				case "--help" -> throw new HelpRequested();
				case "--instruction" -> instruction = value(args, i++, flag, true);
				case "--ideal-output" -> idealOutput = value(args, i++, flag, false);
				case "--model" -> model = value(args, i++, flag, false);
				case "--provider" -> provider = value(args, i++, flag, false);
				case "--base-url" -> baseUrl = value(args, i++, flag, false);
				case "--generator-model" -> generatorModel = value(args, i++, flag, false);
				case "--resources" -> resources = Path.of(value(args, i++, flag, false));
				case "--out" -> out = Path.of(value(args, i++, flag, false));
				case "--reply-language" -> replyLanguage = value(args, i++, flag, false);
				case "--api-key-file" -> apiKeyFile = Path.of(value(args, i++, flag, false));
				case "--param" -> {
					String raw = value(args, i++, flag, false);
					putParam(extraParams, raw);
				}
				case "--max-attempts" -> {
					String raw = value(args, i++, flag, false);
					try {
						maxAttempts = Integer.parseInt(raw);
					}
					catch (NumberFormatException e) {
						throw invalid("--max-attempts must be an integer: " + raw);
					}
					if (maxAttempts < 1 || maxAttempts > MAX_ATTEMPTS_LIMIT) {
						throw invalid("--max-attempts must be between 1 and " + MAX_ATTEMPTS_LIMIT + ": " + maxAttempts);
					}
				}
				default -> throw invalid("Unknown option: " + flag);
			}
			i++;
		}
		if (instruction == null || instruction.isBlank()) {
			throw invalid("--instruction is required");
		}
		if (model == null || model.isBlank()) {
			throw invalid("--model is required");
		}
		if (provider == null || provider.isBlank()) {
			throw invalid("--provider is required");
		}
		if (baseUrl == null || baseUrl.isBlank()) {
			throw invalid("--base-url must not be blank");
		}
		if (out == null) {
			throw invalid("--out must not be blank");
		}
		if (replyLanguage == null || replyLanguage.isBlank()) {
			throw invalid("--reply-language must not be blank");
		}
		return new CliOptions(instruction, idealOutput, model, provider, baseUrl, generatorModel, resources, out,
				replyLanguage, apiKeyFile, java.util.Collections.unmodifiableMap(new LinkedHashMap<>(extraParams)),
				maxAttempts);
	}

	/**
	 * 用法说明（{@code --help} 与非法参数的文案）。
	 * @return 多行用法文本
	 */
	public static String usage() {
		return """
				Usage: GenerateWorkflowCli --instruction <text> --model <model-id> --provider <provider-id> [options]

				Generate an admin workflow JSON from a natural-language instruction.

				Required:
				  --instruction <text>        Natural-language workflow instruction
				  --model <model-id>          Selected admin model id (stamped into generated nodes)
				  --provider <provider-id>    Selected admin model provider id

				Options:
				  --base-url <url>            OpenAI-compatible base URL (default: %s)
				  --generator-model <id>      Model driving generation (default: --model value)
				  --ideal-output <text>       Description of the ideal output (default: empty)
				  --resources <path>          Workspace resources JSON (default: no catalogue)
				  --out <dir>                 Output directory (default: %s)
				  --reply-language <bcp47>    Reply language for labels/purposes (default: %s)
				  --api-key-file <path>       File containing the API key
				  --param <key>=<json>        Extra model parameter, repeatable (e.g. temperature=0.3)
				  --max-attempts <1-3>        Maximum generation attempts (default: %d)
				  --help                      Show this help and exit
				""".formatted(DEFAULT_BASE_URL, DEFAULT_OUT, DEFAULT_REPLY_LANGUAGE, DEFAULT_MAX_ATTEMPTS);
	}

	/** 取一个选项值：缺值即非法。 */
	private static String value(String[] args, int index, String flag, boolean allowBlank) {
		if (index + 1 >= args.length) {
			throw invalid("Missing value for " + flag);
		}
		String value = args[index + 1];
		if (!allowBlank && value.isEmpty()) {
			throw invalid("Missing value for " + flag);
		}
		return value;
	}

	/** 解析 {@code --param key=json}：值按 JSON 解析（数字、布尔、对象、数组、字符串）。 */
	private static void putParam(Map<String, Object> params, String raw) {
		int eq = raw.indexOf('=');
		if (eq <= 0) {
			throw invalid("--param must be key=value: " + raw);
		}
		String key = raw.substring(0, eq).strip();
		String json = raw.substring(eq + 1).strip();
		if (key.isEmpty()) {
			throw invalid("--param must be key=value: " + raw);
		}
		try {
			params.put(key, MAPPER.readValue(json, Object.class));
		}
		catch (Exception e) {
			throw invalid("--param " + key + " value is not valid JSON: " + json);
		}
	}

	private static IllegalArgumentException invalid(String message) {
		return new IllegalArgumentException(message + "\n\n" + usage());
	}

}
