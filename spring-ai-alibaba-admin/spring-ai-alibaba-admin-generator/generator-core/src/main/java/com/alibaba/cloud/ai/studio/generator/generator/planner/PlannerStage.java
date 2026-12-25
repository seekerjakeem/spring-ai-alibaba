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
package com.alibaba.cloud.ai.studio.generator.generator.planner;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;
import com.alibaba.cloud.ai.studio.generator.generator.graph.PyRepr;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.LlmInvoker;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.ParamClamp;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.StageSchemaException;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.Sleeper;
import com.alibaba.cloud.ai.studio.generator.generator.prompts.PromptFormatting;
import com.alibaba.cloud.ai.studio.generator.generator.prompts.PromptTemplates;
import com.alibaba.cloud.ai.studio.generator.generator.prompts.ReplyLanguage;
import com.alibaba.cloud.ai.studio.generator.generator.text.PyText;
import com.alibaba.cloud.ai.studio.generator.llm.LlmClient;

/**
 * Planner 阶段：拼 system + user 消息 → 调模型并解析 JSON → schema 校验 → 失败在原消息后追加一条纠正消息重试一次
 * （对应 Dify 的 {@code _run_planner}）。模式照 Dify，内容按引擎适配：标记类型的词表取
 * {@link WorkflowEngine#generatorOwnedMarkerTypes()}，消息措辞经 {@link PromptTemplates} 注入，
 * 不写死任何一方的类型名。
 *
 * <p>
 * 与 Dify 的两处结构差异（admin 侧适配，见控制者补充 B 节）：Dify 的 user 提示词以 {@code # Mode} 段起头并可带
 * 既有图段，admin 单模式、不改既有图，两段都删去；Dify 的 system 在角色提示词后拼
 * {@code native_constant_output_system_rules()}，admin 的模板已含全部共享规则，只拼回复语言段。
 *
 * <p>
 * {@link #validatePlannerSchema} 是 Planner 输出的结构契约，逐句对应 Dify 的 {@code _validate_planner_schema}
 * （{@code runner.py:1318-1352}）。只校验下游 node builder 真正依赖的东西：每个节点是对象、{@code node_type}
 * 是真值、{@code id} 是非空且唯一的字符串；边非空且两端都引用已声明的节点。
 *
 * <p>
 * <b>与 Dify 的唯一有意差别</b>是生成器拥有的标记类型：Dify 检查 {@code ("iteration-start", "loop-start")}，
 * 本模块按设计文档 §9.1 换成 admin 的四个标记 {@code IteratorStart / IteratorEnd / ParallelStart / ParallelEnd}
 * （由 {@link WorkflowEngine#generatorOwnedMarkerTypes()} 给出；生成器负责合成容器标记，Planner 手写的一律拒绝）。
 * 其余逐句照搬，三处容易被"顺手改好"而改错的地方：
 *
 * <ul>
 * <li>{@code node_type} 只做 <b>Python 真值</b>判断（{@code not node_type}）：数字 {@code 123}、全空格的
 * 字符串 {@code "   "}、非空列表都是真值，都算合法；只有 {@code None} / {@code ""} / {@code 0} / {@code false} /
 * 空列表 / 空对象才算缺失。<b>不能</b>改成"必须是非空字符串"。</li>
 * <li>{@code not isinstance(edge, dict)} 是单独一支（{@code malformed edge entry}），排在 source/target
 * 检查之前，不能并进下一条文案。</li>
 * <li>{@code id} 的空白判定是 Python 的 {@code str.strip()}（走 {@link PyText#strip}，空白集含不换行空格
 * U+00A0），不是 {@link String#isBlank()}：实测 {@code id} 为纯 U+00A0 在原版会被拒。</li>
 * </ul>
 *
 * <p>
 * 错误文案里的 {@code {node!r}} / {@code {node_id!r}} / {@code {edge!r}} 一律走 {@link PyRepr}
 * （Python {@code repr} 的字节），因为它们既进结果信封的 {@code detail}（用户看），也进纠正消息的
 * {@code detail}（模型看）；{@link StageSchemaException} 负责拼 {@code "Planner schema invalid: "} 前缀。
 *
 * <p>
 * 校验返回的永远是<b>同一个对象</b>（不是副本），节点为空时也提前返回同一个对象、连 edges 都不查
 * （空计划由上层报 {@code EMPTY_PLAN}）。
 *
 * @see com.alibaba.cloud.ai.studio.generator.generator.invoke.LlmInvoker（瞬态重试与一次纠正重试的共用层）
 * @see dify/api/services/workflow_generation/runner.py:1255-1315 _run_planner
 * @see dify/api/services/workflow_generation/runner.py:1318-1352 _validate_planner_schema
 * @see dify/api/services/workflow_generation/runner.py:255-259 _PLANNER_SCHEMA_RETRY_HINT
 */
