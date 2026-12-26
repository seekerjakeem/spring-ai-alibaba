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

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.alibaba.cloud.ai.studio.generator.generator.builder.NodeBuilderStage;
import com.alibaba.cloud.ai.studio.generator.generator.catalog.CatalogueRouting;
import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogue;
import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogueEntry;
import com.alibaba.cloud.ai.studio.generator.generator.graph.GraphAssembler;
import com.alibaba.cloud.ai.studio.generator.generator.graph.GraphPostprocessor;
import com.alibaba.cloud.ai.studio.generator.generator.graph.PyRepr;
import com.alibaba.cloud.ai.studio.generator.generator.graph.StructureValidator;
import com.alibaba.cloud.ai.studio.generator.generator.graph.ToolHydrator;
import com.alibaba.cloud.ai.studio.generator.generator.graph.ValidationContext;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.LlmInvoker;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.StageJsonException;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.StageSchemaException;
import com.alibaba.cloud.ai.studio.generator.generator.planner.PlannerStage;
import com.alibaba.cloud.ai.studio.generator.generator.planner.PlanParsing;
import com.alibaba.cloud.ai.studio.generator.generator.prompts.OutputContracts;
import com.alibaba.cloud.ai.studio.generator.generator.text.PyText;

/**
 * 自然语言 → 工作流图的完整生成流水线——Dify {@code WorkflowGenerator.generate_workflow_graph}
 * 的 Java 装配（runner.py:602-686 阻塞入口与 runner.py:732-914 {@code _iter_generation_events}
 * 事件核心）：Planner → 并行 Builder → 工具水合 → 后处理 → 结构校验，串成一条链。
 *
 * <p>{@link #generate} 返回惰性事件流（{@code generate_workflow_graph_stream} 的对应物）：
 * Planner 出了非空计划后先发 {@link GenerationEvent.Plan}，再跑较慢的构建器，恒以一个
 * {@link GenerationEvent.Result} 收尾；Planner / 空计划 / 构建器失败时只发 {@link GenerationEvent.Result}。
 * {@link #generateResult} 只取最后一个 result 信封（上游非流式入口的消费方式）。
 *
 * <p>admin 适配：单模式（恒 workflow，上游的 {@code mode} / {@code _resolve_generation_mode} 不移植）；
 * 无 refine（{@code current_graph} 不移植）；目录 {@code null} 是"无目录"哨兵，关闭工具路由与目录校验；
 * 结果图的 {@code global_config} 缺失时补默认值（admin 配置导出形状）。上游控制器层的边界守卫
 * （generator.py:558-583）收进流水线入口，先于任何模型调用。
 */
public final class WorkflowGenerator {

	private static final Logger LOGGER = Logger.getLogger(WorkflowGenerator.class.getName());

	/**
	 * Dify：{@code logger.info("Workflow generator: node builders completed nodes=%s elapsed_ms=%.1f", …)}
	 * （runner.py:872-876）。
	 */
	private static final String BUILDERS_COMPLETED_LOG = "Workflow generator: node builders completed nodes=%s elapsed_ms=%.1f";

	/**
	 * Dify：{@code logger.exception("Workflow generator: %s step failed", stage.lower())}（runner.py:941）——
	 * {@code logger.exception} 是 ERROR 级别并带栈。
	 */
	private static final String STAGE_FAILED_LOG = "Workflow generator: %s step failed";

	/**
	 * Dify：{@code logger.warning("Workflow generator: structural validation failed: %s", structural_errors)}
	 * （runner.py:911）。
	 */
	private static final String STRUCTURAL_VALIDATION_FAILED_LOG = "Workflow generator: structural validation failed: %s";

	private WorkflowGenerator() {
	}

	/**
	 * 跑完整条流水线，只保留最终 result 信封——{@code generate_workflow_graph}（runner.py:602-686）。
	 * 事件流恒以恰好一个 result 收尾；这个兜底只防将来的重构忘了发（上游同款注释）。
	 * @param request 生成请求
	 * @return 结果信封；任何失败时 {@code config} 是空骨架、{@code errors} 带机器可读码
	 */
	public static GenerateResult generateResult(GenerationRequest request) {
		GenerateResult result = null;
		for (Iterator<GenerationEvent> events = generate(request); events.hasNext();) {
			GenerationEvent event = events.next();
			if (event instanceof GenerationEvent.Result envelope) {
				result = envelope.result();
			}
		}
		return result != null ? result : GenerateResult.empty();
	}

