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
 * 本任务（计划 3·任务 8）只覆盖 6 个基础与输出类类型；其余类型（任务 9、任务 10 补齐）的
 * {@link #exampleConfig(String)} / {@link #rules(String)} <b>一律抛 {@link IllegalArgumentException}</b>，两张表按
 * "可继续加行"的结构留好：{@link #EXAMPLES} 与 {@link #RULES} 各加一行即可。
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
	 * @throws IllegalArgumentException 该类型没有片段（未知类型，或任务 9 / 任务 10 尚未覆盖的类型）
	 */
	public static String exampleConfig(String nodeType) {
		return write(example(nodeType));
	}

	/**
	 * 该类型的硬规则正文（英文，给大模型看）。
	 * @param nodeType admin 节点类型码（如 {@code LLM}）
	 * @return 规则正文
	 * @throws IllegalArgumentException 该类型没有片段（未知类型，或任务 9 / 任务 10 尚未覆盖的类型）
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

}
