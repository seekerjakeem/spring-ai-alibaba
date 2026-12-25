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
package com.alibaba.cloud.ai.studio.generator.generator.builder;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import com.alibaba.cloud.ai.studio.generator.admin.AdminNodeChecks;
import com.alibaba.cloud.ai.studio.generator.admin.AdminNodeTypes;
import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogue;
import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogueEntry;
import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.LlmInvoker;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.StageSchemaException;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.Sleeper;
import com.alibaba.cloud.ai.studio.generator.generator.prompts.PromptFormatting;
import com.alibaba.cloud.ai.studio.generator.generator.prompts.PromptTemplates;
import com.alibaba.cloud.ai.studio.generator.generator.prompts.ReplyLanguage;
import com.alibaba.cloud.ai.studio.generator.generator.text.PyText;
import com.alibaba.cloud.ai.studio.generator.llm.LlmClient;

/**
 * 并行 Builder 阶段：每个计划节点一次紧凑的模型调用、至多一次纠正，{@code min(maxWorkers, 节点数)} 路并发，
 * 任一节点失败取消排队任务并整图失败——Dify 的 {@code _run_parallel_node_builders} 与 {@code _run_node_builder}
 * 的移植。模式照 Dify，文字经 {@link PromptTemplates} 注入，引擎事实（选定模型类型、入口类型、容器词表）经
 * {@link WorkflowEngine} 取，不写死任何一方的类型名。
 *
 * <p>
 * <b>本任务不移植</b>（列入未移植清单，任务 7 的端到端也不含）：refine 的 keep 节点与既有图段（admin 单模式、
 * 不改既有图，{@code BuilderInput} 没有对应入参）；Dify 的 api / plugin / native http / native constant
 * 输出契约上下文（Dify 专有机制）；{@code validateConfig} 里的 Template Transform Jinja 语法校验与 native
 * Agent 配置检查（Dify 专有）。工具节点的"选中条目精确身份段"在任务 7 补齐（{@code BuilderInput} 带上目录条目）。
 *
 * <p>
 * 与 Dify 的两处<b>有意</b>结构差异（见各自 Javadoc）：工具目录段的"工具节点"判定不用 Dify 的
 * {@code node_type == "tool"}（类型词表由引擎回答，见 {@link WorkflowEngine#toolNodeTypes()}）；config 契约的
 * admin 附加检查（包装键、{@code node_param} 未知键、容器的 {@code block}）以"该类型在 admin 词表里"为闸门，
 * Dify 模式保持源码的结构检查。除此之外逐行照搬：{@code plan_json} 与模式段只算一次；阶段名
 * {@code "Builder <node_id>"}；JSON 失败与 config 失败共用 2 次尝试（{@link LlmInvoker#invokeAndParseJson}）；
 * 线程池名前缀 {@code workflow-node-builder}；失败即取消全部排队任务。
 *
 * @see com.alibaba.cloud.ai.studio.generator.generator.invoke.LlmInvoker（2 次纠正预算与保密日志）
 * @see dify/api/services/workflow_generation/runner.py:1358-1465 _run_parallel_node_builders
 * @see dify/api/services/workflow_generation/runner.py:1468-1610 _run_node_builder
 * @see dify/api/core/workflow/generator/prompts/node_builder_prompts.py:72-87 NODE_BUILDER_USER_PROMPT
 */
public final class NodeBuilderStage {

	/**
	 * user 提示词的骨架：node_builder_prompts.py:72-87 的 {@code NODE_BUILDER_USER_PROMPT} 原样，只去掉
	 * {@code {existing_config_section}} 占位（refine 不移植）。段落文字经 {@link PromptTemplates} 与
	 * {@link PromptFormatting} 生成后按占位填入；{@code {{ }} } 转义与 {@code {name!r}} 由
	 * {@link PromptFormatting#formatTemplate} 处理。
	 */
	private static final String NODE_BUILDER_USER_PROMPT = """
			# Target node

			id={node_id}, type={node_type}, label={label!r}
			purpose={purpose}

			# User instruction

			{instruction}

			{ideal_output_section}{mode_section}{model_section}{tool_catalogue_section}{start_inputs_section}{node_outputs_section}# Normalized plan and topology

			{plan_json}

			Return {{"config": {{...}}}} for target node {node_id} now.
			""";

