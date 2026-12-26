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

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.alibaba.cloud.ai.studio.generator.admin.AdminPromptTemplates;
import com.alibaba.cloud.ai.studio.generator.llm.OpenAiCompatClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 实况冒烟（可选运行）：用真实 OpenAI 兼容端点跑 Dify 推荐的两条指令，各 3 次，断言 6 次全成。
 *
 * <p>
 * 只在 {@code SAAGEN_LIVE=1} 时运行；默认构建下整类跳过、不发任何网络请求。走 CLI 的全接缝 6 参重载
 * （与生产入口同一路径）：密钥由 {@code ApiKeyResolver} 解析，模型客户端为真实的
 * {@link OpenAiCompatClient}。选定模型（{@code --model}/{@code --provider}）保持计划值，写进节点的
 * {@code model_config}；驱动生成的端点与模型可用环境变量覆盖（{@code SAAGEN_LIVE_BASE_URL}、
 * {@code SAAGEN_LIVE_GENERATOR_MODEL}），不设则用计划默认值。
 *
 * <p>
 * 输出写到 {@code target/live-smoke/}（{@code target/} 已被 git 忽略），失败输出留在那里供排查。每次的
 * 尝试次数从 CLI stdout 的 {@code Attempt N/3} 行数得到（{@code result.json} 不记录尝试次数）；节点数从
 * {@code result.json} 的 {@code config.nodes} 得到。
 */
@EnabledIfEnvironmentVariable(named = "SAAGEN_LIVE", matches = "1")
class LiveSmokeTest {

	static final List<String> DIFY_RECOMMENDED = List.of("查询知识库，然后以 Markdown 格式输出答案", "把文本翻译成多种语言");

	private static final String SELECTED_MODEL = "GLM-5.3-Flash";

	private static final String SELECTED_PROVIDER = "9ec8c04a";

	private static final int RUNS_PER_INSTRUCTION = 3;

	private static final int MAX_ATTEMPTS = 3;

	/** surefire 工作目录是 {@code generator-core/}，资源文件在生成器模块的 {@code docs/} 下。 */
	private static final Path RESOURCES = Path.of("..", "docs", "workspace-resources.json");

	@Test
	void difyRecommendedExamplesProduceRunnableWorkflows() throws Exception {
		Path outDir = Path.of("target", "live-smoke");
		Files.createDirectories(outDir);
		String baseUrl = envOr("SAAGEN_LIVE_BASE_URL", CliOptions.DEFAULT_BASE_URL);
		String generatorModel = envOr("SAAGEN_LIVE_GENERATOR_MODEL", "");
		ObjectMapper mapper = new ObjectMapper();
		int successes = 0;
		for (int run = 1; run <= RUNS_PER_INSTRUCTION; run++) {
			for (String instruction : DIFY_RECOMMENDED) {
				CliOptions options = new CliOptions(instruction, "", SELECTED_MODEL, SELECTED_PROVIDER, baseUrl,
						generatorModel, RESOURCES, outDir, "zh-CN", null, Map.of(), MAX_ATTEMPTS);
				ByteArrayOutputStream captured = new ByteArrayOutputStream();
				PrintStream out = new PrintStream(captured, true, StandardCharsets.UTF_8);
				long start = System.nanoTime();
				int code = GenerateWorkflowCli.run(options, out, System.err, System::getenv,
						(key, modelName) -> new OpenAiCompatClient(baseUrl, key, modelName),
						AdminPromptTemplates::new);
				long elapsedMs = (System.nanoTime() - start) / 1_000_000;
				out.flush();
				String stdout = captured.toString(StandardCharsets.UTF_8);
				System.out.print(stdout);
				int attempts = countAttempts(stdout);
				Path runDir = findRunDir(stdout);
				JsonNode result = runDir == null ? null
						: mapper.readTree(Files.readString(runDir.resolve("result.json")));
				int nodes = countNodes(result);
				List<String> errors = readErrors(result);
				Path reportedDir = runDir == null ? outDir.toAbsolutePath() : runDir.toAbsolutePath();
				System.out.printf(
						"[live-smoke] run %d/%d instruction=\"%s\" code=%d attempts=%d nodes=%d elapsedMs=%d errors=%s outputDir=%s%n",
						run, RUNS_PER_INSTRUCTION, instruction, code, attempts, nodes, elapsedMs, errors,
						reportedDir);
				String failureMessage = instruction + " (run " + run + "/" + RUNS_PER_INSTRUCTION + ", code=" + code
						+ ", errors=" + errors + ", output dir: " + reportedDir + ")";
				assertEquals(0, code, failureMessage);
				assertTrue(errors != null && errors.isEmpty(), failureMessage);
				// 打印出来的这两项也钉一下：CLI 的 "Attempt N/M" 格式或 result.json 的形状回归时，
				// 解析会静默成 0 / -1，测试不该仍然绿（审查 Low ①）
				assertTrue(attempts >= 1, failureMessage + " (attempts=" + attempts + ")");
				assertTrue(nodes >= 1, failureMessage + " (nodes=" + nodes + ")");
				successes++;
			}
		}
		// 成功数由夹具本身决定（指令条数 × 每条次数），不是硬编码的 6（审查 Low ②）
		assertEquals(DIFY_RECOMMENDED.size() * RUNS_PER_INSTRUCTION, successes);
	}

	private static String envOr(String name, String fallback) {
		String value = System.getenv(name);
		return value == null || value.isBlank() ? fallback : value.trim();
	}

	/** 从 CLI stdout 统计 {@code Attempt N/3} 行数（{@code result.json} 不记录尝试次数）。 */
	private static int countAttempts(String stdout) {
		int attempts = 0;
		for (String line : stdout.split("\\R")) {
			if (line.startsWith("Attempt ")) {
				attempts++;
			}
		}
		return attempts;
	}

	/** 从 CLI stdout 的 {@code Generated workflow directory: ...} 行取本次输出目录。 */
	private static Path findRunDir(String stdout) {
		Path dir = null;
		for (String line : stdout.split("\\R")) {
			String prefix = "Generated workflow directory: ";
			if (line.startsWith(prefix)) {
				dir = Path.of(line.substring(prefix.length()).trim());
			}
		}
		return dir;
	}

	private static int countNodes(JsonNode result) {
		if (result == null) {
			return -1;
		}
		JsonNode nodes = result.path("config").path("nodes");
		return nodes.isArray() ? nodes.size() : -1;
	}

	/** {@code result.json} 里的 {@code errors} 列表；文件缺失或结构不对时返回 {@code null}。 */
	private static List<String> readErrors(JsonNode result) {
		if (result == null || !result.path("errors").isArray()) {
			return null;
		}
		List<String> errors = new ArrayList<>();
		for (JsonNode error : result.path("errors")) {
			errors.add(error.toString());
		}
		return errors;
	}

}
