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
		int code = GenerateWorkflowCli.run(new CliOptions("推荐一个城市的景点", "", "GLM-5.3-Flash", "9ec8c04a",
				"https://example.invalid/v1", null, null, dir.resolve("out"), "zh-CN", null, Map.of(), 3), model,
				new AdminPromptTemplates(), new PrintStream(OutputStream.nullOutputStream()));
		assertEquals(0, code);
		try (Stream<Path> dirs = Files.list(dir.resolve("out"))) {
			assertTrue(dirs.anyMatch(d -> Files.exists(d.resolve("config.json")) && Files.exists(d.resolve("result.json"))));
		}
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