public final class PlannerStage {

	/** 日志用 {@code java.util.logging}，句子沿用 Dify（设计文档 §14）。 */
	private static final Logger LOGGER = Logger.getLogger(PlannerStage.class.getName());

	/** Dify 的 {@code logger.info("Workflow generator: planner schema invalid; retrying once")}（小写 planner，照原文）。 */
	private static final String SCHEMA_RETRY_LOG = "Workflow generator: planner schema invalid; retrying once";

	/**
	 * schema 校验失败后，第二次（也是最后一次）尝试时追加在原消息之后的 user 纠正消息：Dify 的
	 * {@code _PLANNER_SCHEMA_RETRY_HINT}（runner.py:255-259）原文。保持简短——完整的规范已经在原来的 system
	 * 消息里，这里是一句纠正提示，不是重述规范。
	 * @see runner.py:255-259 _PLANNER_SCHEMA_RETRY_HINT
	 */
	public static final String SCHEMA_RETRY_HINT = "Your plan did not match the required topology schema. "
			+ "Return the complete plan again with a unique non-empty id on every node and a non-empty edges array "
			+ "whose source and target reference those ids. Return ONLY the JSON object.";

	private PlannerStage() {
	}

	/**
	 * Planner 阶段的一次输入：用户指令、可选的理想输出与工具目录文本、知识库清单，加上调用要素
	 * （模型客户端、参数与 {@code max_tokens} 上限、引擎事实、提示词文本来源、退避等待）。
	 *
	 * @param instruction 用户指令（拼提示词时按 Python {@code str.strip} 去首尾空白）
	 * @param idealOutput 理想输出；空白（按 {@code str.strip}）时不出这一段
	 * @param toolCatalogueText 已安装工具的目录文本（{@code ToolCatalogue.formatToolCatalogue} 的产物）；空白时不出这一段
	 * @param knowledgeBases 可用知识库的描述列表（admin 侧专用段）；空表时不出这一段
	 * @param replyLanguage 会话回复语言（BCP-47）；{@code null} / 空串时 system 不追加语言段
	 * @param llm 模型客户端；只拼提示词的用例可为 {@code null}
	 * @param modelParameters 调用方给的模型参数（进 {@link ParamClamp#clampForPlanner}）
	 * @param modelMaxTokens 模型公开的 {@code max_tokens} 上限；不可用时为 {@code null}
	 * @param engine 引擎事实（标记类型词表等）
	 * @param templates 提示词文本来源
	 * @param sleeper 退避等待；{@code null} 视为 {@link Sleeper#DEFAULT}
	 * @see runner.py:1255-1264 _run_planner 的入参
	 */
	public record PlannerInput(String instruction, String idealOutput, String toolCatalogueText,
			List<Map<String, Object>> knowledgeBases, String replyLanguage, LlmClient llm,
			Map<String, Object> modelParameters, Long modelMaxTokens, WorkflowEngine engine, PromptTemplates templates,
			Sleeper sleeper) {
	}

