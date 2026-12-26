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

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

import com.alibaba.cloud.ai.studio.generator.admin.AdminEngine;
import com.alibaba.cloud.ai.studio.generator.admin.AdminPromptTemplates;
import com.alibaba.cloud.ai.studio.generator.generator.BoundaryGuard;
import com.alibaba.cloud.ai.studio.generator.generator.GenerateError;
import com.alibaba.cloud.ai.studio.generator.generator.GenerationRequest;
import com.alibaba.cloud.ai.studio.generator.generator.ModelSelection;
import com.alibaba.cloud.ai.studio.generator.generator.builder.BuilderLoop;
import com.alibaba.cloud.ai.studio.generator.generator.builder.WorkspaceResources;
import com.alibaba.cloud.ai.studio.generator.generator.prompts.PromptTemplates;
import com.alibaba.cloud.ai.studio.generator.llm.LlmClient;
import com.alibaba.cloud.ai.studio.generator.llm.OpenAiCompatClient;

/**
 * 命令行入口：自然语言指令 + 选定模型 → admin 工作流 JSON 文件。
 *
 * <p>
 * 执行路径：解析参数 → 解析密钥（{@link ApiKeyResolver}）→ 建 OpenAI 兼容客户端并用
 * {@link TimingLlmClient} 包一层 → 读资源目录（{@link WorkspaceResources}）→ 组装
 * {@link GenerationRequest} → {@link BuilderLoop} 重试 → 成功写文件退出 0，失败退出 1。
 *
 * <p>
 * 三个入口：生产用的 {@link #run(String[], PrintStream, PrintStream)}（真实环境变量与 HTTP 客户端）、
 * 全接缝的 {@link #run(CliOptions, PrintStream, PrintStream, Function, BiFunction, Supplier)}、以及测试简写
 * {@link #run(CliOptions, LlmClient, PromptTemplates, PrintStream)}（不解析密钥、不联网）。
 * <b>任何输出、日志、文件里都不出现密钥与模型响应原文。</b>
 */
public final class GenerateWorkflowCli {

	/** 节点构建器并发上限（与测试夹具的缺省一致）。 */
	private static final int NODE_BUILDER_MAX_WORKERS = 4;

	private GenerateWorkflowCli() {
	}

	/**
	 * 进程入口。
	 * @param args 命令行参数
	 */
	public static void main(String[] args) {
		int code = run(args, System.out, System.err);
		if (code != 0) {
			System.exit(code);
		}
	}

	/**
	 * 生产入口：读真实环境变量，按 {@code --api-key-file} 可选解析密钥，用 {@link OpenAiCompatClient} 访问模型。
	 * @param args 命令行参数
	 * @param out 标准输出
	 * @param err 标准错误
	 * @return 退出码（0 成功；1 失败）
	 */
	public static int run(String[] args, PrintStream out, PrintStream err) {
		CliOptions options;
		try {
			options = CliOptions.parse(args);
		}
		catch (CliOptions.HelpRequested help) {
			out.print(CliOptions.usage());
			return 0;
		}
		catch (IllegalArgumentException e) {
			err.println(e.getMessage());
			return 1;
		}
		try {
			return run(options, out, err, System::getenv,
					(key, modelName) -> new OpenAiCompatClient(options.baseUrl(), key, modelName),
					AdminPromptTemplates::new);
		}
		catch (IllegalStateException | IllegalArgumentException e) {
			err.println(e.getMessage());
			return 1;
		}
	}

	/**
	 * 全接缝入口的参数数组版本（测试里直接传原始命令行）：先按 {@link CliOptions#parse} 解析，其余同
	 * {@link #run(CliOptions, PrintStream, PrintStream, Function, BiFunction, Supplier)}。
	 * @param args 命令行参数
	 * @param out 标准输出
	 * @param err 标准错误
	 * @param env 环境变量查取函数
	 * @param clientFactory 收到（密钥、驱动生成的模型名）返回 {@link LlmClient}
	 * @param templates 提示词模板供应器
	 * @return 退出码（0 成功；1 失败）
	 */
	public static int run(String[] args, PrintStream out, PrintStream err, Function<String, String> env,
			BiFunction<String, String, LlmClient> clientFactory, Supplier<PromptTemplates> templates) {
		CliOptions options;
		try {
			options = CliOptions.parse(args);
		}
		catch (CliOptions.HelpRequested help) {
			out.print(CliOptions.usage());
			return 0;
		}
		catch (IllegalArgumentException e) {
			err.println(e.getMessage());
			return 1;
		}
		try {
			return run(options, out, err, env, clientFactory, templates);
		}
		catch (IllegalStateException | IllegalArgumentException e) {
			err.println(e.getMessage());
			return 1;
		}
	}

