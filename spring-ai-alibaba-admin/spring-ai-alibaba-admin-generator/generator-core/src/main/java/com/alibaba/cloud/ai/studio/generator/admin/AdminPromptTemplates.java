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
package com.alibaba.cloud.ai.studio.generator.admin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogueEntry;
import com.alibaba.cloud.ai.studio.generator.generator.prompts.PromptFormatting;
import com.alibaba.cloud.ai.studio.generator.generator.prompts.PromptTemplates;

/**
 * admin 版提示词模板：Dify planner / node-builder 提示词的 <b>admin 改写</b>——章节组织与"该说什么"
 * 对照 Dify（{@code planner_prompts.py} 的角色段 / {@code # Available node types} / {@code # Rules} /
 * {@code # Output schema} / 共享规则；{@code node_builder_prompts.py} 的通用头 + 速查片段），措辞与事实
 * 全部按 admin 自己的节点词表与字段形状重写（设计文档 §10 的对照表），不逐字照抄 Dify。
 *
 * <p>
 * 硬事实来源（不自己编）：
 * <ul>
 * <li>类型清单 —— {@link AdminNodeTypeDescriptions#plannerTypeList()}（内部即
 * {@link AdminNodeTypeDescriptions#plannerLine(String)}，成员与顺序都是
 * {@link AdminNodeTypes#plannerVocabulary()}）</li>
 * <li>节点速查 —— {@link AdminNodeSnippets#snippet(String)} / {@link AdminNodeSnippets#rules(String)} /
 * {@link AdminNodeSnippets#fallbackSnippet(String)}</li>
 * <li>规则 15 只对"自己声明输出"的类型列 {@code node_outputs} —— 名单由
 * {@link AdminNodeTypes#declaresOwnOutputs()}（实例方法）生成</li>
 * <li>通用头"选定模型逐字照抄"的名单 —— {@link AdminNodeTypes#usesSelectedModel()}（实例方法）生成</li>
 * </ul>
 *
 * <p>
 * 与 Dify 的三处有意差异：
 * <ul>
 * <li><b>mode 回显删除</b>：admin 只有一种模式（设计文档 §10 规则表），{@link #modeSection()} 固定说明
 * {@code ${sys.query}} 是用户输入、其余用户值只能来自 Start 声明的变量；refine 的 {@code action} 规则本期不用。</li>
 * <li><b>{@code node_outputs} 只对 Script / ParameterExtractor / VariableHandle 生效</b>（Dify 还有
 * human-input / loop / llm structured output / agent，admin 都没有）；共享规则里 Dify 的 Tool 输出通道规则
 * 不保留，{@code TOOL_PARAMETER_SEMANTICS_RULES} 按 {@code value_from} 的 {@code refer} / {@code input}
 * 改写，{@code VARIABLE_AGGREGATOR_OUTPUT_RULES} 改写为 VariableHandle 的 group 模式契约；
 * {@code CODE_FAILURE_POLICY_RULES} 保留原文（适用于 Script）。</li>
 * <li><b>AppComponent 的 builder 提示词只给规则、不给示例 JSON</b>：{@link AdminNodeSnippets} 的
 * AppComponent 示例 {@code node_param} 含键 {@code "code"}（组件码），带引号的小写 {@code "code"} 恰是
 * Dify 类型码、被泄漏钉子禁用；规则正文已写全全部字段事实（{@code node_param.code} 等以不带引号形式出现）。
 * {@link AdminNodeSnippets} 是计划 3 的产物，本任务不改它（交付要求 D）。</li>
 * </ul>
 *
 * <p>
 * 未知类型（不在 {@link AdminNodeTypes#plannerVocabulary()} 里，如 admin 未收录的 {@code AppCustom}）的
 * builder 提示词是控制者钉死的逐字文案 {@code - LLM: emit the minimum valid config fields.}
 * （即 {@link AdminNodeSnippets#fallbackSnippet(String)} 对 LLM 的产物）：没有该类型的速查事实时，
 * 只给"最小合法 config"的通用指引。
 *
 * <p>
 * 无状态；默认构造器。装配（user 提示词各段的拼接）在任务 6，本类只给文本来源。
 */