	/**
	 * Planner 的两条消息：system（角色提示词 + 回复语言段）与 user（指令 → 理想输出 → 工具目录 → 知识库 →
	 * {@code Return the JSON plan now.}）。
	 *
	 * <p>
	 * 段落版式照 Dify 的 {@code PLANNER_USER_PROMPT}：各段自带尾部的两个换行，段与段直接相连，
	 * 收尾一行紧跟在最后一段之后；空段（空白输入、空目录、空知识库表）整段不出现。admin 适配：没有
	 * {@code # Mode} 段（单模式）与既有图段（不 amend 既有图）。
	 *
	 * @param input 阶段输入
	 * @return 两条消息的定长列表（system 在前、user 在后）
	 * @see runner.py:1259-1270 _run_planner 的 user_prompt 与 messages
	 * @see dify/api/core/workflow/generator/prompts/planner_prompts.py:207-215 PLANNER_USER_PROMPT
	 */
	public static List<LlmClient.Message> plannerMessages(PlannerInput input) {
		String system = input.templates().plannerSystemPrompt() + "\n\n" + ReplyLanguage.instruction(input.replyLanguage());
		StringBuilder user = new StringBuilder();
		user.append("# User instruction\n\n").append(PyText.strip(input.instruction())).append("\n\n");
		user.append(PromptFormatting.formatIdealOutputSection(input.idealOutput()));
		user.append(input.templates().plannerToolCatalogueSection(input.toolCatalogueText()));
		user.append(input.templates().knowledgeBasesSection(input.knowledgeBases()));
		user.append("Return the JSON plan now.");
		return List.of(LlmClient.Message.system(system), LlmClient.Message.user(user.toString()));
	}

	/**
	 * 跑 Planner 阶段：参数钳制 → 调模型并解析 JSON → schema 校验；校验失败在原消息后追加一条
	 * {@link #SCHEMA_RETRY_HINT} 的 user 消息重试一次、再校验。
	 *
	 * <p>
	 * 为什么只重试一次：每次模型调用都很贵，开放的重试循环会为一个跟不住规范的模型白烧配额（与
	 * {@link LlmInvoker#invokeAndParseJson} 的纠正预算同一理由）。JSON 解析失败由
	 * {@link LlmInvoker#invokeAndParseJson} 内部的一次纠正重试处理；这一层的重试只管 schema 拒绝。
	 *
	 * @param input 阶段输入；{@code llm} 必须可用
	 * @return 通过 schema 校验的 plan（校验返回原对象）
	 * @see runner.py:1255-1315 _run_planner
	 */
	public static Map<String, Object> runPlanner(PlannerInput input) {
		List<LlmClient.Message> messages = plannerMessages(input);
		Map<String, Object> clamped = ParamClamp.clampForPlanner(input.modelParameters(), input.modelMaxTokens());
		Map<String, Object> parsed = LlmInvoker.invokeAndParseJson(input.llm(), messages, clamped, "Planner", null,
				null, input.sleeper());
		try {
			return validatePlannerSchema(parsed, input.engine());
		}
		catch (StageSchemaException e) {
			LOGGER.info(SCHEMA_RETRY_LOG);
		}
		List<LlmClient.Message> retried = new ArrayList<>(messages);
		retried.add(LlmClient.Message.user(SCHEMA_RETRY_HINT));
		Map<String, Object> reparsed = LlmInvoker.invokeAndParseJson(input.llm(), retried, clamped, "Planner", null,
				null, input.sleeper());
		return validatePlannerSchema(reparsed, input.engine());
	}

