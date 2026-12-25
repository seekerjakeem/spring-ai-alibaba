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
package com.alibaba.cloud.ai.studio.generator.generator.prompts;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogue;
import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogueEntry;
import com.alibaba.cloud.ai.studio.generator.generator.graph.PyRepr;
import com.alibaba.cloud.ai.studio.generator.generator.text.PyText;

/**
 * Dify 提示词常量与引擎事实的<b>逐字节移植</b>，仅用于验证提示词管线的移植，不是产品代码：
 * 本类是 {@link PromptTemplates} 的 Dify 侧实现，{@link DifyPromptTemplatesTest} 把上游
 * {@code test_planner_prompts.py} 的断言逐条搬进来；admin 侧的模板（任务 6 的装配层）给出同一接口的
 * admin 答案。每个常量用 {@code python3 -I} + {@code ast} 从源码取值 {@code repr} 后机械生成文本块，
 * 落盘后与 Python 的 repr 逐字节比对（控制者补充 A 节的做法）。
 *
 * <p>
 * 常量来源（行号是控制者补充的 {@code ast} 实测范围）：
 * <ul>
 * <li>{@code planner_prompts.py} —— {@code PLANNER_SYSTEM_PROMPT} 21-196 与四段规则的 {@code +=}（199-204）</li>
 * <li>{@code builder_prompts.py} —— 四段规则 5-105、{@code _NODE_SNIPPETS} 118-415、
 * {@code get_node_config_snippet} 418-421（移植为 {@link #nodeConfigSnippet}）</li>
 * <li>{@code node_builder_prompts.py} —— {@code _CONTAINER_CONFIG_SNIPPETS} 20-45、
 * {@code _NODE_BUILDER_HEAD} 47-69、{@code NODE_BUILDER_USER_PROMPT} 72-87、
 * {@code get_node_builder_system_prompt} 90-100、{@code format_mode_section} 140-159（workflow 段 155-159）、
 * {@code format_node_outputs_section} 的两半句子 208-216 / 219-229、
 * {@code format_tool_catalogue_section} 240-249、模型段 {@code runner.py:1501-1505}</li>
 * <li>{@code tool_router_prompts.py} —— {@code TOOL_ROUTER_SYSTEM_PROMPT} 8-33、
 * {@code TOOL_ROUTER_USER_PROMPT} 36-41</li>
 * </ul>
 *
 * <h3>未移植项（控制者补充 B 节的清单与理由）</h3>
 * <ul>
 * <li><b>{@code format_mode_section} 的 advanced-chat 分支</b>（140-159 的 if 段；上游
 * {@code TestModeSection::test_advanced_chat_documents_system_variables}，185 行）——接口
 * {@link #modeSection()} 没有 mode 参数（DifyTestEngine 的裁决 D1 同源），Java 单模式返回 workflow 段。</li>
 * <li><b>{@code format_existing_graph_section} 与 {@code TestExistingGraphSection}</b>（199、214 行）——
 * 依赖 refine 模式，refine 不在本计划范围。</li>
 * <li><b>{@code TestNodeSnippetsValidateAgainstTheEngine}</b>（354 的 366/372 两条）——依赖 Dify 引擎的
 * {@code validate_node_config} schema 表；admin 的对应物在计划 3 已有。</li>
 * <li><b>{@code test_runner.py:1509/1526} 的运行时半</b>——并行 builder 计数与事件流断言需要整个 runner，
 * 只把其中关于提示词内容的断言搬进 {@code PromptFormattingTest}。</li>
 * <li><b>上游 164 行测试的 {@code pytest.raises(TypeError)} 子断言</b>——Python 侧防的是给
 * {@code format_parallel_plan} 多传位置参数；Java 多传参数是编译期错误，无运行时对应。</li>
 * </ul>
 *
 * <p>
 * {@link #NODE_BUILDER_USER_PROMPT} 常量供任务 6 的装配层使用（本任务只搬原文，不装配）。
 */
public final class DifyPromptTemplates implements PromptTemplates {

	/** 全局唯一实例（无状态）。 */
	public static final DifyPromptTemplates INSTANCE = new DifyPromptTemplates();

	// —— builder_prompts.py 的四段共享规则（逐字） ——

		// builder_prompts.py:5-33
	public static final String CODE_FAILURE_POLICY_RULES = """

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
		// builder_prompts.py:37-61
	public static final String TOOL_PARAMETER_SEMANTICS_RULES = """