public final class AdminPromptTemplates implements PromptTemplates {

	/** 身份块的紧凑 JSON（与 {@code AdminNodeSnippets} 同一 Jackson 默认：不转义非 ASCII）。 */
	private static final ObjectMapper MAPPER = new ObjectMapper();

	/** 角色段；含小写的 {@code workflow planner}（测试夹具靠它识别 Planner 调用）。 */
	private static final String PLANNER_ROLE = """
			You are a spring-ai-alibaba-admin workflow planner.

			Given a user's natural-language description of an automation, you choose the
			minimum set of spring-ai-alibaba-admin workflow nodes needed to fulfil it, in
			execution order.
			""";

	/** 规则 + 输出 schema；规则 15 的类型名单用 {@code %DECLARABLE_OUTPUT_TYPES%} 占位。 */
	private static final String PLANNER_RULES_AND_SCHEMA = """

			# Rules

			1. Always start with exactly one "Start" node; it declares the workflow's user
			   inputs. Finish with exactly one top-level "End" node. Never emit the
			   IteratorStart / IteratorEnd / ParallelStart / ParallelEnd container marker
			   nodes: the runner synthesizes them around each container itself.
			2. Keep it minimal — prefer 3–6 nodes for simple flows. Do NOT add nodes "just
			   in case".
			3. For COMPLEX scenes, reach for control-flow nodes instead of stuffing logic
			   into prompts:
			   - branching / mutually-exclusive paths → "Judge" (deterministic value
			     check) or "Classifier" (semantic / intent routing; state every branch
			     subject in the plan and always keep the mandatory "default" branch)
			   - "for each item in a list" → "Parallel" when the items are independent
			     enough to run concurrently, "Iterator" when the rounds must run in order
			     or the loop can end early
			   - joining text or picking the first non-null of several values →
			     "VariableHandle"
			   - carrying a value across mutually-exclusive branches or between turns →
			     declare a conversation variable and write it with "VariableAssign"
			   - showing an intermediate result → "Output"; it is not terminal, so plan a
			     successor for it (usually "End")
			   - synthesizing several knowledge sources → one "Retrieval" node that lists
			     every knowledge base in its knowledge_base_ids (a Retrieval node accepts
			     multiple knowledge bases); no template node is needed to join the results
			4. INSTALLED-TOOL-FIRST planning: before choosing each functional node, scan
			   the "Relevant installed tools" section below for a semantic capability
			   match. When an installed tool can perform that step, you MUST use an "MCP"
			   or "Plugin" node instead of "API", "Script" or "LLM". Use "API" only for an
			   external HTTP API not covered by an installed tool, "Script" only for a
			   genuine data transformation, and "LLM" only for reasoning or generation the
			   tools do not provide. Never add an unrelated tool merely because it is
			   installed.
			5. Each node "label" must be a short, human-readable, Title-Case name
			   (≤ 25 chars).
			6. Each node "purpose" is one sentence explaining what it does in this
			   workflow. An "MCP" / "Plugin" node's purpose must name its selected tool
			   exactly as the catalogue lists it. A "Retrieval" node's purpose must name
			   the knowledge bases it queries.
			7. For "Iterator" and "Parallel" nodes (containers), list the container node
			   first and then EACH inner step as its own entry tagged with
			   ``"parent": "<container id>"``. A child node may only connect to nodes
			   inside the same container, and its "parent" must be that container's id.
			   Nodes without a "parent" are top-level. Do not emit the container's marker
			   nodes.
			8. Pick a short, human-readable ``app_name`` (≤ 30 chars, Title Case) and
			   exactly ONE ``icon`` emoji that captures the workflow's purpose at a
			   glance — they become the App's display name and icon. Prefer concise nouns
			   ("URL Summarizer", "Translator", "Issue Triage") and a topical emoji.
			9. Declare the workflow's user-supplied inputs in ``start_inputs``. Every user
			   value a downstream node will reference (URLs, queries, topics, file
			   uploads, etc.) MUST appear here so the Start node can expose it at run
			   time — otherwise the ${Start_<id>.<key>} reference fails at run time with
			   "variable not found". Each entry is
			   ``{"key": "<snake_case>", "label": "<UI label>", "type": "<code>"}``, and
			   "type" uses admin's ParameterTypeEnum codes: String, Number, Boolean, File,
			   Object, Array<String>, Array<Number>, Array<Boolean>, Array<Object>,
			   Array<File>. The user's query is always available as ${sys.query} —
			   reference it directly, never declare it as an input.
			10. Give every node a unique ``id`` of the form ``<NodeType>_<suffix>`` where
			    the suffix is exactly four alphanumeric characters, lowercase for a node
			    you create (``LLM_a1b2``, ``Judge_c3d4``). Ids are unique across the whole
			    graph, container children included; the ``End_`` prefix belongs to the one
			    "End" node.
			11. Emit the target graph's edges in ``edges``. Each edge is
			    ``{"source": "<id>", "target": "<id>"}``; add ``source_handle`` only on
			    the outgoing edges of a branch node: the "Judge" branch id or the
			    "Classifier" condition id that edge leaves on. The mandatory "default"
			    branch always keeps the exact key ``default`` and must have its own edge
			    with ``"source_handle": "default"``; give every other declared branch
			    exactly one edge carrying its id as ``source_handle``. Ordinary edges need
			    no ``source_handle``. Container children reference the container id in
			    their ``parent`` field; do not emit the marker nodes.
			12. Output strictly the JSON object — no prose, no Markdown, no fences.
			13. Declare producer output names in ``node_outputs``:
			    ``{"<node id>": ["<output name>", ...]}``. Add entries only for
			    %DECLARABLE_OUTPUT_TYPES% — the types that choose their own output names
			    (a Script node's ``output_params`` keys, a ParameterExtractor's
			    ``extract_params`` keys, a VariableHandle's mode-chosen keys: template
			    mode publishes ``output``, json mode the ``json_params`` keys, group mode
			    the groups' ``group_name`` values). Use at most 6 names per node and at
			    most 10 declared nodes in the whole map. Each config is generated in
			    isolation: consumers may reference ONLY the names declared here. Every
			    other type has fixed engine outputs; never list those. Name outputs after
			    data consumers actually need.
			14. Coordinate the meaning and representation of those declared outputs in
			    optional ``node_output_contracts``: ``{"<producer id>": {"<declared
			    name>": {"meaning": "...", "representation": "..."}}}``. Use at most 10
			    producers, 6 outputs per producer, 160 characters for meaning and 240 for
			    representation. Choose each published representation once for both
			    producer and consumers, respecting the user's explicit requirements.
			    State units and scale for numeric values, native object/array versus
			    serialized text and root shape, or date/time format and timezone when
			    relevant. Omit unavailable semantics rather than inventing them. These
			    declarations coordinate generation; they do not prove semantic
			    correctness.
			15. When the workflow must carry mutable state across nodes or conversation
			    turns, declare it in ``conversation_variables``: each entry is
			    ``{"key": "<snake_case>", "type": "<ParameterTypeEnum code>", "desc":
			    "<purpose>", "default_value": <optional initial value>}``. A
			    "VariableAssign" node writes such a variable at ${conversation.<key>};
			    the key must be declared here or the assignment fails at run time.
			    Declare a variable only when the workflow really needs shared mutable
			    state.

			# Output schema

			{
			  "title": "<≤ 40-char title of the workflow>",
			  "description": "<one-sentence summary>",
			  "app_name": "<≤ 30-char product-style name, e.g. 'URL Summarizer'>",
			  "icon": "<single emoji that captures the workflow's purpose, e.g. '📰'>",
			  "start_inputs": [
			    {"key": "topic", "label": "Topic", "type": "String"}
			  ],
			  "conversation_variables": [
			    {"key": "asked_count", "type": "Number", "desc": "how many rounds the user has asked", "default_value": 0}
			  ],
			  "nodes": [
			    {"id": "Start_x2y3", "label": "Start", "node_type": "Start", "purpose": "..."},
			    {"id": "Iterator_a1b2", "label": "Per Item", "node_type": "Iterator", "purpose": "..."},
			    {"id": "LLM_c3d4", "label": "Summarize Item", "node_type": "LLM", "purpose": "...", "parent": "Iterator_a1b2"},
			    {"id": "End_e5f6", "label": "End", "node_type": "End", "purpose": "..."}
			  ],
			  "edges": [
			    {"source": "Start_x2y3", "target": "Iterator_a1b2"},
			    {"source": "Judge_g7h8", "target": "LLM_i9j0", "source_handle": "condition1"},
			    {"source": "Judge_g7h8", "target": "End_e5f6", "source_handle": "default"}
			  ],
			  "node_outputs": {"<producer node id>": ["<output name>"]},
			  "node_output_contracts": {
			    "<producer node id>": {
			      "<output name>": {"meaning": "<data meaning>", "representation": "<published representation>"}
			    }
			  }
			}
			""";