	/**
	 * 校验 Planner 的 plan JSON，不合法就抛 {@link StageSchemaException}（阶段名固定为 {@code "Planner"}）。
	 *
	 * @param parsed 解析后的 plan（{@code nodes} + {@code edges}）
	 * @param engine 引擎事实；生成器拥有的标记类型取 {@link WorkflowEngine#generatorOwnedMarkerTypes()}
	 * @return 传入的同一个对象（{@code parsed}）
	 * @throws StageSchemaException 缺少 {@code nodes} 数组、节点结构不合法、id 重复，或边不为非空数组、
	 * 结构不合法、引用未知节点
	 * @see runner.py:1318-1352 _validate_planner_schema
	 */
	@SuppressWarnings("unchecked")
	public static Map<String, Object> validatePlannerSchema(Map<String, Object> parsed, WorkflowEngine engine) {
		Object nodesValue = parsed.get("nodes");
		if (!(nodesValue instanceof List)) {
			throw new StageSchemaException("Planner", "missing 'nodes' array");
		}
		List<Object> nodes = (List<Object>) nodesValue;
		// 空 nodes 直接放行，连 edges 都不查（对应原版的 `if not nodes: return parsed`）
		if (nodes.isEmpty()) {
			return parsed;
		}
		Set<String> generatorOwned = engine.generatorOwnedMarkerTypes();
		Set<String> nodeIds = new HashSet<>();
		for (Object nodeValue : nodes) {
			if (!(nodeValue instanceof Map<?, ?> node) || !truthy(node.get("node_type"))) {
				throw new StageSchemaException("Planner", "malformed node entry: " + PyRepr.repr(nodeValue));
			}
			if (generatorOwned.contains(node.get("node_type"))) {
				throw new StageSchemaException("Planner", "container start markers are owned by the generator");
			}
			Object idValue = node.get("id");
			if (!(idValue instanceof String id) || PyText.strip(id).isEmpty()) {
				throw new StageSchemaException("Planner", "node missing non-empty id: " + PyRepr.repr(nodeValue));
			}
			if (!nodeIds.add(id)) {
				throw new StageSchemaException("Planner", "duplicate node id: " + PyRepr.repr(id));
			}
		}
		Object edgesValue = parsed.get("edges");
		if (!(edgesValue instanceof List<?> edges) || edges.isEmpty()) {
			throw new StageSchemaException("Planner", "missing non-empty 'edges' array");
		}
		for (Object edgeValue : edges) {
			if (!(edgeValue instanceof Map<?, ?> edge)) {
				throw new StageSchemaException("Planner", "malformed edge entry: " + PyRepr.repr(edgeValue));
			}
			Object source = edge.get("source");
			Object target = edge.get("target");
			if (!(source instanceof String) || !(target instanceof String)) {
				throw new StageSchemaException("Planner",
						"edge missing source or target: " + PyRepr.repr(edgeValue));
			}
			if (!nodeIds.contains(source) || !nodeIds.contains(target)) {
				throw new StageSchemaException("Planner", "edge references unknown node: " + PyRepr.repr(edgeValue));
			}
		}
		return parsed;
	}

	/**
	 * Python 的真值判断（{@code if not node_type}）：{@code None} / {@code ""} / {@code 0} / {@code 0.0} /
	 * {@code false} / 空列表 / 空对象为假，其余为真。
	 *
	 * <p>
	 * 只覆盖 plan JSON 里可能出现的类型：数值（{@code NaN} 也为真）、字符串、布尔、列表、对象。
	 * {@code Integer / Long / BigInteger} 与 {@code Double} 走数值判断。
	 */
	private static boolean truthy(Object value) {
		if (value == null) {
			return false;
		}
		if (value instanceof Boolean b) {
			return b.booleanValue();
		}
		if (value instanceof String s) {
			return !s.isEmpty();
		}
		if (value instanceof Map<?, ?> m) {
			return !m.isEmpty();
		}
		if (value instanceof List<?> l) {
			return !l.isEmpty();
		}
		if (value instanceof Number n) {
			// Python 里 NaN 也是真值
			return n.doubleValue() != 0.0 || Double.isNaN(n.doubleValue());
		}
		return true;
	}

}