	/** admin 方言的 config 里禁止重复的画布包装键（admin 构建器 system 提示词的头段明文列出的五个 + 双层 config）。 */
	private static final List<String> ADMIN_WRAPPER_KEYS = List.of("config", "id", "name", "type", "position", "width");

	/** 线程名前缀：Dify 的 {@code thread_name_prefix="workflow-node-builder"}。 */
	private static final String THREAD_NAME_PREFIX = "workflow-node-builder";

	private NodeBuilderStage() {
	}

	/**
	 * Builder 阶段的一次输入（Dify 的 {@code _run_parallel_node_builders} 关键字入参减去 refine 与结构化工具目录）。
	 *
	 * @param llm 模型客户端
	 * @param modelParameters 调用方给的模型参数，原样进每次调用（Dify 对 Builder 不做钳制）
	 * @param provider 选定模型的供应方（模型段文案用）
	 * @param modelId 选定模型的模型名（模型段文案用）
	 * @param mode 选定模型的模式 chat / completion（模型段文案用）
	 * @param instruction 用户指令（拼提示词时按 Python {@code str.strip} 去首尾空白）
	 * @param idealOutput 理想输出；空白时理想输出段整段不出现
	 * @param planNodes 计划节点（每个节点各建一次 config）
	 * @param planEdges 计划边（进共享的计划 JSON）
	 * @param toolCatalogueText 已安装工具的目录文本；工具节点的目录段用它渲染
	 * @param toolCatalogueEntries 已安装工具目录条目；工具节点选中的条目用它渲染精确身份段
	 * @param knowledgeBases 可用知识库（admin 侧专用段；由 {@code templates.knowledgeBasesSection} 非空决定是否出现）
	 * @param startInputs 计划声明的入口输入（进计划 JSON 与 Start 节点的入口输入段）
	 * @param nodeOutputs 计划声明的生产者输出（id → 名单）；{@code null} 与空同义
	 * @param nodeOutputContracts 已规范化的生产者契约；{@code null} 与空同义
	 * @param replyLanguage 会话回复语言；{@code null} / 空串时 system 不追加语言段
	 * @param engine 引擎事实（选定模型类型、入口类型、容器词表）
	 * @param templates 提示词文本来源
	 * @param sleeper 退避等待；{@code null} 视为 {@link Sleeper#DEFAULT}
	 * @param executor 并发执行器；{@code null} 时用自建的固定大小线程池（规模 {@code min(maxWorkers, 节点数)}，
	 * 阶段结束时关闭）；注入时不关闭、由调用方负责
	 * @param maxWorkers 并发上限（Dify 的 {@code WORKFLOW_GENERATOR_NODE_BUILDER_MAX_WORKERS}，默认 6）
	 * @see runner.py:1358-1380 _run_parallel_node_builders 的入参
	 */
	public record BuilderInput(LlmClient llm, Map<String, Object> modelParameters, String provider, String modelId,
			String mode, String instruction, String idealOutput, List<Map<String, Object>> planNodes,
			List<Map<String, Object>> planEdges, String toolCatalogueText, List<ToolCatalogueEntry> toolCatalogueEntries,
			List<Map<String, Object>> knowledgeBases,
			List<Map<String, Object>> startInputs, Map<String, List<String>> nodeOutputs,
			Map<String, Map<String, Map<String, String>>> nodeOutputContracts, String replyLanguage,
			WorkflowEngine engine, PromptTemplates templates, Sleeper sleeper, Executor executor, int maxWorkers) {
	}

	/**
	 * 目标节点的两条消息（system + user）：{@code _run_node_builder} 提示词装配部分的公开入口
	 * （runner.py:1499-1567）。system = 该类型的构建器 system 提示词 + 回复语言段；user 按模板骨架依次填
	 * 目标节点、用户指令、理想输出、模式段、选定模型段（仅使用选定模型的类型）、工具目录段（仅工具类型：能解析到
	 * 选中条目时给精确身份段，否则给整份目录）、知识库段（模板给出非空才出现）、入口输入段（仅入口类型）、
	 * 输出声明与共享表示段、计划 JSON 与结尾行。
	 * @param input 阶段输入
	 * @param targetNode 计划里的目标节点
	 * @return 两条消息的定长列表（system 在前、user 在后）
	 */
	public static List<LlmClient.Message> nodeBuilderMessages(BuilderInput input, Map<String, Object> targetNode) {
		return buildMessages(input, targetNode, formatParallelPlan(input), input.templates().modeSection(),
				nodeTypes(input.planNodes()));
	}

