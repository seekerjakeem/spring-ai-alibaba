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
package com.alibaba.cloud.ai.studio.generator.generator.builder;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

import com.alibaba.cloud.ai.studio.generator.generator.ErrorCode;
import com.alibaba.cloud.ai.studio.generator.generator.GenerateError;
import com.alibaba.cloud.ai.studio.generator.generator.GenerateResult;
import com.alibaba.cloud.ai.studio.generator.generator.GenerationRequest;
import com.alibaba.cloud.ai.studio.generator.generator.WorkflowGenerator;

/**
 * 生成流水线的外层重试循环——Dify Builder {@code build_nodes} 循环骨架的移植
 * （{@code build.py:1881-1935}；上游循环体里夹着的候选校验是 Dify 专有的，不移植）：最多
 * {@link #MAX_GENERATION_ATTEMPTS} 次，被拒就把上一次的<b>全部</b>结构化错误拼进纠正指令重新生成，
 * 成功即停，三次用尽返回最后一次结果。
 *
 * <p>
 * 被拒判定与上游同款（build.py:1886 的否面）：{@code errors} 非空、顶层 {@code error} 非空、或图里
 * 没有节点，三者任一即被拒——所以 {@code MODEL_ERROR}（模型调用本身失败）也走重试，而不是直接返回。
 * 每次尝试经 {@code java.util.logging} 记 INFO（第几次、错误码列表），不记模型响应原文。
 *
 * <p>
 * 约定：{@link GenerationRequest#engine()} 由调用方按 {@code selectedModel} 构造，本类与
 * {@link WorkflowGenerator} 只透传——驱动生成的模型（{@code llm}）与写进节点的选定模型
 * （{@code selectedModel}）是两个概念，不要混。
 */
public final class BuilderLoop {

	private static final Logger LOGGER = Logger.getLogger(BuilderLoop.class.getName());

	/** 一次构建的生成尝试总数：首次 + 最多两次纠正重试（build.py:1580-1582）。 */
	public static final int MAX_GENERATION_ATTEMPTS = 3;

	/**
	 * admin 版拓扑指令：Dify 的 {@code _WORKFLOW_TOPOLOGY_DIRECTIVE}（start/end/answer）在 admin 上换成
	 * 自己的容器词表——恰好一个 Start、恰好一个 End，容器起止节点由装配器合成，不用模型手画。
	 */
	public static final String WORKFLOW_TOPOLOGY_DIRECTIVE = "Build an admin WORKFLOW graph: it MUST begin with "
			+ "exactly one \"Start\" node and terminate in exactly one \"End\" node that returns the result. "
			+ "Do NOT generate IteratorStart / IteratorEnd / ParallelStart / ParallelEnd nodes or the End nodes "
			+ "of containers by hand — the generator synthesizes them. Every node except End must have an outgoing edge.";

	/**
	 * {@code UNRESOLVED_REFERENCE} 出现时附在错误清单后的生成契约——讲给模型听的修复指引：每个节点的 config 由
	 * 一次孤立调用生成，看不见生产者选的输出名，消费方才会发明出不存在的引用。按错误<b>码</b>触发，绝不按消息
	 * 措辞分支。
	 *
	 * <p>
	 * 结构与措辞照 Dify 原文（build.py:1590-1597），词表换成 admin 自己的（用户的适配原则）：
	 * {@code 'code' → 'Script'}、{@code 'parameter-extractor' → 'ParameterExtractor'}（其参数键是
	 * {@code extract_params}）、{@code 'llm' 的 structured-output / text → 'LLM' 的 {@code output_params} /
	 * {@code output}}。
	 */
	private static final String UNRESOLVED_REFERENCE_GUIDANCE = "For every UNRESOLVED_REFERENCE error above, "
			+ "the reference is invalid because no node declares that exact output name. Fix it one of two ways: "
			+ "(1) make the PRODUCING node declare that exact name — a 'Script' node's 'output_params' entries, "
			+ "a 'ParameterExtractor' node's 'extract_params' keys, or an 'LLM' node's 'output_params' — "
			+ "or (2) change the consumer to reference one of the producer's REAL outputs (an 'LLM' node without "
			+ "declared outputs exposes exactly 'output'). Never invent an output name that matches neither.";

	private BuilderLoop() {
	}

	/** 一次生成尝试：序号（1 起）与该次的结果信封。 */
	public record Attempt(int number, GenerateResult result) {

		/** 该次的结构化错误（循环的输入/输出主语）。 */
		public List<GenerateError> errors() {
			return result.errors();
		}
	}

	/**
	 * 循环结果：最后一次的结果信封、逐次尝试的记录、是否成功（最后一次未被拒——失败时调用方拿
	 * {@code result().errors()} 展示，尝试记录供诊断）。
	 * @param result 最后一次的结果信封
	 * @param attempts 全部尝试，按序
	 * @param succeeded 最后一次未被拒
	 */
	public record BuilderLoopResult(GenerateResult result, List<Attempt> attempts, boolean succeeded) {
	}