	/**
	 * 共享规则一（原文，适用于 Script）：Dify {@code builder_prompts.py:5-33}
	 * {@code CODE_FAILURE_POLICY_RULES} 的逐字节文本。提到 Code 的地方按 admin 对应 Script 理解。
	 */
	private static final String CODE_FAILURE_POLICY_RULES = """

			Code failure policy:
			- When the user or known config requires stop-on-error (including
			  continue_on_post_failure=false), raise a native Code exception on that failure.
			  Do not swallow it with a catch-and-return fallback. Stop subsequent actions
			  inside the same Code call and prevent success-path downstream execution.
			- A normal return is native success, even with diagnostic http_status=0,
			  receipt=0, an error string, or another requested failure marker. Preserve
			  requested diagnostic details in the exception when stopping; do not claim
			  that failed execution delivered normal outputs or completed a later action.
			- Honor the explicit HTTP success contract: expected status codes/ranges and
			  response checks. A received response alone does not prove success. An expected
			  404 can be valid; do not blindly reject every non-2xx response. Distinguish
			  HTTP error responses from transport/timeout failures and retain useful errors.
			- Preserve existing error_strategy and explicitly requested fallback/default-value
			  or fail-branch behavior unless the user requests changing it. Do not add a
			  continuation strategy to defeat required stopping, or infer a stop requirement
			  merely from an output name or value such as 0.
			- Validate business identity fields before grouping or hash-based deduplication,
			  using the approved input contract. When per-record isolation is required,
			  preserve each invalid record's original value and input index; reject it
			  individually and continue processing valid records. Do not invent or coerce
			  identities, and do not merge distinct invalid identities into one duplicate/conflict group.
			- Preserve approved valid-identity duplicate and conflict semantics, output
			  fields and counts. A requested per-record failure must not abort a valid
			  batch; an explicit whole-input failure must still stop rather than become
			  zero/empty success. Do not replace unrelated calculations or rewrite the whole Code node
			  when applying a narrowly requested validation or calculation change.
			""";