	/**
	 * 跑完整条流水线并逐事件产出——{@code _iter_generation_events}（runner.py:732-914）。
	 * <p>惰性推进：Planner 成功且计划非空时，{@link GenerationEvent.Plan} 在构建器启动前就可被消费，
	 * 之后才发生构建器的模型调用；阻塞式 {@link #generateResult} 与本流共享同一条流水线，行为一致。
	 * @param request 生成请求
	 * @return 事件迭代器（至多一个 plan + 恰好一个 result）
	 */
	public static Iterator<GenerationEvent> generate(GenerationRequest request) {
		return new PipelineIterator(request);
	}

	/** 段执行结果：成功带值、失败带一条信封错误（上游 {@code _run_stage} 的 {@code (result, err)} 二元组）。 */
	private record StageOutcome<T>(T value, GenerateError error) {

		static <T> StageOutcome<T> value(T value) {
			return new StageOutcome<>(value, null);
		}

		static <T> StageOutcome<T> error(GenerateError error) {
			return new StageOutcome<>(null, error);
		}
	}

	/** 函数式：一段可抛异常的工作（{@code _run_stage} 的 {@code run} 参数）。 */
	@FunctionalInterface
	private interface StageCallable<T> {

		T run() throws Exception;
	}

	/**
	 * 执行一段流水线并把异常翻译成信封错误——{@code _run_stage}（runner.py:916-942）。
	 * 阶段 JSON / schema 异常映射到各自专属码，其余异常一律映射 {@link ErrorCode#MODEL_ERROR}
	 * （LLM 调用本身炸了——鉴权、配额、网络——调用方通常按重试提示处理）。
	 *
	 * <p>
	 * 两条日志与上游同款：阶段错误记 WARNING，只带异常自己的消息（阶段异常的消息可能含<b>出错条目</b>的 repr，
	 * 如 {@code duplicate node id: 'node1'}——与上游 runner.py:1329-1350 同款；解析失败那条只记异常类名，
	 * 响应原文不进日志）；其它异常带栈记 SEVERE。
	 * @param stage 阶段名（{@code "Planner"} / {@code "Builder"}），只进日志
	 * @param failureFallbackMessage 其它异常的信封 detail 前缀
	 * @param run 这一段要做的事
	 * @param <T> 这一段的产物类型
	 * @return 成功带值、失败带一条信封错误
	 */
	private static <T> StageOutcome<T> runStage(String stage, String failureFallbackMessage, StageCallable<T> run) {
		try {
			return StageOutcome.value(run.run());
		}
		catch (StageJsonException | StageSchemaException e) {
			LOGGER.warning("Workflow generator: " + e.getMessage());
			return StageOutcome.error(GenerateError.of(LlmInvoker.stageErrorToEnvelopeCode(e), e.getMessage()));
		}
		catch (Exception e) {
			// Python 的 f"…: {e}" 对没有消息的异常拼出空串（str(e) == ""），不带类名
			String cause = e.getMessage() == null ? "" : e.getMessage();
			LOGGER.log(Level.SEVERE, String.format(STAGE_FAILED_LOG, stage.toLowerCase(Locale.ROOT)), e);
			return StageOutcome.error(GenerateError.of(ErrorCode.MODEL_ERROR, failureFallbackMessage + ": " + cause));
		}
	}

	private static String orEmpty(String value) {
		return value == null ? "" : value;
	}

	/**
	 * 惰性推进的流水线迭代器：每个 {@code next()} 只把流水线推进到下一个事件可见为止——
	 * plan 事件先于构建器的模型调用落地。
	 */
	private static final class PipelineIterator implements Iterator<GenerationEvent> {

		private final GenerationRequest request;

		private final Deque<GenerationEvent> ready = new ArrayDeque<>();

		private Stage stage = Stage.GUARD;

		// —— 段间传递的中间产物 ——
		private List<ToolCatalogueEntry> catalogue = List.of();

		private String catalogueText = "";

		private Map<String, Object> plan;

		private List<Map<String, Object>> planNodes;

		private List<Map<String, Object>> planEdges;

		private List<Map<String, Object>> startInputs;

		private Map<String, List<String>> nodeOutputs;

		private Map<String, Map<String, Map<String, String>>> nodeOutputContracts;

		private Map<String, Object> graph;

		private enum Stage {
			GUARD, CATALOGUE, PLANNER, PLAN, BUILDER, FINISH, DONE
		}

		PipelineIterator(GenerationRequest request) {
			this.request = request;
		}

		@Override
		public boolean hasNext() {
			fill();
			return !ready.isEmpty();
		}

		@Override
		public GenerationEvent next() {
			fill();
			if (ready.isEmpty()) {
				throw new NoSuchElementException();
			}
			return ready.poll();
		}

		private void failWith(List<GenerateError> errors) {
			ready.add(new GenerationEvent.Result(GenerateResult.empty().withErrors(errors)));
			stage = Stage.DONE;
		}