	/**
	 * 校验 Builder 的回复结构：缺 {@code config}、{@code config} 不是映射、嵌套画布包装键都抛
	 * {@link StageSchemaException}；{@code input_params} / {@code output_params} 若存在必须是列表，
	 * {@code node_param} 若存在必须是映射；admin 词表里的类型再加三道：包装键（id / name / type / position /
	 * width / 双层 config）、{@code node_param} 未知键（{@code AdminNodeChecks.unknownNodeParamKeys}）、
	 * 容器类型的 {@code block}（由装配器合成，构建器不得输出）。Dify 引擎只做结构检查（源码的 Jinja 与
	 * native Agent 校验不移植）。config 的<b>内容</b>校验留给发布镜像（结构合法即放行，空 config 也合法）。
	 * @param parsed 解析后的回复（应含 {@code config}）
	 * @param nodeType 目标节点类型码
	 * @param engine 引擎事实（容器词表）
	 * @throws StageSchemaException 结构不符合契约；阶段名为 {@code "Builder"}
	 * @see runner.py:1569-1596 validate_config 闭包的结构部分
	 */
	public static void validateConfig(Map<String, Object> parsed, String nodeType, WorkflowEngine engine) {
		validateConfig(parsed, nodeType, engine, "Builder");
	}

	/**
	 * 跑单个节点的构建器：拼消息 → 调模型并解析 JSON（带一次纠正重试）→ 结构校验 → 取出 {@code config}。
	 * 阶段名 {@code "Builder <node_id>"} 进纠正消息与异常，供上层映射错误信封。
	 * @param input 阶段输入；{@code llm} 必须可用
	 * @param targetNode 计划里的目标节点
	 * @return 该节点的语义配置（回复里的 {@code config} 对象）
	 * @see runner.py:1467-1610 _run_node_builder
	 */
	public static Map<String, Object> runNodeBuilder(BuilderInput input, Map<String, Object> targetNode) {
		// 独立调用时计划 JSON、模式段与类型表各算一次；并行入口预计算后走同一私有实现（Dify 的调用方同款）
		return runNodeBuilder(input, targetNode, formatParallelPlan(input), input.templates().modeSection(),
				nodeTypes(input.planNodes()));
	}

	/**
	 * 并行跑全部节点的构建器：共享的计划 JSON、模式段与类型表只算一次；{@code min(maxWorkers, 节点数)} 路
	 * 并发，{@code as_completed} 逐个收割；任一节点失败取消全部排队任务并原样抛出第一个失败（进行中的调用
	 * 不可中断，跑完即止）。返回节点 id → config 的映射，插入序为完成序。
	 * @param input 阶段输入；{@code llm} 必须可用
	 * @return 节点 id → 该节点的 config
	 * @see runner.py:1358-1465 _run_parallel_node_builders
	 */
	public static Map<String, Map<String, Object>> runParallelNodeBuilders(BuilderInput input) {
		Map<String, Map<String, Object>> configsById = new LinkedHashMap<>();
		// refine 的 keep 过滤不移植：全部计划节点都过构建器
		List<Map<String, Object>> nodesToBuild = input.planNodes();
		if (nodesToBuild == null || nodesToBuild.isEmpty()) {
			return configsById;
		}
		// 共享段只算一次（Dify 的 plan_json / mode_section / node_types 同款）
		String planJson = formatParallelPlan(input);
		String modeSection = input.templates().modeSection();
		Map<String, String> nodeTypes = nodeTypes(nodesToBuild);
		int workers = Math.min(input.maxWorkers(), nodesToBuild.size());
		boolean owned = input.executor() == null;
		ExecutorService pool = owned ? newFixedThreadPool(workers) : null;
		try {
			Executor executor = owned ? pool : input.executor();
			ExecutorCompletionService<Map<String, Object>> completion = new ExecutorCompletionService<>(executor);
			Map<Future<Map<String, Object>>, String> futures = new LinkedHashMap<>();
			for (Map<String, Object> node : nodesToBuild) {
				String nodeId = PyText.strip(pyOrEmpty(node.get("id")));
				futures.put(completion.submit(() -> runNodeBuilder(input, node, planJson, modeSection, nodeTypes)),
						nodeId);
			}
			try {
				for (int done = 0, total = futures.size(); done < total; done++) {
					Future<Map<String, Object>> future = completion.take();
					try {
						configsById.put(futures.get(future), future.get());
					}
					catch (ExecutionException e) {
						// fail fast：一个节点失败整图失败，排队的调用只会白烧配额——全部取消；
						// 进行中的调用不可中断，跑完即止（上游注释同义）
						cancelAll(futures);
						Throwable cause = e.getCause();
						if (cause instanceof RuntimeException runtime) {
							throw runtime;
						}
						if (cause instanceof Error error) {
							throw error;
						}
						throw new IllegalStateException(cause);
					}
				}
			}
			catch (InterruptedException e) {
				cancelAll(futures);
				Thread.currentThread().interrupt();
				throw new IllegalStateException("interrupted while collecting node builder results", e);
			}
		}
		finally {
			if (owned) {
				// Dify 的 with 块在退出时等待（shutdown(wait=True)），失败路径也不留后台线程
				pool.shutdown();
				try {
					if (!pool.awaitTermination(60, java.util.concurrent.TimeUnit.SECONDS)) {
						pool.shutdownNow();
					}
				} catch (java.lang.InterruptedException e) {
					pool.shutdownNow();
					Thread.currentThread().interrupt();
				}
			}
		}
		return configsById;
	}