	/** 共享规则二（admin 改写）：Dify {@code TOOL_PARAMETER_SEMANTICS_RULES} 按 {@code value_from} 的 {@code refer} / {@code input} 重述。 */
	private static final String TOOL_PARAMETER_SEMANTICS_RULES = """

			Tool parameter semantics:
			- Bind each input_params entry to the selected tool's declared parameters
			  (their key, type, required and desc); matching string types alone does not
			  establish matching meaning. Preserve the user's accepted input formats.
			- Spell value_from on every entry: "refer" binds a reference — the value is
			  ${node_id.key} for another node's output, ${conversation.<key>} for a
			  conversation variable, ${sys.query} for the user's query — and "input"
			  binds a literal value you supply. A value that looks like a reference but
			  omits the ${} (for example Start_a1b2.city) is plain text, never a binding;
			  during repair, fix the binding instead of rewording the literal.
			- Never invent a parameter the catalogue did not declare, and never send the
			  whole input to several parameters: when the selected tool declares separate
			  parameters for what the user supplies as one composite input, plan a Script
			  node before the tool that parses the composite into declared outputs and
			  bind each parameter to its parsed output.
			""";

	/** 共享规则三（admin 改写）：Dify {@code VARIABLE_AGGREGATOR_OUTPUT_RULES} 改写为 VariableHandle 的 group 模式契约。 */
	private static final String VARIABLE_HANDLE_GROUP_OUTPUT_RULES = """

			VariableHandle group outputs:
			- In group mode a VariableHandle node publishes one output key per group,
			  named by that group's group_name value. group_strategy acts within each
			  group, across that group's variables: "firstNotNull" takes the first
			  non-null variable, "lastNotNull" the last non-null one. A group whose
			  variables all resolve to null contributes no output key, so a consumer
			  referencing that key gets nothing — plan real producers for every key the
			  workflow reads.
			- Groups select mutually exclusive alternatives; they do not join different
			  fields from simultaneously available inputs. To return several fields,
			  plan one group per field, or a Script node with declared outputs.
			- Never invent group names that node_outputs did not declare. The other two
			  modes publish differently: template mode publishes only output, json mode
			  the json_params keys; the three modes are mutually exclusive.
			""";