	/**
	 * 跑重试循环：第 1 次用原指令，之后用 {@link #terminalRetryInstruction}（原指令 + 上一次全部错误）；
	 * 某次未被拒立即返回成功。指令经 {@link GenerationRequest#withInstruction} 换入，其余入参原样透传。
	 * @param request 生成请求（engine、目录、选定模型等每次尝试共用）
	 * @return 循环结果；{@code succeeded()} 为假时 {@code result()} 是最后一次的失败信封
	 */
	public static BuilderLoopResult run(GenerationRequest request) {
		return run(request, MAX_GENERATION_ATTEMPTS);
	}

	/**
	 * 带尝试预算的重载：{@code maxAttempts} 被钳到 {@code [1, MAX_GENERATION_ATTEMPTS]}，其余行为同
	 * {@link #run(GenerationRequest)}。
	 * @param request 生成请求
	 * @param maxAttempts 期望的尝试次数上限（CLI 的 {@code --max-attempts}）
	 * @return 循环结果
	 */
	public static BuilderLoopResult run(GenerationRequest request, int maxAttempts) {
		int budget = Math.max(1, Math.min(maxAttempts, MAX_GENERATION_ATTEMPTS));
		List<Attempt> attempts = new ArrayList<>();
		GenerateResult result = null;
		for (int attempt = 1; attempt <= budget; attempt++) {
			String instruction = attempt == 1 ? request.instruction()
					: terminalRetryInstruction(request.instruction(), result);
			result = WorkflowGenerator.generateResult(request.withInstruction(instruction));
			attempts.add(new Attempt(attempt, result));
			// 每次尝试都记一条 INFO（第几次、错误码列表）；成功时列表为空，不说"rejected"
			LOGGER.info("Workflow generator: attempt " + attempt + "/" + budget + " finished, "
					+ "error codes: " + errorCodes(result));
			if (!rejected(result)) {
				return new BuilderLoopResult(result, List.copyOf(attempts), true);
			}
			// 边界守卫的两类错误是终态：指令本身不合法，包装成纠正指令再试只会绕过守卫（实测空白指令
			// 第 2 次会以包装后的非空指令通过 BoundaryGuard，白调一轮模型）
			if (terminalBoundaryError(result)) {
				return new BuilderLoopResult(result, List.copyOf(attempts), false);
			}
		}
		return new BuilderLoopResult(result, List.copyOf(attempts), false);
	}

	/** 指令级错误（空指令 / 超长）：重试无意义——纠正指令包装后同样不合法，只会在守卫处绕一圈。 */
	private static boolean terminalBoundaryError(GenerateResult result) {
		return result.errors().stream().anyMatch(error -> error.code() == ErrorCode.EMPTY_INSTRUCTION
				|| error.code() == ErrorCode.INSTRUCTION_TOO_LONG);
	}

	/**
	 * 纠正指令——build.py:1621-1641 的移植：回带每一次的结构化错误（码、detail、node id），含
	 * {@code UNRESOLVED_REFERENCE} 时附专属指引，拓扑指令恒在（不管哪类错误触发重试）。
	 * {@code errors} 为空而 {@code error} 非空时用 {@code error}；都没有则说明图是空的。
	 * @param baseInstruction 用户的原始指令（原样附在末尾）
	 * @param result 被拒的那次结果
	 * @return 拼好的完整指令
	 */
	public static String terminalRetryInstruction(String baseInstruction, GenerateResult result) {
		List<GenerateError> errors = result.errors();
		String errorText;
		if (!errors.isEmpty()) {
			// 上游 _format_generator_error：一行一条 "- {code}: {detail}"，有 node id 再补 " (node '<id>')"
			StringBuilder out = new StringBuilder();
			for (GenerateError error : errors) {
				out.append("- ").append(error.code()).append(": ").append(error.detail());
				if (error.nodeId() != null && !error.nodeId().isBlank()) {
					out.append(" (node '").append(error.nodeId()).append("')");
				}
				out.append("\n");
			}
			errorText = out.substring(0, out.length() - 1);
		}
		else {
			String error = result.error() == null ? "" : result.error().strip();
			errorText = error.isEmpty() ? "the generated graph had no nodes" : error;
		}
		String guidance = errors.stream().anyMatch(error -> error.code() == ErrorCode.UNRESOLVED_REFERENCE)
				? "\n\n" + UNRESOLVED_REFERENCE_GUIDANCE : "";
		return "Your previous attempt was rejected:\n" + errorText + guidance
				+ "\n\nRegenerate the COMPLETE graph. " + WORKFLOW_TOPOLOGY_DIRECTIVE + "\n\n" + baseInstruction;
	}

	/**
	 * 被拒判定：errors 非空、error 非空、config.nodes 为空，任一即被拒（build.py:1886 的否面）。
	 * 包内可见（测试直接钉三个分支；流水线里 error / 空 nodes 两半在正常路径不可达，是防御性对等）。
	 */
	static boolean rejected(GenerateResult result) {
		return !result.errors().isEmpty() || (result.error() != null && !result.error().isBlank())
				|| nodesMissing(result);
	}

	/** 图里没有可用节点：config 缺 nodes 键，或 nodes 不是非空列表。 */
	private static boolean nodesMissing(GenerateResult result) {
		Object nodes = result.config() == null ? null : result.config().get("nodes");
		return !(nodes instanceof List<?> list) || list.isEmpty();
	}

	/** 该次结果的错误码列表（只进 INFO 日志，不含 detail）。 */
	private static List<String> errorCodes(GenerateResult result) {
		return result.errors().stream().map(error -> error.code().name()).toList();
	}

}