		/**
		 * 边界守卫拒绝。上游这一支在控制器里直接拼响应（generator.py:566-582），信封的 {@code error} <b>不是</b>
		 * 各条 {@code detail} 的拼接：超长时是 {@link BoundaryGuard#TOO_LONG_ERROR}；空指令时两句相同。
		 */
		private void rejectByGuard(GenerateError violation) {
			String error = violation.code() == ErrorCode.INSTRUCTION_TOO_LONG ? BoundaryGuard.TOO_LONG_ERROR
					: violation.detail();
			ready.add(new GenerationEvent.Result(
					new GenerateResult(GenerateResult.emptyConfig(), "", "", "", error, List.of(violation))));
			stage = Stage.DONE;
		}

		private void fill() {
			while (ready.isEmpty() && stage != Stage.DONE) {
				switch (stage) {
					case GUARD -> {
						stage = Stage.CATALOGUE;
						// admin 适配：上游在控制器层做的边界守卫（generator.py:558-583），任何模型调用之前。
						Optional<GenerateError> violation = BoundaryGuard.check(request.instruction(),
								request.idealOutput());
						if (violation.isPresent()) {
							rejectByGuard(violation.get());
						}
					}
					case CATALOGUE -> {
						stage = Stage.PLANNER;
						// full_tool_catalogue_entries（runner.py:762）：null 哨兵在此折叠成空列表，
						// 但"是否校验目录"仍看原始 null（见 validationContext）。
						catalogue = request.toolCatalogueEntries() == null ? List.of() : request.toolCatalogueEntries();
						catalogueText = CatalogueRouting.resolvePromptToolCatalogue(request);
					}
					case PLANNER -> {
						stage = Stage.PLAN;
						StageOutcome<Map<String, Object>> outcome = runStage("Planner", "Failed to plan workflow",
								() -> PlannerStage.runPlanner(new PlannerStage.PlannerInput(request.instruction(),
										orEmpty(request.idealOutput()), catalogueText, request.knowledgeBases(),
										request.replyLanguage(), request.llm(), request.modelParameters(),
										request.modelMaxTokens(), request.engine(), request.templates(),
										request.sleeper())));
						if (outcome.error() != null) {
							failWith(List.of(outcome.error()));
						}
						else {
							plan = outcome.value();
						}
					}
					case PLAN -> {
						stage = Stage.BUILDER;
						planNodes = PlanParsing.planNodes(plan);
						if (planNodes.isEmpty()) {
							failWith(List.of(GenerateError.of(ErrorCode.EMPTY_PLAN, "Planner returned no nodes")));
							continue;
						}
						List<GenerateError> selectionErrors = PlanParsing.plannedToolSelectorErrors(planNodes,
								catalogue, request.engine().toolNodeTypes());
						if (!selectionErrors.isEmpty()) {
							failWith(selectionErrors);
							continue;
						}
						planEdges = PlanParsing.planEdges(plan);
						startInputs = PlanParsing.startInputs(plan);
						nodeOutputs = PlanParsing.parseNodeOutputs(plan.get("node_outputs"), planNodes,
								request.engine());
						nodeOutputContracts = OutputContracts.normalizeOutputContracts(plan.get("node_output_contracts"),
								nodeOutputs, planNodes);
						// 流里第一个可见事件：先发高层计划，再启动较慢的构建器（非流式调用方忽略它）。
						ready.add(new GenerationEvent.Plan(PlanParsing.buildPlanEvent(plan, planNodes, startInputs)));
					}
					case BUILDER -> {
						stage = Stage.FINISH;
						// builder_started_at（runner.py:844）：构建器启动前计时。完成日志（:872-876）在 _run_stage 返回后
						// 无条件记——构建器失败也记，先于失败分支。
						long builderStartedAt = System.nanoTime();
						StageOutcome<Map<String, Object>> outcome = runStage("Builder", "Failed to build workflow graph",
								() -> {
							Map<String, Map<String, Object>> configsById = NodeBuilderStage.runParallelNodeBuilders(
									new NodeBuilderStage.BuilderInput(request.llm(), request.modelParameters(),
											request.selectedModel().provider(), request.selectedModel().modelId(),
											request.selectedModel().mode(), request.instruction(),
											orEmpty(request.idealOutput()), planNodes, planEdges, catalogueText, catalogue,
											request.knowledgeBases(), startInputs, nodeOutputs, nodeOutputContracts,
											request.replyLanguage(), request.engine(), request.templates(),
											request.sleeper(), request.nodeBuilderExecutor(),
											request.nodeBuilderMaxWorkers()));
							return GraphAssembler.assemble(planNodes, planEdges, configsById, request.engine());
						});
						// %.1f 固定用点号（Python 的浮点格式化不看 locale）
						LOGGER.info(String.format(Locale.ROOT, BUILDERS_COMPLETED_LOG, planNodes.size(),
								(System.nanoTime() - builderStartedAt) / 1_000_000.0));
						if (outcome.error() != null) {
							failWith(List.of(outcome.error()));
						}
						else {
							graph = outcome.value();
						}
					}
					case FINISH -> {
						stage = Stage.DONE;
						// 3. POSTPROC + VALIDATE：水合在 _run_stage 之外（runner.py:886-891 同款）——
						// 它的前置检查在计划事件之前已跑过，这里不可能失败。
						ToolHydrator.hydrate(graph, planNodes, catalogue, request.engine().toolNodeTypes());
						graph = GraphPostprocessor.postprocess(graph, request.engine());
						ready.add(new GenerationEvent.Result(envelope()));
					}
					case DONE -> {
						// 流已耗尽
					}
				}
			}
		}