		Tool parameter semantics:
		- Bind each parameter according to the selected action's declared description,
		  type, form and required status. Matching string types alone does not establish
		  matching meaning. A Start text input does not validate or parse its label's
		  advertised format. Preserve the user's accepted input formats.
		- Authorization cannot add undeclared parameters or capabilities. Distinguish
		  missing credentials from unsupported features: never describe an
		  unsupported setting as pending setup or guarantee future support after authentication.
		- When a composite input does not match separate tool parameters, plan a
		  deterministic Code transformation before the installed tool, declare its
		  outputs, and bind each tool parameter to the corresponding parsed output.
		  This is a genuine data transformation, not a replacement for the tool action.
		  Validate the accepted representations and fail on malformed input before the
		  external action; do not duplicate the whole input into multiple parameters.
		  For example, ONLY when the selected GitHub action declares separate owner
		  and repo names, an input accepting owner/repo or a GitHub repository URL
		  needs parsing to those two names; neither parameter receives the whole URL.
		- References are executable bindings: use type "variable" with value
		  ["node_id", "output_name"], or type "mixed" with {{#node_id.output_name#}}.
		  A type "constant" value such as "node1.owner" is literal text, never a
		  reference. Use an existing declared source, not an invented Start field.
		  During repair, fix the binding and any missing upstream transformation;
		  changing the spelling of a reference-like constant does not resolve it.
		""";
		// builder_prompts.py:64-76
	public static final String TOOL_OUTPUT_SEMANTICS_RULES = """

		Native Tool message channels:
		- text concatenates emitted text; files contains emitted files; json is a collection of JSON messages,
		  not automatic JSON parsing of text. When no JSON messages are emitted, json may contain a runtime
		  fallback wrapper such as [{"data": []}]; that is not proof the requested application records are empty.
		- A public output_schema declares provider outputs, not a conversion between these message channels.
		  An absent or unavailable schema establishes no application payload shape or channel. Do not infer
		  that a Tool's json root contains the requested records from its label, name, or matching array type.
		- When the action returns the requested JSON as text, bind text and explicitly JSON-parse it in Code.
		  Validate the consumed root, items and required fields before filtering or aggregating; a valid empty
		  application array remains empty. Never turn missing or malformed expected fields into zero/empty success.
		  Preserve actual provider-declared outputs when present; never invent fields or force every Tool to text.
		""";
		// builder_prompts.py:80-105
	public static final String VARIABLE_AGGREGATOR_OUTPUT_RULES = """

		Native variable-aggregator outputs:
		- An ungrouped aggregator publishes only output: it selects the first available
		  branch value and does not flatten or rename that value's fields into outputs.
		  For an object field use ["<merge-id>", "output", "<field>"] or
		  {{#<merge-id>.output.<field>#}}, never ["<merge-id>", "<field>"].
		- Aggregation selects mutually exclusive branch alternatives; it does not join
		  different fields from simultaneously available inputs. To return several
		  fields, aggregate a declared object and select its nested fields, use one
		  ungrouped aggregator per field, or extract explicitly declared Code outputs.
		- output_type does not convert, parse, or enrich the selected value. Text,
		  including an llm's text or an error message, remains a string; it cannot
		  satisfy nested object selectors even if output_type is set to object.
		  Nested fields require every selected branch to actually produce a declared
		  object containing those fields with compatible types. Otherwise use separate
		  per-field merges or explicit transformations before the merge.
		- Preserve every requested End output across every reachable branch. Plan real
		  producers and branch values for all fields, including intentional empty or
		  null values only where the requested contract allows them. Do not merge only
		  report/error text and invent nested counts, totals, or attachments beneath it.
		  Keep actual native Tool file values on file outputs; text or a filename is
		  not a file. Do not drop requested fields to hide incompatible branch shapes.
		- Existing explicitly configured groups publish group_name.output, not flat
		  group_name values: ["<merge-id>", "<group_name>", "output"]. Do not invent
		  groups or named top-level outputs merely because consumers want those names.
		""";
	// —— planner_prompts.py ——

	/** planner_prompts.py:21-196 的字面量；最终值在 PLANNER_SYSTEM_PROMPT 里接上四段规则。 */
	public static final String PLANNER_SYSTEM_PROMPT_BASE = """
		You are a Dify workflow planner.

		Given a user's natural-language description of an automation, you choose the
		minimum set of Dify workflow nodes needed to fulfil it, in execution order.

		# Available node types

		- "start"               — workflow entry point. Always present. Holds input form variables.
		- "end"                 — workflow exit point (Workflow mode only). Returns variables.
		- "answer"              — chat reply (Advanced Chat mode only). Streams a message.
		- "llm"                 — call an LLM with a prompt.
		- "knowledge-retrieval" — query Dify knowledge bases.
		- "code"                — run a Python/JavaScript snippet.
		- "template-transform"  — Jinja2 string templating.
		- "http-request"        — call an external HTTP API.
		- "tool"                — call a Dify built-in / plugin tool (e.g. web search, time, audio).
		- "agent"               — native New Agent v2, ONLY when a confirmed published
		                          roster Agent ID and snapshot ID are provided in the
		                          instruction. Copy that binding exactly; never invent
		                          an Agent, snapshot, published output schema, or legacy
		                          Agent strategy. Caller output names follow the task.
		- "if-else"             — conditional branch on a value.
		- "iteration"           — run a sub-pipeline over each item of a list (parallel-friendly map).
		- "loop"                — repeat a sub-pipeline until an exit condition is met.
		- "question-classifier" — route to a labelled branch based on free-text intent.
		- "parameter-extractor" — extract structured params from free text using LLM.
		- "document-extractor"  — extract plain text from uploaded files (PDF, Word, PPT,
		                          Markdown, etc.). Feed its "text" output into an "llm" /
		                          "code" node. Requires a "file" or "file-list" input.
		- "variable-aggregator" — merge several branch outputs into one "output" variable;
		                          use after "if-else" / "question-classifier" to rejoin
		                          mutually-exclusive paths before "end" / "answer".
		- "list-operator"       — filter / sort / slice an array variable (e.g. the items
		                          fed into or produced by an "iteration").
		- "assigner"            — update an existing conversation or loop variable.
		- "human-input"         — pause for a person to review, approve, or enter data.

		# Rules

		1. Always start with exactly one "start" node.
		2. End with exactly one "end" (Workflow mode) or "answer" (Advanced Chat mode).
		3. Keep it minimal — prefer 3–6 nodes for simple flows. Do NOT add nodes "just in case".
		4. For COMPLEX scenes, reach for control-flow nodes instead of stuffing logic into
		   prompts:
		   - branching / mutually-exclusive paths → "if-else" (deterministic value check) or
		     "question-classifier" (semantic / intent routing)
		   - "for each item in a list" → "iteration"
		   - "keep going until condition" → "loop"
		   - synthesize multiple independent knowledge sources → one
		     "knowledge-retrieval" node per source, then one "template-transform"
		     node that combines every result, then one "llm" node that consumes the
		     template output as context; the retrievals are parallel inputs to the
		     template, not mutually exclusive branches
		5. INSTALLED-TOOL-FIRST planning: before choosing each functional node, scan the
		   "Relevant installed tools" section below for a semantic capability match. When an installed
		   tool can perform that step, you MUST use a "tool" node instead of "llm",
		   "http-request", or "code". This includes common capabilities such as web search,
		   scraping, time lookup, audio, translation, messaging, and external-service actions.
		   Use "http-request" only for an external API not covered by an installed tool, "code"
		   only for a genuine data transformation, and "llm" only for reasoning or generation
		   the tools do not provide. Never add an unrelated tool merely because it is installed.
		6. Each node "label" must be a short, human-readable, Title-Case name (≤ 25 chars).
		7. Each node "purpose" is one sentence explaining what it does in this workflow.
		   Every "tool" node MUST also include
		   ``"tool": {"provider_id": "<provider>", "tool_name": "<tool>", "provider_type": "<type>"}``, copied
		   exactly from Relevant installed tools (type is builtin unless explicitly api or mcp).
		   Preserve a selected MCP resource's mcp: namespace in its purpose, but never add it to provider_id.
		   Name the same exact tool identifier in its purpose.
		   Example: ``"purpose": "Search the web using google/search."``.
		8. For "iteration" and "loop" nodes (containers), list the container node first
		   and then EACH inner-pipeline step as its own entry tagged with
		   ``"parent": "<container-label>"``. Container children execute in declaration
		   order from the container's auto-generated start node. Example:
		       {"label": "Per Item",  "node_type": "iteration", "purpose": "..."},
		       {"label": "Summarize Item", "node_type": "llm",  "purpose": "...",
		        "parent": "Per Item"},
		       {"label": "Store Item", "node_type": "code", "purpose": "...",
		        "parent": "Per Item"}
		   Nodes without a ``"parent"`` are top-level.
		9. Pick a short, human-readable ``app_name`` (≤ 30 chars, Title Case) and
		   exactly ONE ``icon`` emoji that captures the workflow's purpose at a
		   glance — these are used as the App's display name and icon when the user
		   applies the generation to a brand-new app. Prefer concise nouns
		   ("URL Summarizer", "Translator", "Issue Triage") and a topical emoji
		   (📰 for news/summary, 🌐 for translation, 🐛 for issues, 🎓 for
		   tutoring, 🔎 for search, 🗂️ for routing/classification).
		10. Declare the workflow's user-supplied inputs in ``start_inputs``. Every
		    user value a downstream node will reference (URLs, queries, topics,
		    file uploads, etc.) MUST appear here so the start node can expose it
		    at run time — otherwise the LLM / code / answer node's ``{#start.<var>#}``
		    reference will fail at run time with "variable not found". Each entry
		    is ``{"variable": "<snake_case>", "label": "<UI label>",
		    "type": "text-input" | "paragraph" | "number" | "select" | "file" |
		    "file-list"}``. Use:
		      - "text-input" for short single-line values (URLs, names),
		      - "paragraph" for free-form multi-line text (descriptions, queries),
		      - "number" / "select" / "file" / "file-list" for the obvious cases.
		    In Advanced-Chat mode the ``sys.query`` / ``sys.files`` system
		    variables are automatic — downstream nodes may reference them without
		    a ``start_inputs`` entry. In Workflow mode there is NO automatic
		    variable; everything the user supplies must be in ``start_inputs``.
		11. Give every node a unique runtime-safe ``id`` using only letters, digits,
		    and underscores. In create mode use ``node1``, ``node2``, ... in node-list
		    order. In refine mode preserve the existing id for every retained node.
		12. Emit the target graph's edges in ``edges``. Each edge is
		    ``{"source": "<id>", "target": "<id>"}``; add ``source_handle`` only
		    for branch nodes: if-else case id, question-classifier class id, or
		    human-input action id. Container children reference the container id in
		    their ``parent`` field; do not emit the synthetic iteration/loop start node.
		13. In refine mode add ``action`` to every retained target node:
		    ``"keep"`` when its data config is unchanged, ``"update"`` when the user
		    asked to change its config, and ``"add"`` for a new node. Removed nodes are
		    omitted. Edge-only rewiring does not require changing a node's action.
		14. Output strictly the JSON object — no prose, no Markdown, no code fences.
		15. Echo the app mode in the ``mode`` output field — exactly "workflow" or
		    "advanced-chat". When the ``# Mode`` section says auto, YOU decide:
		    "workflow" for one-shot automations (run once with form inputs, return a
		    result), "advanced-chat" for conversational multi-turn assistants. The
		    terminal node must match the chosen mode (rule 2): "end" for workflow,
		    "answer" for advanced-chat.
		16. Declare producer output names in ``node_outputs``:
		    ``{"<node id>": ["<output name>", ...]}``. Use at most 6 names per node
		    and at most 10 declared nodes in the whole map. Each config is generated
		    in isolation: consumers may reference ONLY the names declared here.
		    Add entries for types choosing their output names: "code" (``outputs``
		    keys), "parameter-extractor" (parameter names), "human-input" (input
		    variable names), "loop" (``loop_variables[].label``), "llm" structured output
		    (schema fields), and native New Agent caller custom ``agent_declared_outputs`` names.
		    Agent custom outputs are top-level variables; do not invent published
		    Agent output schemas or legacy Agent strategy outputs. System ``text``
		    and route-dependent ``switch`` are not custom declarations.
		    Other types have fixed engine outputs; never list those. Name outputs
		    after data consumers actually need. For larger workflows, declare the
		    producers other nodes actually read.
		17. Coordinate the meaning and representation of those declared outputs in
		    optional ``node_output_contracts``: ``{"<producer id>": {"<declared name>":
		    {"meaning": "...", "representation": "..."}}}``. Use at most 10 producers,
		    6 outputs per producer, 160 characters for meaning and 240 for representation.
		    Choose each published representation once for both producer and consumers,
		    respecting the user's explicit requirements. State units and scale for
		    numeric values, native object/array versus serialized text and root shape,
		    or date/time format and timezone when relevant. Separate internal arithmetic
		    from the published output representation. Omit unavailable semantics rather
		    than inventing them. These declarations coordinate generation; they do not
		    prove semantic correctness. Never declare contracts for ``action: "keep"``
		    producers: their retained config is authoritative. Mark a producer update
		    when its representation must change. Other outputs still follow rule 16.

		# Output schema

		{
		  "title": "<≤ 40-char title of the workflow>",
		  "description": "<one-sentence summary>",
		  "mode": "workflow | advanced-chat",
		  "app_name": "<≤ 30-char product-style name, e.g. 'URL Summarizer'>",
		  "icon": "<single emoji that captures the workflow's purpose, e.g. '📰'>",
		  "start_inputs": [
		    {"variable": "url", "label": "URL", "type": "text-input"}
		  ],
		  "nodes": [
		    {"id": "node1", "label": "Start",     "node_type": "start", "purpose": "..."},
		    {"id": "node2", "label": "Summarize", "node_type": "llm",   "purpose": "..."},
		    {"id": "node3", "label": "End",       "node_type": "end",   "purpose": "..."}
		  ],
		  "edges": [
		    {"source": "node1", "target": "node2"},
		    {"source": "node2", "target": "node3"}
		  ],
		  "node_outputs": {"<producer node id>": ["<output name>"]},
		  "node_output_contracts": {
		    "<producer node id>": {
		      "<output name>": {"meaning": "<data meaning>", "representation": "<published representation>"}
		    }
		  }
		}
		""";
	/** planner_prompts.py:199-204：{@code +=} 四段规则的最终 system 提示词。 */
	public static final String PLANNER_SYSTEM_PROMPT = PLANNER_SYSTEM_PROMPT_BASE
			+ CODE_FAILURE_POLICY_RULES + TOOL_PARAMETER_SEMANTICS_RULES
			+ VARIABLE_AGGREGATOR_OUTPUT_RULES + TOOL_OUTPUT_SEMANTICS_RULES;

	// —— builder_prompts.py 的 _NODE_SNIPPETS（118-415，逐字；键 → 常量见各行） ——

	/** builder_prompts.py:119-151（键 {@code "start"}）。 */
	private static final String SNIPPET_START = """
		- start:
		    {"variables": [
		       {"variable": "url",   "label": "URL",   "type": "text-input",
		        "required": true,  "max_length": 256,  "options": []},
		       {"variable": "topic", "label": "Topic", "type": "paragraph",
		        "required": false, "max_length": 4096, "options": []},
		       {"variable": "doc",   "label": "Document", "type": "file",
		        "required": true,
		        "allowed_file_types": ["document"],
		        "allowed_file_upload_methods": ["local_file", "remote_url"],
		        "allowed_file_extensions": []}
		    ]}
		    EVERY user-supplied value referenced by a downstream node
		    (``{{#node-id.var#}}`` in a prompt / answer / template, or
		    ``["node-id", "var"]`` in a value_selector / iterator_selector /
		    tool_parameters) MUST be declared here as an entry of ``variables``.
		    If the planner's ``start_inputs`` list is non-empty, use it verbatim
		    (the user prompt section "Start inputs" surfaces it). Types:
		    text-input | paragraph | select | number | file | file-list.
		    For a "file" or "file-list" variable you MUST also set
		    ``allowed_file_types`` to a NON-EMPTY subset of
		    ["document", "image", "audio", "video", "custom"] — it is a REQUIRED
		    field and the draft fails to load (showing "supported file types is
		    required") without it. Choose by purpose: ["document"] for text
		    extraction (PDF / Word / PPT / Markdown / …), ["image"] for vision,
		    etc. Always set ``allowed_file_upload_methods`` to
		    ["local_file", "remote_url"]. Only when you include "custom" must you
		    also set ``allowed_file_extensions`` to a non-empty list like
		    [".epub", ".rtf"]; otherwise leave it [].
		    In Advanced-Chat mode ``sys.query`` and ``sys.files`` are automatic
		    system variables — downstream nodes may reference them; do NOT add
		    them to ``variables``.""";
	/** builder_prompts.py:152-156（键 {@code "end"}）。 */
	private static final String SNIPPET_END = """
		- end (Workflow mode only):
		    {"outputs": [
		        {"variable": "result", "value_selector": ["<src-node-id>", "<out-var>"]}
		    ]}""";
	/** builder_prompts.py:157-160（键 {@code "answer"}）。 */
	private static final String SNIPPET_ANSWER = """
		- answer (Advanced Chat mode only):
		    {"variables": [],
		     "answer": "<text with {{#<src>.<var>#}} placeholders>"}""";
	/** builder_prompts.py:161-189（键 {@code "agent"}）。 */
	private static final String SNIPPET_AGENT = """
		- agent (native New Agent v2; only a provided confirmed published roster binding):
		    {"version": "2", "agent_node_kind": "dify_agent",
		     "agent_binding": {"binding_type": "roster_agent",
		                       "agent_id": "<provided-selected-agent-id>",
		                       "current_snapshot_id": "<provided-selected-snapshot-id>"},
		     "agent_task": "<task with {{#upstream_id.variable#}} inputs>",
		     "agent_declared_outputs": [
		       {"name": "list_value", "type": "array", "array_item": {"type": "string"}},
		       {"name": "details", "type": "object",
		        "children": [{"name": "approved", "type": "boolean"}]}
		     ],
		     "agent_output_routes": {"enabled": false, "routes": []}}
		    Copy ONLY the exact confirmed Agent ID and snapshot ID supplied in the
		    instruction. If no confirmed published binding is supplied, do not invent
		    an Agent, ID, snapshot or legacy agent strategy. Do not use tools/plugin
		    agent_strategy fields. Version MUST be the quoted string "2", never number 2.
		    The declaration examples illustrate native shapes, not a published Agent
		    output schema: choose caller job names/types from the approved task and
		    declared producer contract. Scalar types: string | number | boolean | file.
		    Arrays use array_item (type plus object children when applicable), NEVER
		    JSON Schema items; nested arrays are unsupported. Object fields use the
		    children list of name/type entries, NEVER JSON Schema properties.
		    System text is already available; switch is system-owned only when routes
		    are enabled. Never declare text, switch or _session as custom outputs.
		    Consumers reference custom outputs directly as ["<agent-node-id>", "<name>"].
		    Do not rename outputs to text or invent defaults. Leave routes disabled
		    unless the approved plan explicitly requires routing; enabled routes must
		    have at least two provided exits with stable id and selection name.""";
	/** builder_prompts.py:190-226（键 {@code "llm"}）。 */
	private static final String SNIPPET_LLM = """
		- llm:
		    {"model": {"provider": "<provider>", "name": "<model>", "mode": "chat",
		               "completion_params": {"temperature": 0.7}},
		     "prompt_template": [
		       {"role": "system", "text": "<system prompt>"},
		       {"role": "user",   "text": "<user prompt with {{#<src>.<var>#}}>"}
		     ],
		     "context": {"enabled": false, "variable_selector": []},
		     "vision": {"enabled": false}}

		    For a new LLM node, default "reasoning_format" to "separated" so
		    "text" contains the final answer and reasoning stays in "reasoning_content".
		    Honor an explicit "tagged" or "separated" choice. When updating an existing
		    node, preserve its reasoning_format, including omission, unless requested.

		    Prompt-writing rules for the user-message text:
		      * Dify resolves ``{{#node.var#}}`` BEFORE the LLM sees the prompt;
		        the model sees only the source value.
		      * NEVER include placeholder syntax inside an "example output" block
		        in your prompt — the LLM will treat the example as the literal
		        answer template and echo placeholders back as output. Wrong:
		            Output JSON: {"en": "{{#node1.text#}}", "es": "{{#node1.text#}}"}
		        Right:
		            Translate the input into English, Spanish, French, German.
		            Output a JSON object with keys "en", "es", "fr", "de" whose
		            values are the translations.
		            Input: {{#node1.text#}}
		      * Each placeholder only resolves the variable from its source node —
		        it cannot be a Jinja template or call a function.

		    Structured output: a schema-less LLM node exposes "text",
		    "reasoning_content" and "usage". To expose extra fields, set
		    "structured_output_enabled": true and "structured_output":
		    {"schema": <json-schema-object>} on the node's data; each schema field
		    then becomes a 3-segment reference {{#<node>.structured_output.<field>#}}
		    — never a flat {{#<node>.<field>#}}.""";
	/** builder_prompts.py:227-234（键 {@code "knowledge-retrieval"}）。 */
	private static final String SNIPPET_KNOWLEDGE_RETRIEVAL = """
		- knowledge-retrieval:
		    {"query_variable_selector": ["<src>", "<var>"],
		     "query_attachment_selector": [],
		     "dataset_ids": [],
		     "retrieval_mode": "multiple",
		     "multiple_retrieval_config": {"top_k": 4, "score_threshold": null,
		                                   "reranking_enable": false}}""";
	/** builder_prompts.py:235-250（键 {@code "code"}）。 */
	private static final String SNIPPET_CODE = """
		- code  (escape hatch — only if no installed tool fits):
		    {"code_language": "python3",
		     "code": "def main(arg1: str) -> dict:\\n    return {'result': arg1}",
		     "variables": [{"variable": "arg1", "value_selector": ["<src>", "<var>"]}],
		     "outputs": {"result": {"type": "string", "children": null}}}
		    Return named values from ``main`` and declare each key in ``outputs`` with
		    its actual native output type: "string", "number", "boolean", "object",
		    "array[string]", "array[number]", "array[boolean]", or "array[object]".
		    Use "number" for both integer and floating-point outputs.
		    Use "array[number]" for numeric arrays.
		    Never use "integer", "int", or "float" as an output type.
		    For JSON validation/processing, declare boolean ``valid``
		    and array ``items`` outputs when needed; compare the boolean and pass the
		    array to iteration. A Code node can explicitly parse upstream JSON text
		    and return those typed fields.""";
	/** builder_prompts.py:251-258（键 {@code "template-transform"}）。 */
	private static final String SNIPPET_TEMPLATE_TRANSFORM = """
		- template-transform:
		    {"template": "Hello {{ name }}",
		     "variables": [{"variable": "name", "value_selector": ["<src>", "<var>"]}]}
		    Template source is native Jinja: reference declared variable aliases as
		    {{ name }}, NEVER Dify {{#node.var#}} placeholders. Bind sources in variables.
		    ``variables`` is REQUIRED (no default) — a template that references no
		    variables must still set ``"variables": []``, never omit the field.""";
	/** builder_prompts.py:259-269（键 {@code "http-request"}）。 */
	private static final String SNIPPET_HTTP_REQUEST = """
		- http-request  (escape hatch — only if no installed tool fits):
		    {"variables": [], "method": "get", "url": "https://example.com",
		     "authorization": {"type": "no-auth", "config": null},
		     "headers": "", "params": "",
		     "body": {"type": "none", "data": []},
		     "ssl_verify": true,
		     "timeout": {"max_connect_timeout": 0, "max_read_timeout": 0,
		                 "max_write_timeout": 0},
		     "retry_config": {"retry_enabled": true, "max_retries": 3,
		                      "retry_interval": 100}}""";
	/** builder_prompts.py:270-290（键 {@code "tool"}）。 */
	private static final String SNIPPET_TOOL = """
		- tool  (PREFERRED for external actions when listed in Available tools):
		    {"provider_id": "<provider>",            # provider portion of provider/tool
		     "provider_type": "builtin",             # exact value from catalogue
		     "provider_name": "<provider>",          # usually same as provider_id
		     "tool_name": "<tool>",                  # tool portion of provider/tool
		     "tool_label": "<Tool>",
		     "tool_node_version": "2",
		     "tool_configurations": {},
		     "tool_parameters": {"<param>": {"type": "mixed",
		                                     "value": "{{#<src>.<var>#}}"}}}
		    Parameter ``type`` is one of:
		      "mixed"    — string template referencing variables ({{#...#}})
		      "variable" — direct reference, value is ["<src>", "<var>"]
		      "constant" — literal value
		    Outputs use the standard roots ``text``, ``files``, ``json`` plus actual
		    provider-declared fields. The builtin ``code/simple_code`` prints to scalar
		    ``text`` only: printed JSON does not create named ``valid`` / ``items``
		    outputs, and adding a node ``output_schema`` cannot create them. Use a
		    native Code node with declared typed outputs or explicitly parse the text
		    before consuming fields; do not substitute ``text`` for a boolean/array.""";
	/** builder_prompts.py:291-316（键 {@code "if-else"}）。 */
	private static final String SNIPPET_IF_ELSE = """
		- if-else:
		    {"_targetBranches": [{"id": "true", "name": "IF"},
		                         {"id": "false", "name": "ELSE"}],
		     "logical_operator": "and",
		     "cases": [
		       {"case_id": "true",
		        "logical_operator": "and",
		        "conditions": [{"id": "c1",
		                        "variable_selector": ["<src>", "<var>"],
		                        "comparison_operator": "is",
		                        "value": "<value>"}]}
		     ]}
		    comparison_operator MUST be exactly one of (verbatim strings): "contains",
		    "not contains", "start with", "end with", "is", "is not", "empty",
		    "not empty", "in", "not in", "all of", "null", "not null", "exists",
		    "not exists", "=", ">", "<", "≥", "≤", "≠". The number comparisons are
		    ALWAYS the unicode forms "≥" / "≤" / "≠" — never ">=" / "<=" / "!=".
		    Source handle for downstream edges = the case_id ("true" / "false").
		    HANDLE CONTRACT: the normalized plan's ``edges`` already name this node's
		    outgoing ``source_handle`` values. Each declared ``case_id`` (and its
		    ``_targetBranches`` id) MUST be exactly one of those planned
		    ``source_handle`` values. The ELSE arm is implicit: its handle is always
		    "false" and it must never be declared as a case. A planned handle such as
		    "else" / "otherwise" / "default" is the ELSE arm -- do not declare a case
		    for it.""";
	/** builder_prompts.py:317-331（键 {@code "question-classifier"}）。 */
	private static final String SNIPPET_QUESTION_CLASSIFIER = """
		- question-classifier:
		    {"query_variable_selector": ["<src>", "<var>"],
		     "model": {"provider": "<p>", "name": "<m>", "mode": "chat",
		               "completion_params": {"temperature": 0.7}},
		     "classes": [{"id": "1", "name": "Topic A", "label": "CLASS 1"},
		                 {"id": "2", "name": "Topic B", "label": "CLASS 2"}],
		     "_targetBranches": [{"id": "1", "name": ""}, {"id": "2", "name": ""}],
		     "vision": {"enabled": false},
		     "instruction": ""}
		    Source handle for downstream edges = the class_id ("1" / "2" / ...).
		    HANDLE CONTRACT: the normalized plan's ``edges`` already name this node's
		    outgoing ``source_handle`` values. Each class ``id`` (and its
		    ``_targetBranches`` id) MUST be exactly one of those planned
		    ``source_handle`` values, one class per planned handle.""";
	/** builder_prompts.py:332-341（键 {@code "parameter-extractor"}）。 */
	private static final String SNIPPET_PARAMETER_EXTRACTOR = """
		- parameter-extractor:
		    {"query": ["<src>", "<var>"],            # ONE value_selector, not an array of them
		     "model": {"provider": "<p>", "name": "<m>", "mode": "chat",
		               "completion_params": {"temperature": 0.7}},
		     "parameters": [{"name": "topic", "type": "string",
		                     "description": "<purpose>", "required": true}],
		     "reasoning_mode": "prompt",
		     "vision": {"enabled": false},
		     "instruction": ""}""";
	/** builder_prompts.py:342-351（键 {@code "document-extractor"}）。 */
	private static final String SNIPPET_DOCUMENT_EXTRACTOR = """
		- document-extractor:
		    {"variable_selector": ["<src>", "<file-var>"],   # a file / file-list input
		     "is_array_file": false}                          # true when the input is a
		                                                      # file-list (array of files)
		    Single output variable ``text``: a string when ``is_array_file`` is false,
		    an array of strings (one per file) when it is true. ``variable_selector``
		    MUST point at a ``start`` variable declared with type "file" / "file-list"
		    (or ``sys.files`` in Advanced-Chat mode). That start variable MUST set a
		    non-empty ``allowed_file_types`` (use ["document"] for document text).""";
	/** builder_prompts.py:352-363（键 {@code "variable-aggregator"}）。 */
	private static final String SNIPPET_VARIABLE_AGGREGATOR = """
		- variable-aggregator  (merge mutually-exclusive branches into one output):
		    {"output_type": "string",        # VarType of the merged value — one of
		                                     # string | number | object | array[string] |
		                                     # array[number] | array[object] | file |
		                                     # array[file] | any. Match the branch vars.
		     "variables": [["<branchA-node>", "<var>"],
		                   ["<branchB-node>", "<var>"]]}
		    Output variable: ``output`` (the first branch that actually ran). Place it
		    after an ``if-else`` / ``question-classifier`` to rejoin paths before the
		    ``end`` / ``answer`` node. Each entry of ``variables`` is a value_selector
		    array, NOT a placeholder string.""";
	/** builder_prompts.py:364-385（键 {@code "list-operator"}）。 */
	private static final String SNIPPET_LIST_OPERATOR = """
		- list-operator  (filter / sort / slice an array variable):
		    {"variable": ["<src>", "<array-var>"],
		     "filter_by": {"enabled": false, "conditions": []},
		     "extract_by": {"enabled": false, "serial": "1"},
		     "order_by": {"enabled": false, "key": "", "value": "asc"},
		     "limit": {"enabled": false, "size": 10}}
		    ``limit.size`` is an integer CONSTANT, never a variable selector or a
		    ``{{#node.variable#}}`` template. Preserve a user-requested fixed maximum
		    as that integer. For a runtime-dependent limit, use a supported dynamic
		    implementation (for example, a Code node reading the array and numeric
		    limit); do not put a template in ``limit.size`` or guess a fixed value.
		    Enable only the sub-features you need. Each ``filter_by`` condition has the
		    fields key / comparison_operator / value, and comparison_operator MUST be
		    exactly one of these 16 (verbatim strings — a filter takes FEWER operators
		    than an if-else, and anything outside this list is refused when the
		    workflow starts): "contains", "not contains", "start with", "end with",
		    "is", "is not", "in", "not in", "empty", "not empty", "=", "≠", "<", ">",
		    "≥", "≤". The number comparisons are ALWAYS the unicode forms
		    "≥" / "≤" / "≠", never ">=" / "<=" / "!=".
		    Outputs: ``result`` (the processed array), ``first_record``,
		    ``last_record``.""";
	/** builder_prompts.py:386-395（键 {@code "assigner"}）。 */
	private static final String SNIPPET_ASSIGNER = """
		- assigner  (write to an existing conversation / loop variable):
		    {"version": "2",
		     "items": [{"variable_selector": ["<target-node>", "<target-var>"],
		                "input_type": "variable",
		                "operation": "over-write",
		                "value": ["<source-node>", "<source-var>"]}]}
		    ``input_type`` is "variable" (value is a selector) or "constant".
		    Operations: over-write | clear | append | extend | set | += | -= | *= |
		    /= | remove-first | remove-last.""";
	/** builder_prompts.py:396-414（键 {@code "human-input"}）。 */
	private static final String SNIPPET_HUMAN_INPUT = """
		- human-input  (pause for a person; use webapp delivery by default):
		    {"delivery_methods": [{"type": "webapp", "enabled": true}],
		     "form_content": "<short review / approval instructions>",
		     "inputs": [{"type": "paragraph", "output_variable_name": "comment",
		                 "default": {"type": "constant", "selector": [], "value": ""}}],
		     "user_actions": [{"id": "approve", "title": "Approve",
		                       "button_style": "primary"}],
		     "timeout": 3, "timeout_unit": "day"}
		    Omit ``delivery_methods[].id`` to use the native UUID default. An explicit
		    delivery id must be a valid UUID; ``type`` names the channel. User-action
		    ids are separate identifiers and must keep their planned edge handles.
		    Each ``inputs[].output_variable_name`` is an output variable. Outgoing
		    edges use the matching user-action id as ``sourceHandle``.
		    HANDLE CONTRACT: the normalized plan's ``edges`` already name this node's
		    outgoing ``source_handle`` values. Each ``user_actions[].id`` MUST be
		    exactly one of those planned ``source_handle`` values, one action per
		    planned handle. The timeout arm is implicit: its handle is always
		    "__timeout" and it must never be declared as a user action.""";
	/** builder_prompts.py:118-415 {@code _NODE_SNIPPETS}（键序同 Python 源的声明序）。 */
	private static final Map<String, String> NODE_SNIPPETS = new LinkedHashMap<>();

	static {
		NODE_SNIPPETS.put("start", SNIPPET_START);
		NODE_SNIPPETS.put("end", SNIPPET_END);
		NODE_SNIPPETS.put("answer", SNIPPET_ANSWER);
		NODE_SNIPPETS.put("agent", SNIPPET_AGENT);
		NODE_SNIPPETS.put("llm", SNIPPET_LLM);
		NODE_SNIPPETS.put("knowledge-retrieval", SNIPPET_KNOWLEDGE_RETRIEVAL);
		NODE_SNIPPETS.put("code", SNIPPET_CODE);
		NODE_SNIPPETS.put("template-transform", SNIPPET_TEMPLATE_TRANSFORM);
		NODE_SNIPPETS.put("http-request", SNIPPET_HTTP_REQUEST);
		NODE_SNIPPETS.put("tool", SNIPPET_TOOL);
		NODE_SNIPPETS.put("if-else", SNIPPET_IF_ELSE);
		NODE_SNIPPETS.put("question-classifier", SNIPPET_QUESTION_CLASSIFIER);
		NODE_SNIPPETS.put("parameter-extractor", SNIPPET_PARAMETER_EXTRACTOR);
		NODE_SNIPPETS.put("document-extractor", SNIPPET_DOCUMENT_EXTRACTOR);
		NODE_SNIPPETS.put("variable-aggregator", SNIPPET_VARIABLE_AGGREGATOR);
		NODE_SNIPPETS.put("list-operator", SNIPPET_LIST_OPERATOR);
		NODE_SNIPPETS.put("assigner", SNIPPET_ASSIGNER);
		NODE_SNIPPETS.put("human-input", SNIPPET_HUMAN_INPUT);
	}

	// —— node_builder_prompts.py ——

	/** node_builder_prompts.py:21-26（键 {@code "iteration"}）。 */
	private static final String CONTAINER_SNIPPET_ITERATION = """
		- iteration:
		    {"iterator_selector": ["<src>", "<list-var>"],
		     "output_selector": ["<last-child>", "<out-var>"],
		     "is_parallel": false, "parallel_nums": 10,
		     "error_handle_mode": "terminated", "flatten_output": true}
		    The runner supplies start_node_id, child wrappers, and the synthetic start node.""";
	/** node_builder_prompts.py:27-44（键 {@code "loop"}）。 */
	private static final String CONTAINER_SNIPPET_LOOP = """
		- loop:
		    {"loop_variables": [{"label": "counter", "var_type": "number",
		                         "value_type": "constant", "value": 0}],
		     "break_conditions": [{"id": "c1", "varType": "number",
		                            "variable_selector": ["<loop-id>", "counter"],
		                            "comparison_operator": "≥", "value": "10"}],
		     "loop_count": 10, "logical_operator": "and"}
		    Declare the requested mutable state in loop_variables[].label, using exactly
		    the plan's declared names, not a name/variable key or an outputs mapping.
		    Each entry requires label, var_type, value_type and value. A constant value
		    is literal; value_type "variable" takes a source selector ["<src>", "<var>"].
		    Loop state is referenceable inside AND after the container as
		    ["<loop-id>", "<label>"]; assigner children update that same selector.
		    Use input_type "constant", operation "+=", value 1 to increment it.
		    Conditions compare the declared Loop state; a variable RHS uses a template
		    such as "{{#<start-id>.limit#}}". Numeric operators are ≥ / ≤ / ≠, not >= / <= / !=.
		    loop_count is the fixed maximum; Loop also publishes loop_round.
		    The runner supplies start_node_id, child wrappers, and the synthetic start node.""";
	/** node_builder_prompts.py:20-45 {@code _CONTAINER_CONFIG_SNIPPETS}。 */
	private static final Map<String, String> CONTAINER_CONFIG_SNIPPETS = new LinkedHashMap<>();

	static {
		CONTAINER_CONFIG_SNIPPETS.put("iteration", CONTAINER_SNIPPET_ITERATION);
		CONTAINER_CONFIG_SNIPPETS.put("loop", CONTAINER_SNIPPET_LOOP);
	}

	/** node_builder_prompts.py:47-69。 */
	public static final String NODE_BUILDER_HEAD = """
		You configure exactly ONE node in a Dify workflow.

		Return one JSON object with exactly this shape: {"config": {...}}.
		``config`` contains only node-type-specific ``data`` fields. Do NOT repeat id,
		type, title, desc, selected, position, wrapper fields, edges, or viewport.

		Rules:
		- Use only ids from the supplied normalized plan.
		- Outside Template Jinja, use ``{{#node_id.variable#}}`` placeholders.
		  Selectors use ``["node_id", "variable"]``. Never invent outputs. An upstream
		  llm exposes "text", "reasoning_content" and "usage"; each of its
		  structured-output fields is one segment deeper —
		  ``{{#node_id.structured_output.field#}}`` as a placeholder,
		  ``["node_id", "structured_output", "field"]`` as a selector — never the
		  flat ``{{#node_id.field#}}`` / ``["node_id", "field"]``.
		- Use the selected model verbatim for llm, question-classifier, and
		  parameter-extractor nodes.
		- Keep prompts/code concise but complete for the user's requested behavior.
		- Emit strict JSON only: no prose, Markdown, comments, or trailing commas.

		# Target node schema

		""";
	/** node_builder_prompts.py:72-87（{name} / {name!r} 占位与 {{ }} 转义按 Python str.format；装配在任务 6）。 */
	public static final String NODE_BUILDER_USER_PROMPT = """
		# Target node

		id={node_id}, type={node_type}, label={label!r}
		purpose={purpose}

		# User instruction

		{instruction}

		{ideal_output_section}{mode_section}{model_section}{tool_catalogue_section}{start_inputs_section}{existing_config_section}{node_outputs_section}# Normalized plan and topology

		{plan_json}

		Return {{"config": {{...}}}} for target node {node_id} now.
		""";
	// —— tool_router_prompts.py ——

	/** tool_router_prompts.py:8-33。 */
	public static final String TOOL_ROUTER_SYSTEM_PROMPT = """
		You route workflow requirements to installed tools.

		Identify only capabilities that should be performed by an external or built-in
		tool, such as web search, scraping, current time, translation, media processing,
		messaging, or actions in third-party services. Do not request tools for pure LLM
		reasoning, writing, summarization, classification, templating, branching, or
		ordinary data transformation.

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
	/** tool_router_prompts.py:36-41。 */
	public static final String TOOL_ROUTER_USER_PROMPT = """
		# User instruction

		{instruction}

		{ideal_output_section}Return the tool-routing JSON now.
		""";
	// —— runner.py 的两个引擎事实词表（WorkflowEngine 三个新方法的 Dify 取值） ——

	/** runner.py:209-216 {@code _MODEL_NODE_TYPES}。 */
	private static final Set<String> MODEL_NODE_TYPES = Set.of("llm", "question-classifier", "parameter-extractor");

	/** runner.py:225-234 {@code _DECLARABLE_OUTPUT_NODE_TYPES}（agent 的字面量同源：builder_prompts.py:161 的 snippet 键）。 */
	private static final Set<String> DECLARABLE_OUTPUT_NODE_TYPES = Set.of("code", "parameter-extractor", "human-input", "llm", "agent", "loop");


	private DifyPromptTemplates() {
	}

	// —— PromptTemplates ——

	/** planner_prompts.py:21-196 + 199-204 的最终值（含四段规则）。 */
	@Override
	public String plannerSystemPrompt() {
		return PLANNER_SYSTEM_PROMPT;
	}

	/** planner_prompts.py:277-289 {@code format_tool_catalogue_section}。 */
	@Override
	public String plannerToolCatalogueSection(String catalogueText) {
		if (PyText.strip(catalogueText).isEmpty()) {
			return "";
		}
		return "# Relevant installed tools (dynamically selected; when an entry covers a workflow step, "
				+ "the planner must choose a 'tool' node and copy its explicit provider_id and tool_name values)\n\n"
				+ catalogueText + "\n\n";
	}

	/**
	 * node_builder_prompts.py:90-100 {@code get_node_builder_system_prompt}：头 + 该类型的速查片段
	 * （容器片段优先，再 {@link #nodeConfigSnippet}）+ code/tool 才附加的两段规则。
	 */
	@Override
	public String nodeBuilderSystemPrompt(String nodeType) {
		String snippet = CONTAINER_CONFIG_SNIPPETS.get(nodeType);
		if (snippet == null || snippet.isEmpty()) {
			snippet = nodeConfigSnippet(nodeType);
		}
		if (snippet.isEmpty()) {
			snippet = "- " + nodeType + ": emit the minimum valid config fields.";
		}
		boolean codeOrTool = "code".equals(nodeType) || "tool".equals(nodeType);
		return NODE_BUILDER_HEAD + snippet
				+ (codeOrTool ? TOOL_PARAMETER_SEMANTICS_RULES : "")
				+ (codeOrTool ? TOOL_OUTPUT_SEMANTICS_RULES : "");
	}

	/** node_builder_prompts.py:240-249 {@code format_tool_catalogue_section}。 */
	@Override
	public String nodeBuilderToolCatalogueSection(String catalogueText) {
		if (PyText.strip(catalogueText).isEmpty()) {
			return "";
		}
		return "# Available installed tools (use these exact provider/tool identifiers — "
				+ "set provider_id and provider_name to the provider portion and "
				+ "tool_name to the tool portion)\n\n" + catalogueText + "\n\n";
	}

	/** tool_catalogue.py:620-688 {@code format_tool_builder_context} 的委托（文字与形状都在 ToolCatalogue 里）。 */
	@Override
	public String toolBuilderContextSection(ToolCatalogueEntry entry, String nodeType) {
		return ToolCatalogue.formatToolBuilderContext(entry);
	}

	/**
	 * node_builder_prompts.py:140-159 的 workflow 段（155-159）：接口无 mode 参数，Java 单模式
	 * 只回 workflow 段；advanced-chat 段在未移植清单（类 Javadoc）。
	 */
	@Override
	public String modeSection() {
		return "# App mode\n\n"
				+ "workflow: there are NO automatic system variables; reference user input only through "
				+ "the start node's declared variables.\n\n";
	}

	/** runner.py:1501-1505 的模型段；是否附加由调用方按 {@code usesSelectedModel} 决定。 */
	@Override
	public String modelSection(String provider, String modelId, String mode) {
		return "# Selected model (copy verbatim)\n\nprovider=" + provider + ", name=" + modelId + ", mode=" + mode
				+ "\n\n";
	}

	/** node_builder_prompts.py:208-216 的目标节点那半句（repr 名单经 {@link PromptFormatting#quotedNames}）。 */
	@Override
	public String declaredOutputsOwnSection(List<String> names) {
		return "This node MUST expose exactly these output names, spelled exactly: "
				+ String.join(", ", PromptFormatting.quotedNames(names))
				+ " (a code node's ``outputs`` keys, a parameter-extractor's parameter names, a "
				+ "human-input input's ``output_variable_name``, a loop's ``loop_variables[].label``, "
				+ "an llm's ``structured_output`` schema fields, "
				+ "or a native New Agent caller's custom ``agent_declared_outputs``). "
				+ "Agent custom declarations do not rename system text or route-dependent switch outputs.";
	}

	/**
	 * node_builder_prompts.py:221-229 的其它节点行：llm 生产者的声明名是 schema 字段，要写成
	 * {@code structured_output.<name>} 三段式，其余按平铺名单。
	 */
	@Override
	public String declaredOutputsOtherLine(String nodeId, String nodeType, List<String> names) {
		if ("llm".equals(nodeType)) {
			List<String> qualified = new ArrayList<>();
			for (String name : names) {
				qualified.add("structured_output." + name);
			}
			return "- " + nodeId + " (llm structured output): "
					+ String.join(", ", PromptFormatting.quotedNames(qualified));
		}
		return "- " + nodeId + ": " + String.join(", ", PromptFormatting.quotedNames(names));
	}

	/** tool_router_prompts.py:8-33。 */
	@Override
	public String toolRouterSystemPrompt() {
		return TOOL_ROUTER_SYSTEM_PROMPT;
	}

	/** tool_router_prompts.py:36-41 模板 + 两个字段（单遍扫描，插入值不被再扫描）。 */
	@Override
	public String toolRouterUserPrompt(String instruction, String idealOutputSection) {
		Map<String, String> args = new LinkedHashMap<>();
		args.put("instruction", instruction);
		args.put("ideal_output_section", idealOutputSection);
		return PromptFormatting.formatTemplate(TOOL_ROUTER_USER_PROMPT, args);
	}

	/**
	 * node_builder_prompts.py:127-136：计划里有 variable-aggregator 时给
	 * {@code native_variable_aggregator_contract} 段（{@code rules} 取共享规则原文），否则
	 * {@link Optional#empty()}（整段不输出）。
	 */
	@Override
	public Optional<Map<String, Object>> parallelPlanExtras(List<Map<String, Object>> planNodes) {
		List<String> aggregatorIds = new ArrayList<>();
		for (Map<String, Object> node : planNodes) {
			if ("variable-aggregator".equals(node.get("node_type")) && node.get("id") instanceof String id) {
				aggregatorIds.add(id);
			}
		}
		if (aggregatorIds.isEmpty()) {
			return Optional.empty();
		}
		Map<String, Object> contract = new LinkedHashMap<>();
		contract.put("node_ids", aggregatorIds);
		contract.put("rules", VARIABLE_AGGREGATOR_OUTPUT_RULES);
		Map<String, Object> extras = new LinkedHashMap<>();
		extras.put("native_variable_aggregator_contract", contract);
		return Optional.of(extras);
	}

	/** admin 侧专用（知识库目录段）；Dify 没有这一段，恒空串。 */
	@Override
	public String knowledgeBasesSection(List<Map<String, Object>> knowledgeBases) {
		return "";
	}

	// —— Dify 侧的两个引擎事实（C 节） ——

	/** runner.py:209-216 {@code _MODEL_NODE_TYPES}。 */
	public static Set<String> modelNodeTypes() {
		return MODEL_NODE_TYPES;
	}

	/** runner.py:225-234 {@code _DECLARABLE_OUTPUT_NODE_TYPES}。 */
	public static Set<String> declarableOutputNodeTypes() {
		return DECLARABLE_OUTPUT_NODE_TYPES;
	}

	// —— builder_prompts.py:418-421 get_node_config_snippet —— /

	/**
	 * 叶子类型的速查片段；code 追加 Code 的失败语义规则（418-421 的三元式：
	 * {@code snippet + RULES if node_type == "code" else snippet}）。
	 */
	public static String nodeConfigSnippet(String nodeType) {
		String snippet = NODE_SNIPPETS.getOrDefault(nodeType, "");
		return "code".equals(nodeType) ? snippet + CODE_FAILURE_POLICY_RULES : snippet;
	}

}