	/**
	 * 目标节点的消息装配（runner.py:1499-1567）：system 与 user 的全部段落按模板骨架的顺序拼接，空段整段
	 * 不出现。共享段（计划 JSON、模式段、类型表）由调用方预计算传入，独立调用经公开入口各算一次。
	 */
	private static List<LlmClient.Message> buildMessages(BuilderInput input, Map<String, Object> targetNode,
			String planJson, String modeSection, Map<String, String> nodeTypes) {
		String nodeId = pyOrEmpty(targetNode.get("id"));
		String nodeType = pyOrEmpty(targetNode.get("node_type"));
		String systemPrompt = input.templates().nodeBuilderSystemPrompt(nodeType)
				+ ReplyLanguage.instruction(input.replyLanguage());
		// 选定模型段只给使用选定模型的类型（Dify 的 _MODEL_NODE_TYPES 由 engine.usesSelectedModel 回答）
		String modelSection = input.engine().usesSelectedModel(nodeType)
				? input.templates().modelSection(input.provider(), input.modelId(), input.mode()) : "";
		// 工具目录段只给工具节点（Dify 判 node_type == TOOL；admin 的工具类型由引擎回答，见 toolNodeTypes）
		String toolCatalogueSection = input.engine().toolNodeTypes().contains(nodeType)
				? toolCatalogueSectionFor(input, targetNode) : "";
		// 知识库段由模板决定：模板对给定清单返回非空才出现（admin 有、Dify 恒空）
		String knowledgeBasesSection = input.templates().knowledgeBasesSection(input.knowledgeBases());
		// 入口输入段只给入口类型（Dify 的 BuiltinNodeTypes.START 由 engine.startNodeType 回答）
		String startInputsSection = input.engine().startNodeType().equals(nodeType)
				? PromptFormatting.formatStartInputsSection(input.startInputs(), input.templates()) : "";
		Map<String, String> args = new LinkedHashMap<>();
		args.put("node_id", nodeId);
		args.put("node_type", nodeType);
		args.put("label", pyOrEmpty(targetNode.get("label")));
		args.put("purpose", pyOrEmpty(targetNode.get("purpose")));
		args.put("instruction", PyText.strip(input.instruction()));
		args.put("ideal_output_section", PromptFormatting.formatIdealOutputSection(input.idealOutput()));
		args.put("mode_section", modeSection);
		args.put("model_section", modelSection);
		args.put("tool_catalogue_section", toolCatalogueSection);
		args.put("start_inputs_section", startInputsSection);
		args.put("node_outputs_section",
				PromptFormatting.formatNodeOutputsSection(input.nodeOutputs(), PyText.strip(nodeId), nodeTypes,
						input.templates())
						+ PromptFormatting.formatOutputContractsSection(input.nodeOutputContracts(), nodeTypes));
		args.put("plan_json", planJson);
		String userPrompt = PromptFormatting.formatTemplate(NODE_BUILDER_USER_PROMPT, args);
		return List.of(LlmClient.Message.system(systemPrompt), LlmClient.Message.user(userPrompt));
	}