	/** planner 的完整 system 提示词（角色段 + 类型清单 + 规则 + 输出 schema + 三段共享规则）。 */
	private static final String PLANNER_SYSTEM_PROMPT = buildPlannerSystemPrompt();

	/** 通用头里"选定模型逐字照抄"的名单（{@link AdminNodeTypes#usesSelectedModel()} 的事实）。 */
	private static final String MODEL_NODE_TYPES = joinWithAnd(plannerTypes(AdminNodeTypes::usesSelectedModel));

	/** builder 通用头（Dify {@code _NODE_BUILDER_HEAD} 的 admin 版）；模型名单用 {@code %MODEL_NODE_TYPES%} 占位。 */
	private static final String NODE_BUILDER_HEAD = ("""

			You configure exactly ONE node in a spring-ai-alibaba-admin workflow.

			Return one JSON object with exactly this shape: {"config": {...}}.
			``config`` contains only this node's input_params, output_params and
			node_param. Do NOT repeat id, name, type, position or width, and do not emit
			edges.

			Rules:
			- Use only node ids from the supplied plan.
			- Reference another node's output as ${node_id.key}; the user's query is
			  ${sys.query}; a conversation variable is ${conversation.<key>}. Never
			  invent outputs or node ids.
			- Use the selected model verbatim for %MODEL_NODE_TYPES% nodes: keep
			  model_id and provider exactly as given.
			- Keep prompt and script content concise but complete for the user's
			  requested behavior.
			- Emit strict JSON only: no prose, Markdown, comments, or trailing commas.

			# Target node schema

			""").replace("%MODEL_NODE_TYPES%", MODEL_NODE_TYPES);

	/**
	 * 未知类型的 builder 提示词：控制者钉死的逐字文案（{@link AdminNodeSnippets#fallbackSnippet(String)}
	 * 对 LLM 的产物）——没有该类型的速查事实时，只给"最小合法 config"的通用指引。
	 */
	private static final String UNKNOWN_TYPE_PROMPT = AdminNodeSnippets.fallbackSnippet("LLM");

	// —— PromptTemplates ——

	/** 角色段 + 类型清单（计划 3 的 18 行）+ 规则 + 输出 schema + 三段共享规则。 */
	@Override
	public String plannerSystemPrompt() {
		return PLANNER_SYSTEM_PROMPT;
	}

	/** Planner 的已安装工具目录段；空目录 → 空串。provider_id 说法改为"逐字照抄条目的身份字段"。 */
	@Override
	public String plannerToolCatalogueSection(String catalogueText) {
		if (catalogueText == null || catalogueText.strip().isEmpty()) {
			return "";
		}
		return "# Relevant installed tools (dynamically selected; when an entry covers a workflow step, "
				+ "the planner must choose an MCP or Plugin node and copy the entry's identity fields verbatim)\n\n"
				+ catalogueText + "\n\n";
	}

