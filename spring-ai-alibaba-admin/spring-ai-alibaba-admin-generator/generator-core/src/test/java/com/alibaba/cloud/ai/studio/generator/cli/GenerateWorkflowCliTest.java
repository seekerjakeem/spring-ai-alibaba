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
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;

import com.alibaba.cloud.ai.studio.generator.admin.AdminPromptTemplates;
import com.alibaba.cloud.ai.studio.generator.generator.AdminFixtures;
import com.alibaba.cloud.ai.studio.generator.generator.ScriptedModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GenerateWorkflowCliTest {

	@Test
	void runsInTheNoToolsModeAndWritesFiles(@TempDir Path dir) throws Exception {
		ScriptedModel model = new ScriptedModel(AdminFixtures.PLAN, AdminFixtures.CONFIGS);
		ByteArrayOutputStream stdout = new ByteArrayOutputStream();
		int code = GenerateWorkflowCli.run(new CliOptions("推荐一个城市的景点", "", "GLM-5.3-Flash", "9ec8c04a",
				"https://example.invalid/v1", null, null, dir.resolve("out"), "zh-CN", null, Map.of(), 3), model,
				new AdminPromptTemplates(), new PrintStream(stdout, true));
		assertEquals(0, code);
		try (Stream<Path> dirs = Files.list(dir.resolve("out"))) {
			Path runDir = dirs.filter(Files::isDirectory).findFirst().orElseThrow();
			assertTrue(Files.exists(runDir.resolve("config.json")) && Files.exists(runDir.resolve("result.json")));
			// 选定模型（--model / --provider）写进节点的 model_config（不是驱动生成的模型名）
			String config = Files.readString(runDir.resolve("config.json")).replaceAll("\\s", "");
			assertTrue(config.contains("\"model_id\":\"GLM-5.3-Flash\""), config);
			assertTrue(config.contains("\"provider\":\"9ec8c04a\""), config);
		}
		assertTrue(stdout.toString().contains("Plan nodes (3):"), stdout.toString());
	}

	/** {@code --generator-model} 驱动 clientFactory 的模型名；缺省时回退到 {@code --model}。 */
	@Test
	void generatorModelReachesTheClientFactory(@TempDir Path dir) {
		AtomicReference<String> seenModel = new AtomicReference<>();
		ByteArrayOutputStream stdout = new ByteArrayOutputStream();
		String[] args = { "--instruction", "推荐一个城市的景点", "--model", "GLM-5.3-Flash", "--provider", "9ec8c04a",
				"--base-url", "https://example.invalid/v1", "--out", dir.toString(), "--generator-model", "GLM-5.4" };
		int code = GenerateWorkflowCli.run(args, new PrintStream(stdout, true), System.err,
				name -> "SAAGEN_LLM_API_KEY".equals(name) ? "k" : null, (key, modelName) -> {
					seenModel.set(modelName);
					return new ScriptedModel(AdminFixtures.PLAN, AdminFixtures.CONFIGS);
				}, AdminPromptTemplates::new);
		assertEquals(0, code);
		assertEquals("GLM-5.4", seenModel.get());

		AtomicReference<String> defaulted = new AtomicReference<>();
		String[] noGenerator = { "--instruction", "推荐一个城市的景点", "--model", "GLM-5.3-Flash", "--provider",
				"9ec8c04a", "--base-url", "https://example.invalid/v1", "--out", dir.resolve("b").toString() };
		assertEquals(0, GenerateWorkflowCli.run(noGenerator, new PrintStream(stdout, true), System.err,
				name -> "SAAGEN_LLM_API_KEY".equals(name) ? "k" : null, (key, modelName) -> {
					defaulted.set(modelName);
					return new ScriptedModel(AdminFixtures.PLAN, AdminFixtures.CONFIGS);
				}, AdminPromptTemplates::new));
		assertEquals("GLM-5.3-Flash", defaulted.get());
	}

	/** {@code --max-attempts} 进重试循环：恒失败的模型在 2 次预算下只跑 2 轮（每轮 Planner 解析重试各 2 次调用）、打印 Attempt 2/2。 */
	@Test
	void maxAttemptsBoundsTheRetryLoop(@TempDir Path dir) {
		ScriptedModel model = new ScriptedModel(AdminFixtures.PLAN, AdminFixtures.CONFIGS);
		model.plannerResponses = List.of("not a json at all"); // 每轮都交坏 JSON → 每次都失败
		ByteArrayOutputStream stdout = new ByteArrayOutputStream();
		int code = GenerateWorkflowCli.run(new CliOptions("推荐一个城市的景点", "", "GLM-5.3-Flash", "9ec8c04a",
				"https://example.invalid/v1", null, null, dir.resolve("out"), "zh-CN", null, Map.of(), 2), model,
				new AdminPromptTemplates(), new PrintStream(stdout, true));
		assertEquals(1, code);
		// 2 轮 × 每轮 Planner 的 2 次解析尝试（坏 JSON + 纠正重试）= 4 次（预算 3 会是 6 次）
		assertEquals(4, model.plannerCalls);
		assertTrue(stdout.toString().contains("Attempt 2/2"), stdout.toString());
		assertFalse(stdout.toString().contains("Attempt 3/2"), stdout.toString());
	}

	/**
	 * 没给 {@code --resources}：目录校验整体关闭（{@code installedTools = null} 哨兵）。夹具是一个 MCP 节点
	 * 带着合法身份字段——若把空列表当目录传下去，授权按「空集合」校验就会把该节点判成未安装工具。
	 */
	@Test
	void withoutResourcesLeavesTheToolCatalogueOff(@TempDir Path dir) {
		String plan = "{\"title\":\"Weather\",\"description\":\"Report the weather.\",\"nodes\":["
				+ "{\"id\":\"node1\",\"label\":\"Start\",\"node_type\":\"Start\",\"purpose\":\"Collect the city.\"},"
				+ "{\"id\":\"node2\",\"label\":\"Forecast\",\"node_type\":\"MCP\",\"purpose\":\"Look the city up.\"},"
				+ "{\"id\":\"node3\",\"label\":\"End\",\"node_type\":\"End\",\"purpose\":\"Return the forecast.\"}],"
				+ "\"edges\":[{\"source\":\"node1\",\"target\":\"node2\"},{\"source\":\"node2\",\"target\":\"node3\"}]}";
		Map<String, String> configs = Map.of(
				"node1", "{\"input_params\":[],\"output_params\":[{\"key\":\"city\",\"type\":\"String\",\"desc\":\"City\"}],\"node_param\":{}}",
				"node2", "{\"input_params\":[{\"key\":\"city\",\"value_from\":\"refer\",\"value\":\"${Start_115t.city}\","
						+ "\"type\":\"String\",\"desc\":\"\"}],\"output_params\":[],\"node_param\":{\"server_code\":\"weather_server\","
						+ "\"server_name\":\"weather\",\"tool_name\":\"forecast\"}}",
				"node3", "{\"input_params\":[],\"output_params\":[],\"node_param\":{\"output_type\":\"text\","
						+ "\"text_template\":\"${MCP_080o.output}\",\"json_params\":[]}}");
		ScriptedModel model = new ScriptedModel(plan, configs);
		int code = GenerateWorkflowCli.run(new CliOptions("Report the weather for a city.", "", "GLM-5.3-Flash",
				"9ec8c04a", "https://example.invalid/v1", null, null, dir.resolve("out"), "zh-CN", null, Map.of(), 3),
				model, new AdminPromptTemplates(), new PrintStream(OutputStream.nullOutputStream()));
		assertEquals(0, code);
	}

	/** {@code --help}：打印用法并返回 0，不解析密钥、不调模型。 */
	@Test
	void helpPrintsUsageAndReturnsZero() {
		ByteArrayOutputStream stdout = new ByteArrayOutputStream();
		ByteArrayOutputStream stderr = new ByteArrayOutputStream();
		int code = GenerateWorkflowCli.run(new String[] { "--help" }, new PrintStream(stdout, true),
				new PrintStream(stderr, true));
		assertEquals(0, code);
		assertTrue(stdout.toString().contains("--instruction"), stdout.toString());
		assertTrue(stdout.toString().contains("--max-attempts"), stdout.toString());
		assertTrue(stderr.toString().isEmpty(), stderr.toString());
	}

	@Test
	void apiKeyNeverAppearsInOutputs(@TempDir Path dir) throws Exception {
		List<String> logged = new ArrayList<>();
		Handler handler = new Handler() {
			@Override
			public void publish(LogRecord r) {
				logged.add(String.valueOf(r.getMessage()));
			}

			@Override
			public void flush() {
			}

			@Override
			public void close() {
			}
		};
		Logger logger = Logger.getLogger("com.alibaba.cloud.ai.studio.generator");
		logger.addHandler(handler);
		ByteArrayOutputStream stdout = new ByteArrayOutputStream();
		String[] args = { "--instruction", "推荐一个城市的景点", "--model", "GLM-5.3-Flash", "--provider", "9ec8c04a",
				"--base-url", "https://example.invalid/v1", "--out", dir.toString() };
		AtomicReference<String> seenKey = new AtomicReference<>();
		try {
			int code = GenerateWorkflowCli.run(args, new PrintStream(stdout, true), System.err,
					name -> "SAAGEN_LLM_API_KEY".equals(name) ? "env-secret-key-123" : null, (key, model) -> {
						seenKey.set(key);
						return new ScriptedModel(AdminFixtures.PLAN, AdminFixtures.CONFIGS);
					}, AdminPromptTemplates::new);
			assertEquals(0, code);
			assertEquals("env-secret-key-123", seenKey.get());
		}
		finally {
			logger.removeHandler(handler);
		}
		StringBuilder everything = new StringBuilder(stdout.toString()).append(String.join("\n", logged));
		try (Stream<Path> files = Files.walk(dir)) {
			files.filter(Files::isRegularFile).forEach(f -> {
				try {
					everything.append(Files.readString(f));
				}
				catch (IOException e) {
					throw new UncheckedIOException(e);
				}
			});
		}
		assertFalse(everything.toString().contains("env-secret-key-123"));
	}

	@Test
	void boundaryRejectionExitsWithOne(@TempDir Path dir) {
		ScriptedModel model = new ScriptedModel(AdminFixtures.PLAN, AdminFixtures.CONFIGS);
		int code = GenerateWorkflowCli.run(new CliOptions("   ", "", "m", "p", "https://example.invalid/v1", null,
				null, dir.resolve("out"), "zh-CN", null, Map.of(), 3), model, new AdminPromptTemplates(),
				new PrintStream(OutputStream.nullOutputStream()));
		assertEquals(1, code);
		assertEquals(0, model.plannerCalls);
	}

}