		/** 结果信封：导出形状的配置 + Planner 元数据 + 结构校验错误（runner.py:885-914）。 */
		private GenerateResult envelope() {
			Map<String, Object> config = request.engine().serialize(graph);
			if (!(config.get("global_config") instanceof Map)) {
				config.put("global_config", GenerateResult.defaultGlobalConfig());
			}
			String message = plan.get("description") instanceof String text ? text : "";
			String appName = plan.get("app_name") instanceof String text && !text.isEmpty() ? PyText.strip(text) : "";
			String icon = plan.get("icon") instanceof String text && !text.isEmpty() ? PyText.strip(text) : "";
			GenerateResult result = new GenerateResult(config, appName, icon, message, "", List.of());
			// 最后的结构校验：start/end 形状不对、容器拓扑断裂、工具幻觉、引用指向不存在的输出时封闭失败；
			// 仍然带回整张图，调用方可以调试或抢救（runner.py:905-913）。
			List<GenerateError> structuralErrors = StructureValidator.validate(graph, request.engine(),
					validationContext());
			if (structuralErrors.isEmpty()) {
				return result;
			}
			// Dify 的 %s 吃的是 list[dict] 的 repr；code 是 StrEnum 成员，repr 是 <EnumName.VALUE: 'VALUE'>
			// （CPython 3.12.13 / 3.15.2 实测一致，上游要求 ~=3.13.0）
			LOGGER.warning(String.format(STRUCTURAL_VALIDATION_FAILED_LOG, reprStructuralErrors(structuralErrors)));
			return result.withErrors(structuralErrors);
		}

		/**
		 * 结构校验错误列表的 Python {@code repr}——{@code _err} 的键序是 {@code code, detail, node_id}（node_id
		 * 只在设置时出现），{@code code} 是 {@code StrEnum} 成员（runner.py:302-307 与
		 * {@code types.py:33 WorkflowGenerateErrorCode(StrEnum)}）。整句供结构校验失败的 WARNING 用。
		 */
		private static String reprStructuralErrors(List<GenerateError> errors) {
			StringBuilder out = new StringBuilder("[");
			boolean first = true;
			for (GenerateError error : errors) {
				if (!first) {
					out.append(", ");
				}
				first = false;
				out.append("{'code': <WorkflowGenerateErrorCode.").append(error.code().name()).append(": '")
						.append(error.code().name()).append("'>, 'detail': ").append(PyRepr.repr(error.detail()));
				if (error.nodeId() != null) {
					out.append(", 'node_id': ").append(PyRepr.repr(error.nodeId()));
				}
				out.append('}');
			}
			return out.append(']').toString();
		}

		/**
		 * 校验上下文由请求里的目录构造：目录 {@code null} → {@code installedTools = null}（关闭工具校验，
		 * 上游 {@code installed_tools=None} 的哨兵语义）；知识库同理；模型键来自选定的模型。
		 */
		private ValidationContext validationContext() {
			Set<String> installedTools = request.toolCatalogueEntries() == null ? null
					: ToolCatalogue.installedToolKeys(catalogue);
			Set<String> knowledgeBaseIds = request.knowledgeBases() == null ? null : knowledgeBaseIds();
			ModelSelection selected = request.selectedModel();
			Set<String> modelKeys = selected == null ? null : Set.of(selected.provider() + "/" + selected.modelId());
			return new ValidationContext(installedTools, knowledgeBaseIds, modelKeys);
		}

		private Set<String> knowledgeBaseIds() {
			Set<String> ids = new LinkedHashSet<>();
			for (Map<String, Object> knowledgeBase : request.knowledgeBases()) {
				if (knowledgeBase.get("kb_id") instanceof String id) {
					ids.add(id);
				}
			}
			return ids;
		}

	}

}