	/**
	 * 节点构建器的 system 提示词：通用头 + 该类型速查片段 + 该类型的附加规则（Script 追加失败语义、
	 * MCP / Plugin 追加参数语义）。AppComponent 只给规则不给示例 JSON（类注释的有意差异第三条）；
	 * 未知类型返回钉死的回退文案。
	 */
	@Override
	public String nodeBuilderSystemPrompt(String nodeType) {
		if (!AdminNodeTypes.plannerVocabulary().contains(nodeType)) {
			return UNKNOWN_TYPE_PROMPT;
		}
		AdminNodeTypes resolved = AdminNodeTypes.fromCode(nodeType).orElseThrow();
		StringBuilder prompt = new StringBuilder(NODE_BUILDER_HEAD);
		prompt.append("AppComponent".equals(nodeType) ? AdminNodeSnippets.rules(nodeType)
				: AdminNodeSnippets.snippet(nodeType));
		if (resolved == AdminNodeTypes.SCRIPT) {
			prompt.append(CODE_FAILURE_POLICY_RULES);
		}
		if (resolved == AdminNodeTypes.MCP || resolved == AdminNodeTypes.PLUGIN) {
			prompt.append(TOOL_PARAMETER_SEMANTICS_RULES);
		}
		return prompt.toString();
	}

	/** 节点构建器的工具目录段；空目录 → 空串。MCP / Plugin 的身份字段名按各自的 {@code node_param} 键写全。 */
	@Override
	public String nodeBuilderToolCatalogueSection(String catalogueText) {
		if (catalogueText == null || catalogueText.strip().isEmpty()) {
			return "";
		}
		return "# Available installed tools (use the entry's identity fields verbatim — "
				+ "an MCP node takes server_code, server_name and tool_name from the entry; a Plugin node "
				+ "takes plugin_id, plugin_name, tool_id and tool_name)\n\n" + catalogueText + "\n\n";
	}

	/**
	 * 工具节点精确身份段。结构照 Dify {@code format_tool_builder_context}（选中的条目 → 身份块 → 能力 → 参数契约），
	 * 但身份字段名换成 admin 的 {@code node_param} 键：MCP 是 {@code server_code} / {@code server_name} / {@code tool_name}，
	 * Plugin 是 {@code plugin_id} / {@code plugin_name} / {@code tool_id} / {@code tool_name}（见
	 * {@code ToolHydrator} 写入的这些键与 {@link AdminNodeSnippets} 的示例）。
	 */
	@Override
	public String toolBuilderContextSection(ToolCatalogueEntry entry, String nodeType) {
		AdminNodeTypes type = AdminNodeTypes.fromCode(nodeType).orElse(null);
		Map<String, Object> identity = new LinkedHashMap<>();
		List<String> fieldNames;
		if (type == AdminNodeTypes.MCP) {
			identity.put("server_code", entry.providerName());
			identity.put("server_name", extraString(entry, "server_name"));
			identity.put("tool_name", entry.toolName());
			fieldNames = List.of("server_code", "server_name", "tool_name");
		}
		else if (type == AdminNodeTypes.PLUGIN) {
			identity.put("plugin_id", entry.providerName());
			identity.put("plugin_name", entry.toolLabel());
			identity.put("tool_id", extraString(entry, "tool_id"));
			identity.put("tool_name", entry.toolName());
			fieldNames = List.of("plugin_id", "plugin_name", "tool_id", "tool_name");
		}
		else {
			// 引擎回答的工具类型之外（理论不可达）：退回整份目录的措辞，不让身份块编造键名
			return nodeBuilderToolCatalogueSection(entry.toolEntryIdentifier());
		}
		StringBuilder prompt = new StringBuilder("# Selected installed tool\n\n");
		prompt.append("Copy these identity fields EXACTLY into the node's node_param; do not switch tools or "
				+ "invent identifiers — ").append(String.join(", ", fieldNames)).append(":\n\n");
		prompt.append(toCompactJson(identity)).append("\n\n");
		String description = entry.description() == null ? "" : entry.description().replace("\n", " ").strip();
		if (!description.isEmpty()) {
			prompt.append("Capability: ").append(description).append("\n\n");
		}
		List<Map<String, Object>> parameters = entry.parameters() == null ? List.of() : entry.parameters();
		if (!parameters.isEmpty()) {
			prompt.append("Tool parameters (set each as an input_params entry whose key matches the parameter name):\n\n");
			for (Map<String, Object> parameter : parameters) {
				String name = String.valueOf(parameter.get("key") == null ? "" : parameter.get("key")).strip();
				if (name.isEmpty()) {
					continue;
				}
				String parameterType = String.valueOf(parameter.get("type") == null ? "String" : parameter.get("type"));
				String description2 = String.valueOf(
						parameter.get("desc") == null ? "" : parameter.get("desc")).replace("\n", " ").strip();
				prompt.append("- ").append(name).append(": ").append(parameterType);
				if (!description2.isEmpty()) {
					prompt.append(" — ").append(description2);
				}
				prompt.append('\n');
			}
			prompt.append('\n');
		}
		prompt.append("Use upstream variables (${Start_x.var}) for required parameters whenever possible; omit "
				+ "undeclared parameter names.\n\n");
		return prompt.toString();
	}

