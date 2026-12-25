/*
 * Copyright 2024-2026 the original author or authors.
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
package com.alibaba.cloud.ai.studio.generator.generator;

import java.util.Optional;

import com.alibaba.cloud.ai.studio.generator.generator.text.PyText;

/**
 * 工作流生成入参的边界守卫：空指令或超长自由文本在进入 Planner 之前就被拒掉，不再浪费一整轮
 * Planner + Builder 的模型调用。
 *
 * <p>
 * 上游本来在控制器层做这件事
 * （{@code controllers/console/app/generator.py:558-583 _workflow_instruction_guard}：阻塞与流式两个端点
 * 调同一把守卫，返回同样的信封）；本移植没有控制器层，流水线入口
 * {@link WorkflowGenerator#generate} 直接调用，信封语义与上游逐字一致。
 */
public final class BoundaryGuard {

	/** 上游 {@code _MAX_INSTRUCTION_LENGTH}（generator.py 模块常量）。 */
	public static final int MAX_INSTRUCTION_LENGTH = 10_000;

	/**
	 * 超长时信封 {@code error} 字段的那句话（generator.py:574）。上游控制器在这里直接拼响应，{@code error} 与
	 * 结构化的 {@code detail} 是两句不同的话；空指令时两句相同（都是 {@code "Instruction is required"}）。
	 */
	public static final String TOO_LONG_ERROR = "Instruction is too long";

	private BoundaryGuard() {
	}

	/**
	 * 共享边界守卫。
	 * @param instruction 自然语言指令（非 {@code null}）
	 * @param idealOutput 理想输出说明（可为 {@code null}，按空串处理）
	 * @return 有问题时返回一条结构化错误（{@link ErrorCode#EMPTY_INSTRUCTION} 或
	 * {@link ErrorCode#INSTRUCTION_TOO_LONG}），没有问题返回 {@link Optional#empty()}
	 * @see generator.py:558-583 _workflow_instruction_guard
	 */
	public static Optional<GenerateError> check(String instruction, String idealOutput) {
		String wanted = instruction == null ? "" : instruction;
		if (PyText.strip(wanted).isEmpty()) {
			return Optional.of(GenerateError.of(ErrorCode.EMPTY_INSTRUCTION, "Instruction is required"));
		}
		String ideal = idealOutput == null ? "" : idealOutput;
		// 上游是 Python 的 len()——数的是码点，不是 UTF-16 码元（5001 个 emoji 在 Python 里是 5001，要放行）
		if (codePoints(wanted) > MAX_INSTRUCTION_LENGTH || codePoints(ideal) > MAX_INSTRUCTION_LENGTH) {
			return Optional.of(GenerateError.of(ErrorCode.INSTRUCTION_TOO_LONG,
					"Instruction and ideal output must each be at most " + MAX_INSTRUCTION_LENGTH + " characters"));
		}
		return Optional.empty();
	}

	private static int codePoints(String text) {
		return text.codePointCount(0, text.length());
	}

}
