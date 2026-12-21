/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.alibaba.cloud.ai.studio.generator.integration;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 命令行校验工具：对一份或多份 workflow 配置文件运行 {@link EngineValidator}。
 *
 * <p>
 * 每个文件输出一行结果（{@code <文件名>: 通过 / 未通过 / 读取失败}），未通过时随后缩进输出校验器返回的错误。
 * 输出里只有文件名和错误信息，不打印配置内容（配置里可能有模型配置）。
 * 退出码：全部通过为 0，否则为 1，一个参数都没有时输出用法并返回 2。
 */
public final class ValidateConfigCli {

	private static final String USAGE = "用法：ValidateConfigCli <config.json> [<config.json> …]";

	private ValidateConfigCli() {
	}

	// 返回退出码：全部通过为 0，否则为 1；没有参数时输出用法并返回 2
	public static int run(String[] args, PrintStream out) {
		if (args == null || args.length == 0) {
			out.println(USAGE);
			return 2;
		}
		EngineValidator validator = new EngineValidator();
		boolean allPassed = true;
		for (String arg : args) {
			if (!validateFile(arg, validator, out)) {
				allPassed = false;
			}
		}
		return allPassed ? 0 : 1;
	}

	// 返回该文件是否通过；读不到或校验出错都算未通过，不影响后面的文件
	private static boolean validateFile(String file, EngineValidator validator, PrintStream out) {
		String content;
		try {
			content = Files.readString(Path.of(file), StandardCharsets.UTF_8);
		}
		catch (IOException | RuntimeException e) {
			// 只带异常的消息（文件不存在时就是路径本身），不带异常类名，也不打印堆栈
			String message = e.getMessage();
			out.println(file + ": 读取失败（" + (message != null ? message : "无法读取文件") + "）");
			return false;
		}
		EngineValidationResult result = validator.validate(content);
		if (result.passed()) {
			out.println(file + ": 通过");
			return true;
		}
		out.println(file + ": 未通过");
		for (String error : result.errors()) {
			out.println("  " + error);
		}
		return false;
	}

	public static void main(String[] args) {
		System.exit(run(args, System.out));
	}

}