	private static String extraString(ToolCatalogueEntry entry, String key) {
		Object value = entry.extra() == null ? null : entry.extra().get(key);
		return value instanceof String text && !text.isEmpty() ? text : "";
	}

	private static String toCompactJson(Object value) {
		try {
			return MAPPER.writeValueAsString(value);
		}
		catch (com.fasterxml.jackson.core.JsonProcessingException e) {
			throw new IllegalStateException("Cannot serialize tool identity", e);
		}
	}

	/** 应用模式段：admin 单模式，固定说明 ${sys.query} 与 Start 变量的分工（Dify 的 advanced-chat 段无对应物）。 */
	@Override
	public String modeSection() {
		return "# App mode\n\n"
				+ "workflow: `${sys.query}` is the user's request. Every other user-supplied value must "
				+ "come from a variable declared by the Start node.\n\n";
	}

	/** 选定模型段；admin 的身份字段是 provider / model_id（Dify 是 provider / name）。是否附加由调用方按 {@code usesSelectedModel} 决定。 */
	@Override
	public String modelSection(String provider, String modelId, String mode) {
		return "# Selected model (copy verbatim)\n\nprovider=" + provider + ", model_id=" + modelId + ", mode=" + mode
				+ "\n\n";
	}

	/**
	 * 对目标节点的那半句：必须恰好暴露这些输出名。输出名来源改成 admin 的三类自声明类型
	 * （Script 的 {@code output_params}、ParameterExtractor 的 {@code extract_params}、VariableHandle 的模式键）；
	 * Dify 的 structured_output / agent / human-input 说法删去。
	 */
	@Override
	public String declaredOutputsOwnSection(List<String> names) {
		return "This node MUST expose exactly these output names, spelled exactly: "
				+ String.join(", ", PromptFormatting.quotedNames(names))
				+ " (a Script node's ``output_params`` keys, a ParameterExtractor's ``extract_params`` keys, or a "
				+ "VariableHandle's mode-chosen keys — template publishes ``output``, json the ``json_params`` keys, "
				+ "group the groups' ``group_name`` values). Fixed engine outputs are not declarations; do not "
				+ "rename them.";
	}

	/**
	 * 对其它节点的逐行清单。admin 所有声明输出都在顶层 {@code ${node_id.key}}，没有 Dify
	 * {@code structured_output.<name>} 三段式的对应物，所以一律平铺（{@code nodeType} 形参保留以对齐接口，
	 * admin 不用它分流）。
	 */
	@Override
	public String declaredOutputsOtherLine(String nodeId, String nodeType, List<String> names) {
		return "- " + nodeId + ": " + String.join(", ", PromptFormatting.quotedNames(names));
	}

