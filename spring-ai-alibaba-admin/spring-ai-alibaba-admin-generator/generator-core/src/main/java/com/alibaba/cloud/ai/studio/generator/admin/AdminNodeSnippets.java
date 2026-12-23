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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * admin 工作流的节点速查片段（Dify {@code _NODE_SNIPPETS} 的 admin 版，生成器侧的静态表）。
 *
 * <p>
 * 每种 Planner 可选类型一段片段，内容 = <b>最小合法 {@code config} 的紧凑 JSON</b> + <b>英文硬规则</b>。片段是
 * 喂给 Node Builder 的"节点配置知识"（设计文档 §9.8），所以示例 JSON 必须真的能过
 * {@link AdminNodeChecks}（{@code node_param} 的键都在 {@link AdminNodeChecks#NODE_PARAM_KEYS} 内、各类型的必填
 * 字段非空），规则正文必须写全计划 §3 列出的硬规则。本类只陈述事实，不含流程控制。
 *
 * <p>
 * 示例形状来自<b>前端默认值</b>（{@code frontend/packages/main/src/pages/App/Workflow/nodes/<Type>/schema.tsx}
 * 的 {@code defaultParams} 与 {@code frontend/.../Workflow/constant/index.ts} 的 {@code *_DEFAULT} 常量），并与
 * <b>数据库样例</b>（{@code docs/admin-db-snapshot/application_version/}）核对；{@code void 0} 的 {@code value}
 * 一律写成 {@code null}，{@code $i18n} 的 {@code desc} 写成空串。
 *
 * <p>
 * 任务 8 覆盖 6 个基础与输出类类型，任务 9 追加 4 个控制流类型（Judge / Classifier / Iterator / Parallel）；
 * 任务 10 尚未覆盖的类型，{@link #exampleConfig(String)} / {@link #rules(String)} <b>一律抛
 * {@link IllegalArgumentException}</b>，两张表按"可继续加行"的结构留好：{@link #EXAMPLES} 与 {@link #RULES} 各加一行即可。
 *
 * <p>
 * 逐类型依据：
 * <ul>
 * <li><b>Start</b> —— {@code Start/schema.tsx} + {@code constant/index.ts#START_NODE_OUTPUT_PARAMS_DEFAULT}
 * （{@code input_params} 空；{@code output_params} 声明用户输入；{@code node_param} 空）；数据库样例
 * {@code 10020.json#Start_Rzdf} 同形；处理器只有基类检查，{@code Start} 的允许键集为空；</li>
 * <li><b>LLM</b> —— {@code LLM/schema.tsx} + {@code LLM_NODE_OUTPUT_PARAMS_DEFAULT} /
 * {@code SHORT_MEMORY_CONFIG_DEFAULT} / {@code RETRY_CONFIG_DEFAULT}；{@code model_config} 按计划 §3 写成占位
 * 三元组（{@code vision_config.params} 里可选的图像输入项不抄）；样例 {@code 10020.json#LLM_9V8G}；
 * {@code LLMExecuteProcessor} 要求 {@code model_config.model_id} 非空且两个提示词不同时空白，因此示例让
 * {@code sys_prompt_content} 非空；</li>
 * <li><b>Retrieval</b> —— {@code Retrieval/schema.tsx}（输入键固定 {@code input}、输出键 {@code chunk_list}
 * 带 7 个 {@code properties}）；样例 {@code 10026.json#Retrieval_sjVQ}；{@code RetrievalExecuteProcessor}
 * 覆写了输入检查且要求 {@code knowledge_base_ids} 非空，因此示例写一个占位知识库 id；</li>
 * <li><b>Script</b> —— {@code Script/schema.tsx} + {@code SCRIPT_NODE_INPUT_PARAMS_DEFAULT} /
 * {@code SCRIPT_NODE_OUTPUT_PARAMS_DEFAULT} / {@code RETRY_CONFIG_DEFAULT} / {@code TRY_CATCH_CONFIG_DEFAULT}；
 * {@code script_content} 用等价的最小 javascript（{@code spark-flow} 的 {@code CODE_DEMO_MAP.javascript}）；
 * 样例 {@code 10005.json#Script_Ylz6}；{@code ScriptExecuteProcessor} 要求 {@code script_content} 非空；</li>
 * <li><b>End</b> —— {@code End/schema.tsx} + {@code END_NODE_OUTPUT_PARAMS_DEFAULT}；样例
 * {@code 10020.json#End_OJNP}；{@code EndExecuteProcessor} 按 {@code output_type} 二选一：{@code text} 要
 * {@code text_template} 非空、{@code json} 要 {@code json_params} 非空，示例取前端默认的 {@code text}；</li>
 * <li><b>Output</b> —— {@code Output/schema.tsx}（{@code node_param: {output, stream_switch}}）；样例里
 * {@code Output} 不产出可引用输出；{@code OutputExecuteProcessor} 要求 {@code output} 非空。</li>
 * </ul>
 *
 * <p>
 * 任务 9 追加的四个控制流类型：
 * <ul>
 * <li><b>Judge</b> —— {@code Judge/schema.tsx}（{@code branches} 首批是 {@code {id: "default", label}}）；
 * 数据库样例 {@code 10018.json#Judge_zMrH}（分支 {@code [default, qZWF]}，非 default 分支带 {@code logic} 与
 * {@code conditions}，条件的 {@code left} 是 {@code {value_from: "refer", type, value: "${Start_….city}"}}）；
 * {@code JudgeExecuteProcessor} 要求每个非 default 分支有出边（最终 handle {@code source + "_" + 分支 id}）、
 * default 分支有出边（handle {@code source + "_default"}），故示例取固定 id {@code default} / {@code condition1}，
 * 测试按 {@link AdminBranchHandles#qualify} 把边连上；算子全集与左值作用域见 {@code JudgeOperator}；</li>
 * <li><b>Classifier</b> —— {@code Classifier/schema.tsx}（{@code conditions[0] = {id: "default", subject: ""}}、
 * {@code mode_switch: "efficient"}、输出键 {@code subject}/{@code thought}、输入键固定 {@code input}）；样例
 * {@code 10024.json#Classifier_wDI3}（非 default 条件带 {@code subject}）；{@code ClassifierExecuteProcessor}
 * 要求 {@code conditions} 非空、非 default 条件 {@code subject} 非空、{@code model_config.model_id} 非空；</li>
 * <li><b>Iterator</b> —— {@code Iterator/schema.tsx}（{@code node_param: {iterator_type, count_limit,
 * variable_parameters, terminations}}）；样例 {@code 10021.json}（{@code input_params.cities}、
 * {@code output_params.out}、{@code iterator_type=byArray}、{@code count_limit=100}）；{@code block} 由运行器装配，
 * 示例不写；{@code IteratorExecuteProcessor} 要求 {@code byArray} 时 {@code input_params} 非空；</li>
 * <li><b>Parallel</b> —— {@code Parallel/schema.tsx}（{@code node_param: {batch_size: 100, concurrent_size: 5,
 * error_strategy: "terminated"}}）；样例 {@code 10025.json}（{@code input_params.city}、{@code output_params.out1/out2}）；
 * {@code ParallelExecuteProcessor} 只做基类输入检查，故 {@code input_params} 只要非空且各项带 {@code value_from} 即可。</li>
 * </ul>
 *
 * @see AdminNodeChecks admin 的逐节点发布校验镜像与 {@code node_param} 允许键表
 * @see AdminNodeTypes admin 节点类型词表
 * @see docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md §9.8
 */
public final class AdminNodeSnippets {

	/** 示例与规则共用：Jackson 默认（紧凑、不转义非 ASCII、字段全写包含 {@code null}）。 */
	private static final ObjectMapper MAPPER = new ObjectMapper();

	/** 类型码 → 最小合法 {@code config}（{@code input_params} / {@code output_params} / {@code node_param}）。 */
	private static final Map<String, Map<String, Object>> EXAMPLES = buildExamples();

	/** 类型码 → 英文硬规则正文。 */
	private static final Map<String, String> RULES = buildRules();

	private AdminNodeSnippets() {
	}

	/**
	 * 该类型最小合法 {@code config} 的 JSON 文本，<b>严格 JSON</b>（Jackson 可直接解析），形状为
	 * {@code {"input_params":[…],"output_params":[…],"node_param":{…}}}；容器类型的 {@code node_param} 不含
	 * {@code block}。
	 * @param nodeType admin 节点类型码（如 {@code LLM}）
	 * @return 紧凑 JSON 文本
	 * @throws IllegalArgumentException 该类型没有片段（未知类型，或任务 10 尚未覆盖的类型）
	 */
	public static String exampleConfig(String nodeType) {
		return write(example(nodeType));
	}

	/**
	 * 该类型的硬规则正文（英文，给大模型看）。
	 * @param nodeType admin 节点类型码（如 {@code LLM}）
	 * @return 规则正文
	 * @throws IllegalArgumentException 该类型没有片段（未知类型，或任务 10 尚未覆盖的类型）
	 */
	public static String rules(String nodeType) {
		String rules = RULES.get(nodeType);
		if (rules == null) {
			throw new IllegalArgumentException(noSnippetMessage(nodeType));
		}
		return rules;
	}

	/**
	 * Dify {@code _NODE_SNIPPETS} 的渲染形式：首行 {@code - <type>:}，第二行是紧凑 JSON（与
	 * {@link #exampleConfig(String)} 逐字节相同），随后空行与规则正文。
	 * @param nodeType admin 节点类型码（如 {@code LLM}）
	 * @return 速查片段
	 * @throws IllegalArgumentException 该类型没有片段
	 */
	public static String snippet(String nodeType) {
		return "- " + nodeType + ":\n" + exampleConfig(nodeType) + "\n\n" + rules(nodeType);
	}

	/**
	 * 未知类型的回退片段（Dify 对未知类型的处理）。
	 * @param nodeType 任意类型码
	 * @return {@code "- <type>: emit the minimum valid config fields."}
	 */
	public static String fallbackSnippet(String nodeType) {
		return "- " + nodeType + ": emit the minimum valid config fields.";
	}

	/** 取类型的最小合法 {@code config}；没有片段抛 {@link IllegalArgumentException}。 */
	private static Map<String, Object> example(String nodeType) {
		Map<String, Object> example = EXAMPLES.get(nodeType);
		if (example == null) {
			throw new IllegalArgumentException(noSnippetMessage(nodeType));
		}
		return example;
	}

	private static String noSnippetMessage(String nodeType) {
		return "no snippet for node type: " + nodeType;
	}

	/** 序列化成紧凑 JSON；序列化只可能因对象图自引用失败，本类构造的都是普通 Map / List。 */
	private static String write(Map<String, Object> example) {
		try {
			return MAPPER.writeValueAsString(example);
		}
		catch (JsonProcessingException ex) {
			throw new IllegalStateException("failed to serialize " + example, ex);
		}
	}

	/** 两张速查表；任务 9 / 任务 10 在此继续 {@code put} 新类型。 */
	private static Map<String, Map<String, Object>> buildExamples() {
		Map<String, Map<String, Object>> examples = new LinkedHashMap<>();
		examples.put("Start", startExample());
		examples.put("LLM", llmExample());
		examples.put("Retrieval", retrievalExample());
		examples.put("Script", scriptExample());
		examples.put("End", endExample());
		examples.put("Output", outputExample());
		examples.put("Judge", judgeExample());
		examples.put("Classifier", classifierExample());
		examples.put("Iterator", iteratorExample());
		examples.put("Parallel", parallelExample());
		return examples;
	}

	private static Map<String, String> buildRules() {
		Map<String, String> rules = new LinkedHashMap<>();
		rules.put("Start", startRules());
		rules.put("LLM", llmRules());
		rules.put("Retrieval", retrievalRules());
		rules.put("Script", scriptRules());
		rules.put("End", endRules());
		rules.put("Output", outputRules());
		rules.put("Judge", judgeRules());
		rules.put("Classifier", classifierRules());
		rules.put("Iterator", iteratorRules());
		rules.put("Parallel", parallelRules());
		return rules;
	}

	/** {@code config} 的三键（顺序固定，与计划的断言一致）。 */
	private static Map<String, Object> config(List<Object> inputParams, List<Object> outputParams,
			Map<String, Object> nodeParam) {
		return obj("input_params", inputParams, "output_params", outputParams, "node_param", nodeParam);
	}

	/** Start：入口；用户输入由 {@code output_params} 声明（样例 {@code 10020.json#Start_Rzdf}）。 */
	private static Map<String, Object> startExample() {
		return config(List.of(), List.of(outputParam("name", "String", ""), outputParam("age", "Number", "")), obj());
	}

	/** LLM：{@code model_config} 为占位三元组，两个提示词里 {@code sys_prompt_content} 非空以满足处理器检查。 */
	private static Map<String, Object> llmExample() {
		Map<String, Object> modelConfig = obj("model_id", "<model_id>", "provider", "<provider>", "mode", "chat",
				"params", List.of(), "vision_config", obj("enable", false, "params", List.of()));
		Map<String, Object> shortMemory = obj("enabled", false, "type", "self", "round", 3, "param",
				obj("key", "historyList", "type", "Array<String>", "value_from", "refer", "value", null));
		Map<String, Object> nodeParam = obj("sys_prompt_content", "You are a helpful assistant.", "prompt_content",
				"", "model_config", modelConfig, "short_memory", shortMemory, "retry_config", retryConfig(),
				"try_catch_config", obj("strategy", "noop"));
		return config(List.of(), List.of(outputParam("output", "String", "")), nodeParam);
	}

	/** Retrieval：输入键固定 {@code input}；{@code knowledge_base_ids} 非空（占位 id 通过 check）。 */
	private static Map<String, Object> retrievalExample() {
		List<Object> properties = List.of(obj("key", "doc_id", "type", "String"), obj("key", "doc_name", "type", "String"),
				obj("key", "title", "type", "String"), obj("key", "text", "type", "String"),
				obj("key", "score", "type", "Number"), obj("key", "page_number", "type", "Number"),
				obj("key", "chunk_id", "type", "String"));
		Map<String, Object> chunkList = obj("key", "chunk_list", "type", "Array<Object>", "properties", properties);
		Map<String, Object> nodeParam = obj("knowledge_base_ids", List.of("<knowledge_base_id>"), "prompt_strategy",
				"", "top_k", 10, "similarity_threshold", 0.8);
		return config(List.of(inputParam("input", "refer", "${sys.query}", "String")), List.of(chunkList), nodeParam);
	}

	/** Script：{@code script_content} 为最小 javascript（等价于前端 {@code CODE_DEMO_MAP.javascript}）。 */
	private static Map<String, Object> scriptExample() {
		Map<String, Object> nodeParam = obj("script_content",
				"function main() {\n  const ret = {\n      \"output\": params.input1 + params.input2\n  };\n  return ret;\n}",
				"script_type", "javascript", "retry_config", retryConfig(), "try_catch_config", obj("strategy", "noop"));
		return config(
				List.of(inputParam("input1", "input", "1", "Number"), inputParam("input2", "input", "2", "Number")),
				List.of(outputParam("output", "Number", "")), nodeParam);
	}

	/** End：前端默认 {@code output_type: "text"}，故 {@code text_template} 非空、{@code json_params} 留默认。 */
	private static Map<String, Object> endExample() {
		Map<String, Object> nodeParam = obj("output_type", "text", "text_template", "${LLM_a1b2.output}", "json_params",
				List.of(inputParam("output", "refer", null, "String")), "stream_switch", false);
		return config(List.of(), List.of(), nodeParam);
	}

	/** Output：中途展示；{@code output} 非空，运行时由后继节点（通常是 End）承接。 */
	private static Map<String, Object> outputExample() {
		Map<String, Object> nodeParam = obj("output", "${LLM_a1b2.output}", "stream_switch", true);
		return config(List.of(), List.of(), nodeParam);
	}

	/**
	 * Judge：{@code branches} 含固定的 {@code default} 与一个非 default 分支 {@code condition1}；分支 id 与
	 * 测试连的边一致（边 handle = {@code Judge_a1b2_condition1} / {@code Judge_a1b2_default}），故过
	 * {@code JudgeExecuteProcessor} 的出边检查。左值 {@code type} 为 {@code String}，算子用作用域含 {@code String}
	 * 的 {@code equals}，右值带字面量。
	 */
	private static Map<String, Object> judgeExample() {
		Map<String, Object> condition = obj("left", refer("String", "${Start_a1b2.city}"), "right",
				obj("value_from", "input", "type", "String", "value", "Beijing"), "operator", "equals");
		List<Object> branches = List.of(obj("id", "default", "label", "Default Condition"),
				obj("id", "condition1", "label", "Condition 1", "logic", "and", "conditions", List.of(condition)));
		return config(List.of(), List.of(), obj("branches", branches));
	}

	/** Classifier：{@code conditions[0]} 是 {@code default}，两个分类 id 与测试连的边一致（{@code subject} 非空）。 */
	private static Map<String, Object> classifierExample() {
		Map<String, Object> modelConfig = obj("model_id", "<model_id>", "provider", "<provider>", "mode", "chat",
				"params", List.of(), "vision_config", obj("enable", false, "params", List.of()));
		Map<String, Object> nodeParam = obj("conditions",
				List.of(obj("id", "default", "subject", ""), obj("id", "category1", "subject", "First category"),
						obj("id", "category2", "subject", "Second category")), "model_config", modelConfig, "short_memory",
				shortMemory(), "instruction", "Classify the user input into one of the categories.", "mode_switch",
				"efficient");
		return config(List.of(inputParam("input", "refer", "${sys.query}", "String")),
				List.of(outputParam("subject", "String", ""), outputParam("thought", "String", "")), nodeParam);
	}

	/**
	 * Iterator：{@code input_params} 是非空数组来源（满足 {@code byArray} 时的必填），{@code node_param} 不写
	 * {@code block}（由运行器装配）。
	 */
	private static Map<String, Object> iteratorExample() {
		Map<String, Object> nodeParam = obj("iterator_type", "byArray", "count_limit", 100, "variable_parameters",
				List.of(), "terminations", List.of());
		return config(List.of(inputParam("items", "refer", "${Start_a1b2.list}", "Array<String>")),
				List.of(outputParam("results", "Array<String>", "")), nodeParam);
	}

	/** Parallel：{@code input_params} 是非空数组来源；{@code concurrent_size} 取 1–10。 */
	private static Map<String, Object> parallelExample() {
		Map<String, Object> nodeParam = obj("batch_size", 100, "concurrent_size", 5, "error_strategy", "terminated");
		return config(List.of(inputParam("items", "refer", "${Start_a1b2.list}", "Array<String>")),
				List.of(outputParam("results", "Array<String>", "")), nodeParam);
	}

	/** {@code SHORT_MEMORY_CONFIG_DEFAULT}（前端 {@code constant/index.ts}）。 */
	private static Map<String, Object> shortMemory() {
		return obj("enabled", false, "type", "self", "round", 3, "param",
				obj("key", "historyList", "type", "Array<String>", "value_from", "refer", "value", null));
	}

	/** Judge 条件的左值：{@code value_from: "refer"}（引用另一节点输出）。 */
	private static Map<String, Object> refer(String type, String value) {
		return obj("value_from", "refer", "type", type, "value", value);
	}

	/** {@code RETRY_CONFIG_DEFAULT}（前端 {@code constant/index.ts}）。 */
	private static Map<String, Object> retryConfig() {
		return obj("retry_enabled", false, "max_retries", 3, "retry_interval", 500);
	}

	/** {@code output_params} 的一项：{@code key} / {@code type} / {@code desc}。 */
	private static Map<String, Object> outputParam(String key, String type, String desc) {
		return obj("key", key, "type", type, "desc", desc);
	}

	/** {@code input_params} 的一项：{@code key} / {@code value_from} / {@code value} / {@code type}。 */
	private static Map<String, Object> inputParam(String key, String valueFrom, String value, String type) {
		return obj("key", key, "value_from", valueFrom, "value", value, "type", type);
	}

	/** 顺序敏感的 {@code LinkedHashMap} 构造（成对的 key/value）。 */
	private static Map<String, Object> obj(Object... pairs) {
		Map<String, Object> map = new LinkedHashMap<>();
		for (int i = 0; i < pairs.length; i += 2) {
			map.put((String) pairs[i], pairs[i + 1]);
		}
		return map;
	}

	/** 三条通用规则，每个类型都写。 */
	private static String commonRules() {
		return """
				- Every element of input_params must spell out value_from: use "refer" for a reference to another \
				node's output and "input" for a literal value you supply.
				- Refer to another node's output as ${node_id.key}; only use the node ids given in the prompt.
				- Do not emit id, name, type, position or width inside the config.
				- config must contain exactly the three keys input_params, output_params and node_param.""";
	}

	private static String startRules() {
		return """
				- Start is the workflow entry. Declare every user input in output_params, each entry with key, type \
				and desc.
				- Leave input_params empty: the user supplies the inputs, not an upstream node.
				- output_params type must be one of String, Number, Boolean, File, Array<String>, Array<Number>, \
				Array<Boolean>, Array<Object>, Array<File> or Object.
				- The user's query is available directly as ${sys.query}; do not declare it as an output_param and \
				do not reference it with ${node_id.key}.

				""" + commonRules();
	}

	private static String llmRules() {
		return """
				- sys_prompt_content and prompt_content are single template strings; both may contain ${node_id.key} \
				references, but at least one of them must be non-empty.
				- model_config must copy the selected model from the prompt: keep model_id and provider exactly as \
				given, with mode "chat".
				- The output keys are output and reasoning_content; reference them as ${node_id.output}.
				- Do not put placeholders in the example-output block: write the literal text you expect, not \
				"..." or "your answer here". Wrong example: {"output": "..."} and {"output": "<your answer>"}. \
				Right example: {"output": "The weather in Beijing is sunny."}
				- Set try_catch_config.strategy to "noop" unless the node really needs a failure branch.

				""" + commonRules();
	}

	private static String retrievalRules() {
		return """
				- The input key is fixed to input; the query is usually the user's query, i.e. ${sys.query}.
				- knowledge_base_ids must list the knowledge-base ids given in the prompt; never leave it empty and \
				never invent an id that the prompt did not list.
				- The output key is chunk_list; reference it as ${node_id.chunk_list}.

				""" + commonRules();
	}

	private static String scriptRules() {
		return """
				- Define main() and return a dict (Python) or an object (JavaScript); the returned keys must match \
				output_params exactly.
				- script_type is "python" or "javascript".
				- Read the inputs in the script as params['<key>'] (JavaScript: params.<key>); do not write ${...} \
				references inside script_content. At least one output_param must be declared.

				""" + commonRules();
	}

	private static String endRules() {
		return """
				- The whole workflow has exactly one End node.
				- output_type is read first: when it is "text" the text_template must be non-empty; when it is \
				"json" the json_params must be non-empty. text_template and json_params must match output_type.
				- Build text_template from ${node_id.key} references, and each json_params entry has key, value_from, \
				type and value.
				- Set stream_switch to false.

				""" + commonRules();
	}

	private static String outputRules() {
		return """
				- Output shows intermediate results while the workflow runs; it is not a terminal node.
				- It must have a successor: connect a following node after it (usually End), so never leave an \
				Output node without an outgoing edge.
				- The output content must be non-empty, built from ${node_id.key} references.

				""" + commonRules();
	}

	/** Judge：{@code branches} 的 default 契约、17 个算子与各算子的左值作用域、HANDLE CONTRACT。 */
	private static String judgeRules() {
		return """
				- node_param.branches must contain a default branch {"id": "default", "label": "Default Condition"}; \
				put it first.
				- HANDLE CONTRACT: every branch id you write must equal the plan's outgoing edge handle for that \
				branch. The handle is the concatenation of the node id, an underscore and the branch id \
				(source_handle = node_id + "_" + branch_id); the default branch's handle is node_id + "_default". \
				So a branch id "condition1" on node "Judge_a1b2" needs an edge with source_handle "Judge_a1b2_condition1", \
				and the default branch needs source_handle "Judge_a1b2_default".
				- A non-default branch carries a logic value ("and" or "or") and a non-empty conditions list; each \
				condition has left, right and operator.
				- The left value uses value_from "refer" and points at a node in the plan, e.g. \
				{value_from: "refer", type: "String", value: "${Start_a1b2.city}"}.
				- There are exactly 17 operators; use the spelling given by admin (case-sensitive):
				  equals, notEquals, isNull, isNotNull, greater, greaterAndEqual, less, lessAndEqual, isTrue, isFalse,
				  lengthEquals, lengthGreater, lengthGreaterAndEqual, lengthLess, lengthLessAndEqual, contains, notContains.
				- Match the operator to the left value's type (spelled in left.type):
				  equals / notEquals apply to String, Number and Boolean;
				  greater / greaterAndEqual / less / lessAndEqual apply to Number only;
				  isTrue / isFalse apply to Boolean only;
				  lengthEquals / lengthGreater / lengthGreaterAndEqual / lengthLess / lengthLessAndEqual apply to \
				String and the Array types;
				  contains / notContains apply to String, the Array types and Object;
				  isNull / isNotNull apply to every type.
				- isNull, isNotNull, isTrue and isFalse need no right value; the other operators need one.

				""" + commonRules();
	}

	/** Classifier：{@code conditions[0]} 契约、{@code subject} 非空、输出键 {@code subject}/{@code thought}。 */
	private static String classifierRules() {
		return """
				- node_param.conditions[0] must be {"id": "default", "subject": ""}; the default classification \
				always comes first and has an empty subject.
				- HANDLE CONTRACT: every non-default condition id is the outgoing edge handle taken from the plan; \
				write the plan's source_handle exactly as the id (the edge handle is the node id plus "_" plus the \
				condition id).
				- Every non-default subject must be non-empty and state the meaning of that category, so the model \
				knows what to route.
				- model_config must copy the selected model from the prompt: keep model_id and provider exactly as \
				given, with mode "chat".
				- The output keys are subject (the matched category id) and thought (the reasoning); reference them as \
				${node_id.subject}.
				- The input key is fixed to input, and its value is usually the user's query, i.e. ${sys.query}.

				""" + commonRules();
	}

	private static String iteratorRules() {
		return """
				- input_params declares the array source to iterate over (iterator_type "byArray"); it must not be \
				empty. Example: {key: "items", value_from: "refer", value: "${Start_a1b2.list}", type: "Array<String>"}.
				- Inside the loop a child node reads the current item as ${container_id.key} (the key is the \
				input_params key or a variable_parameters key), and the current round number as ${container_id.index}.
				- Collect the container's result across rounds with ${child_node_id.[key]} in output_params; the \
				bracketed projection is required.
				- Do not write node_param.block: the runner assembles the container body (the start/end markers and \
				the child nodes) itself.
				- node_param keeps iterator_type "byArray", count_limit and empty variable_parameters and terminations.
				- Keep the item count within 500: the engine caps how many items it walks at 500 and silently ignores the rest (count_limit is mainly a byCount bound).

				""" + commonRules();
	}

	private static String parallelRules() {
		return """
				- input_params declares the array source to run over and must not be empty. Example: \
				{key: "items", value_from: "refer", value: "${Start_a1b2.list}", type: "Array<String>"}.
				- Inside a branch a child node reads the current item as ${container_id.key}; collect the result with \
				${child_node_id.[key]} in output_params.
				- Set concurrent_size to between 1 and 10.
				- Do not write node_param.block: the runner assembles the container body itself.
				- node_param keeps batch_size "100" and error_strategy "terminated".
				- Keep the input array within 200 items: the engine caps the number of items it processes at 200 and silently ignores the rest (batch_size itself is not read by the runner).

				""" + commonRules();
	}

}