	/** 私有实现：消息装配 → 调模型并解析（一次纠正）→ 取 config。 */
	private static Map<String, Object> runNodeBuilder(BuilderInput input, Map<String, Object> targetNode,
			String planJson, String modeSection, Map<String, String> nodeTypes) {
		String nodeId = pyOrEmpty(targetNode.get("id"));
		String nodeType = pyOrEmpty(targetNode.get("node_type"));
		List<LlmClient.Message> messages = buildMessages(input, targetNode, planJson, modeSection, nodeTypes);
		String stage = "Builder " + nodeId;
		Map<String, Object> parsed = LlmInvoker.invokeAndParseJson(input.llm(), messages, input.modelParameters(),
				stage, candidate -> validateConfig(candidate, nodeType, input.engine(), stage), null,
				input.sleeper());
		return castConfig(parsed);
	}

	/**
	 * 校验的具体实现；{@code stage} 由调用方给出（并行路径是 {@code "Builder <node_id>"}，公开直调入口是
	 * {@code "Builder"}），异常消息与纠正消息的 {@code stage} 字段都用它。
	 */
	private static void validateConfig(Map<String, Object> parsed, String nodeType, WorkflowEngine engine,
			String stage) {
		if (!parsed.containsKey("config")) {
			throw new StageSchemaException(stage, "missing 'config' object");
		}
		Object configValue = parsed.get("config");
		if (!(configValue instanceof Map)) {
			throw new StageSchemaException(stage,
					"'config' must be an object, got " + LlmInvoker.pythonTypeName(configValue));
		}
		Map<String, Object> config = castConfig(parsed);
		if (config.containsKey("data")) {
			throw new StageSchemaException(stage,
					"'config.data' is a canvas wrapper; put the node's configuration fields directly in 'config'.");
		}
		// admin 方言的结构键：input_params / output_params 必须是列表，node_param 必须是映射（"若存在"才算）
		for (String key : List.of("input_params", "output_params")) {
			if (config.containsKey(key) && !(config.get(key) instanceof List)) {
				throw new StageSchemaException(stage,
						"'" + key + "' must be a list, got " + LlmInvoker.pythonTypeName(config.get(key)));
			}
		}
		if (config.containsKey("node_param") && !(config.get("node_param") instanceof Map)) {
			throw new StageSchemaException(stage,
					"'node_param' must be a dict, got " + LlmInvoker.pythonTypeName(config.get("node_param")));
		}
		if (!adminDialect(nodeType)) {
			return;
		}
		for (String key : ADMIN_WRAPPER_KEYS) {
			if (config.containsKey(key)) {
				throw new StageSchemaException(stage, "'config." + key
						+ "' is a canvas wrapper; put the node's configuration fields directly in 'config'.");
			}
		}
		Map<String, Object> nodeParam = castMap(config.get("node_param"));
		List<String> unknown = AdminNodeChecks.unknownNodeParamKeys(nodeType, nodeParam);
		if (!unknown.isEmpty()) {
			throw new StageSchemaException(stage,
					"unknown node_param keys for type " + nodeType + ": " + String.join(", ", unknown));
		}
		if (nodeParam != null && engine.containerTypes().contains(nodeType) && nodeParam.containsKey("block")) {
			throw new StageSchemaException(stage,
					"'node_param.block' is a canvas wrapper; the generator assembles container blocks.");
		}
	}

	/**
	 * 计划 JSON：{@link PromptFormatting#formatParallelPlan} 的共享版（并行入口只算一次）。
	 */
	private static String formatParallelPlan(BuilderInput input) {
		return PromptFormatting.formatParallelPlan(input.planNodes(), input.planEdges(), input.startInputs(),
				input.templates());
	}

	/** 计划的 id → 类型码表：两侧都按 Python {@code str.strip} 去空白（Dify 的 {@code node_types} 同款）。 */
	private static Map<String, String> nodeTypes(List<Map<String, Object>> planNodes) {
		Map<String, String> types = new LinkedHashMap<>();
		for (Map<String, Object> node : planNodes) {
			types.put(PyText.strip(pyOrEmpty(node.get("id"))), PyText.strip(pyOrEmpty(node.get("node_type"))));
		}
		return types;
	}