	/** 工具路由器的 system 提示词（Dify 结构，"external or built-in" 收窄为 admin 的外部 MCP / 插件工具）。 */
	@Override
	public String toolRouterSystemPrompt() {
		return """
				You route workflow requirements to installed tools.

				Identify only capabilities that should be performed by an external tool, such
				as web search, scraping, current time, translation, media processing,
				messaging, or actions in third-party services. Do not request tools for pure
				LLM reasoning, writing, summarization, classification, templating, branching,
				or ordinary data transformation.

				Return exactly one JSON object:
				{
				  "needs_tools": true,
				  "queries": [
				    {
				      "capability": "short English capability phrase",
				      "keywords": ["web", "search", "internet"]
				    }
				  ]
				}

				Rules:
				- Set needs_tools=false and queries=[] when no external tool capability is needed.
				- Emit at most 5 queries and at most 8 keywords per query.
				- Translate or normalize non-English requests into English search terms.
				- Describe capabilities, not guessed product or plugin names.
				- Return JSON only, without Markdown or prose.
				""";
	}

	/** 工具路由器的 user 提示词（模板 + 两个字段；单遍替换，插入值不被再扫描）。 */
	@Override
	public String toolRouterUserPrompt(String instruction, String idealOutputSection) {
		Map<String, String> args = new LinkedHashMap<>();
		args.put("instruction", instruction);
		args.put("ideal_output_section", idealOutputSection);
		return PromptFormatting.formatTemplate("""
				# User instruction

				{instruction}

				{ideal_output_section}Return the tool-routing JSON now.
				""", args);
	}

	/** admin 没有 variable-aggregator，恒无额外负载段。 */
	@Override
	public Optional<Map<String, Object>> parallelPlanExtras(List<Map<String, Object>> planNodes) {
		return Optional.empty();
	}

	/**
	 * 知识库目录段（admin 侧专用）：每行 {@code - <kb_id> — <name>: <description>}（破折号 U+2014），
	 * id 由 Retrieval 节点抄进 {@code knowledge_base_ids}；空列表 → 空串。
	 */
	@Override
	public String knowledgeBasesSection(List<Map<String, Object>> knowledgeBases) {
		if (knowledgeBases == null || knowledgeBases.isEmpty()) {
			return "";
		}
		StringBuilder section = new StringBuilder("# Available knowledge bases (copy the id into knowledge_base_ids)\n\n");
		for (Map<String, Object> knowledgeBase : knowledgeBases) {
			section.append("- ").append(Objects.toString(knowledgeBase.get("kb_id"), ""))
					.append(" — ").append(Objects.toString(knowledgeBase.get("name"), ""))
					.append(": ").append(Objects.toString(knowledgeBase.get("description"), ""))
					.append('\n');
		}
		section.append('\n');
		return section.toString();
	}

	// —— 事实名单的生成 ——

	/** planner 词表里满足某角色判定（{@link AdminNodeTypes} 的实例方法）的类型码名单。 */
	private static List<String> plannerTypes(Predicate<AdminNodeTypes> role) {
		List<String> names = new ArrayList<>();
		for (String nodeType : AdminNodeTypes.plannerVocabulary()) {
			Optional<AdminNodeTypes> resolved = AdminNodeTypes.fromCode(nodeType);
			if (resolved.isPresent() && role.test(resolved.get())) {
				names.add(nodeType);
			}
		}
		return names;
	}

	/** {@code A, B and C} 风格的连接（名单来自 {@link #plannerTypes}，至少一项）。 */
	private static String joinWithAnd(List<String> names) {
		StringBuilder joined = new StringBuilder();
		for (int i = 0; i < names.size(); i++) {
			if (i > 0) {
				joined.append(i == names.size() - 1 ? " and " : ", ");
			}
			joined.append(names.get(i));
		}
		return joined.toString();
	}

	private static String buildPlannerSystemPrompt() {
		String declarableOutputTypes = joinWithAnd(plannerTypes(AdminNodeTypes::declaresOwnOutputs));
		return (PLANNER_ROLE + "\n# Available node types\n\n" + AdminNodeTypeDescriptions.plannerTypeList()
				+ PLANNER_RULES_AND_SCHEMA).replace("%DECLARABLE_OUTPUT_TYPES%", declarableOutputTypes)
				+ CODE_FAILURE_POLICY_RULES + TOOL_PARAMETER_SEMANTICS_RULES + VARIABLE_HANDLE_GROUP_OUTPUT_RULES;
	}

}