	/**
	 * 全接缝入口：环境变量、模型客户端构造、提示词模板都可注入。
	 * @param options 解析好的参数
	 * @param out 标准输出
	 * @param err 标准错误
	 * @param env 环境变量查取函数（解析密钥用）
	 * @param clientFactory 收到（解析出的密钥、驱动生成的模型名）返回 {@link LlmClient}；外面再包计时日志
	 * @param templates 提示词模板供应器
	 * @return 退出码（0 成功；1 失败）
	 */
	public static int run(CliOptions options, PrintStream out, PrintStream err, Function<String, String> env,
			BiFunction<String, String, LlmClient> clientFactory, Supplier<PromptTemplates> templates) {
		String apiKey = ApiKeyResolver.resolve(null, options.apiKeyFile(), env);
		String generatorModel = options.generatorModel() != null && !options.generatorModel().isBlank()
				? options.generatorModel() : options.model();
		LlmClient model = new TimingLlmClient(clientFactory.apply(apiKey, generatorModel));
		WorkspaceResources resources = loadResources(options);
		return execute(options, model, templates.get(), resources, out, err);
	}

	/**
	 * 测试简写：直接给模型客户端与模板，不解析密钥、不联网。
	 * @param options 参数
	 * @param model 模型客户端
	 * @param templates 提示词模板
	 * @param out 输出流
	 * @return 退出码（0 成功；1 失败）
	 */
	public static int run(CliOptions options, LlmClient model, PromptTemplates templates, PrintStream out) {
		WorkspaceResources resources = loadResources(options);
		return execute(options, model, templates, resources, out, System.err);
	}

	private static WorkspaceResources loadResources(CliOptions options) {
		return options.resources() == null ? WorkspaceResources.empty() : WorkspaceResources.load(options.resources());
	}

	private static int execute(CliOptions options, LlmClient model, PromptTemplates templates,
			WorkspaceResources resources, PrintStream out, PrintStream err) {
		String idealOutput = options.idealOutput() == null ? "" : options.idealOutput();
		// 边界守卫：空指令/超长指令不重试——给空白指令拼纠正指令会让重试绕过守卫（planner 会被调用）
		Optional<GenerateError> violation = BoundaryGuard.check(options.instruction(), idealOutput);
		if (violation.isPresent()) {
			GenerateError error = violation.get();
			out.println(error.code() + ": " + error.detail());
			err.println("Generation failed: " + error.detail());
			return 1;
		}
		boolean hasCatalogue = resources.hasCatalogue();
		ModelSelection selected = new ModelSelection(options.provider(), options.model(), "chat");
		GenerationRequest request = new GenerationRequest(options.instruction(), idealOutput, model,
				options.extraParams(), null, selected,
				new AdminEngine(selected), templates, hasCatalogue ? resources.knowledgeBases() : null,
				hasCatalogue ? resources.tools() : null, options.replyLanguage(), NODE_BUILDER_MAX_WORKERS, null, null);
		int budget = Math.min(BuilderLoop.MAX_GENERATION_ATTEMPTS, options.maxAttempts());
		BuilderLoop.BuilderLoopResult loop = BuilderLoop.run(request, budget);

		for (BuilderLoop.Attempt attempt : loop.attempts()) {
			out.println("Attempt " + attempt.number() + "/" + budget);
			List<GenerateError> errors = attempt.errors();
			if (!errors.isEmpty()) {
				for (GenerateError error : errors) {
					out.println("  " + error.code() + ": " + error.detail()
							+ (error.nodeId() == null ? "" : " (node '" + error.nodeId() + "')"));
				}
			}
			else {
				String topLevelError = attempt.result().error();
				out.println("  " + (topLevelError == null || topLevelError.isBlank() ? "no structured errors"
						: "error: " + topLevelError));
			}
		}

		if (!loop.succeeded()) {
			err.println("Generation failed after " + loop.attempts().size() + " attempt(s).");
			String error = loop.result().error();
			if (error != null && !error.isBlank()) {
				err.println(error);
			}
			return 1;
		}

		printPlanNodes(loop.result().config(), out);
		Path dir;
		try {
			dir = GeneratedWorkflowFiles.write(options.out(), loop.result(), options.instruction());
		}
		catch (RuntimeException e) {
			err.println("Failed to write generated files: " + e.getMessage());
			return 1;
		}
		out.println("Generated workflow directory: " + dir);
		out.println("  config: " + dir.resolve("config.json"));
		out.println("  result: " + dir.resolve("result.json"));
		out.println("  import notes: " + dir.resolve("IMPORT.md"));
		return 0;
	}

	/** 打印最终图里的节点清单（id 与 type）；不打印节点配置正文。 */
	private static void printPlanNodes(Map<String, Object> config, PrintStream out) {
		Object nodes = config == null ? null : config.get("nodes");
		if (!(nodes instanceof List<?> list)) {
			return;
		}
		out.println("Plan nodes (" + list.size() + "):");
		for (Object node : list) {
			if (node instanceof Map<?, ?> map) {
				out.println("  - " + map.get("id") + " [" + map.get("type") + "]");
			}
		}
	}

}