	/**
	 * 工具节点的目录段——Dify {@code runner.py:1513-1520}：计划里的目标节点能解析到某个目录条目时用
	 * {@link PromptTemplates#toolBuilderContextSection} 渲染精确身份与参数契约（免得构建器换工具或编造标识），
	 * 解析不到才退回整份目录文本（{@code format_node_tool_catalogue_section}）。
	 *
	 * <p>
	 * 解析走 {@link ToolCatalogue#resolveToolEntry}（含"散文里点名了唯一工具"的老式回退），与工具水合
	 * （{@code ToolHydrator.plannedToolEntry}）同一条路径。
	 */
	private static String toolCatalogueSectionFor(BuilderInput input, Map<String, Object> targetNode) {
		List<ToolCatalogueEntry> entries = input.toolCatalogueEntries() == null ? List.of()
				: input.toolCatalogueEntries();
		Object selectorValue = targetNode.get("tool");
		Map<String, Object> selector = selectorValue instanceof Map<?, ?> map ? asMap(map) : null;
		ToolCatalogueEntry selected = ToolCatalogue
			.resolveToolEntry(entries, selector, pyOrEmpty(targetNode.get("purpose")))
			.orElse(null);
		if (selected != null) {
			return input.templates().toolBuilderContextSection(selected, pyOrEmpty(targetNode.get("node_type")));
		}
		return input.templates().nodeBuilderToolCatalogueSection(input.toolCatalogueText());
	}

	/** 不修改原映射的 {@code Map<?,?>} 视图转换。 */
	private static Map<String, Object> asMap(Map<?, ?> map) {
		Map<String, Object> copy = new LinkedHashMap<>();
		for (Map.Entry<?, ?> entry : map.entrySet()) {
			copy.put(String.valueOf(entry.getKey()), entry.getValue());
		}
		return copy;
	}

	/**
	 * 该类型码是否属于 admin 词表——admin 附加 config 检查的闸门。
	 *
	 * <p>
	 * admin 词表里的类型才按 admin 方言校验（包装键、{@code node_param} 未知键、容器的 {@code block}）；
	 * Dify 的类型码（小写，如 {@code llm} / {@code start}）不在词表里，Dify 模式因此保持源码的结构检查，
	 * 不会把 admin 的键表套到 Dify 配置上。
	 */
	private static boolean adminDialect(String nodeType) {
		return AdminNodeTypes.fromCode(nodeType).isPresent();
	}

	/** 取消全部未完成的任务（排队的不再运行，进行中的不受影响）：Dify 的 {@code pending.cancel()} 循环。 */
	private static void cancelAll(Map<Future<Map<String, Object>>, String> futures) {
		for (Future<Map<String, Object>> future : futures.keySet()) {
			future.cancel(false);
		}
	}

	/** 自建的固定大小线程池：线程名带 Dify 的 {@code workflow-node-builder} 前缀。 */
	private static ExecutorService newFixedThreadPool(int workers) {
		AtomicInteger seq = new AtomicInteger();
		return Executors.newFixedThreadPool(workers, runnable -> {
			Thread thread = new Thread(runnable);
			thread.setName(THREAD_NAME_PREFIX + "-" + seq.incrementAndGet());
			return thread;
		});
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> castConfig(Map<String, Object> parsed) {
		return (Map<String, Object>) parsed.get("config");
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> castMap(Object value) {
		return value instanceof Map ? (Map<String, Object>) value : null;
	}

	/**
	 * Python 的 {@code a or ""} 后接 {@code str()}：falsy 归空串，truthy 转 {@link #pyStr}（计划节点的
	 * id / type / label / purpose 都这样取）。
	 */
	private static String pyOrEmpty(Object value) {
		return pyStr(truthy(value) ? value : "");
	}

	/** Python 的 {@code str(x)} 近似：{@code null} → 空串，Boolean → True / False，其余 {@link String#valueOf}。 */
	private static String pyStr(Object value) {
		if (value == null) {
			return "";
		}
		if (value instanceof String text) {
			return text;
		}
		if (value instanceof Boolean flag) {
			return flag ? "True" : "False";
		}
		return String.valueOf(value);
	}

	/** Python 的 truthiness（计划节点字段处理到的形状）：{@code null} / 空串 / 数值 0 / 空集合为假。 */
	private static boolean truthy(Object value) {
		if (value == null || Boolean.FALSE.equals(value)) {
			return false;
		}
		if (value instanceof String text) {
			return !text.isEmpty();
		}
		if (value instanceof Map<?, ?> map) {
			return !map.isEmpty();
		}
		if (value instanceof List<?> list) {
			return !list.isEmpty();
		}
		if (value instanceof Number number) {
			return number.doubleValue() != 0.0;
		}
		return true;
	}

}
