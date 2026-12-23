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
 * 任务 8 覆盖 6 个基础与输出类类型，任务 9 追加 4 个控制流类型（Judge / Classifier / Iterator / Parallel），
 * 任务 10 补齐最后 8 个数据与工具类类型（VariableHandle / VariableAssign / ParameterExtractor / MCP / API /
 * Plugin / AppComponent / Input）。至此 {@link AdminNodeTypes#plannerVocabulary()} 的 18 个可选类型<b>全部有
 * 示例与规则</b>；其余类型（{@code AppCustom} / {@code AgentGroup} 两个未收的码，以及
 * {@code IteratorStart} / {@code IteratorEnd} / {@code ParallelStart} / {@code ParallelEnd} 四个由生成器拥有的
 * 容器标记）{@link #exampleConfig(String)} / {@link #rules(String)} <b>一律抛
 * {@link IllegalArgumentException}</b>，两张表仍按"可继续加行"的结构留好：{@link #EXAMPLES} 与 {@link #RULES} 各加一行即可。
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
 * <p>
 * 任务 10 追加的八个数据与工具类类型（前六类有数据库样例，{@code AppComponent} 与 {@code Input} <b>28 份样例里一次都没出现</b>，
 * 形状只能按前端默认值 + 处理器源码拼出，见下）：
 * <ul>
 * <li><b>VariableHandle</b> —— 样例 {@code 10014.json#VariableHandle_SIIq}；示例取 {@code template} 模式
 * （{@code template_content} 非空即过 {@code checkVariableHandle}），输出键固定 {@code output}；另两种模式与
 * {@code group_strategy}（{@code firstNotNull} / {@code lastNotNull}）写进规则；</li>
 * <li><b>VariableAssign</b> —— 样例 {@code 10016.json#VariableAssign_HM3r}；{@code inputs[0]} 的 {@code left} 用
 * {@code value} 形式（不带 {@code key}），值是 {@code ${conversation.var1}}，故 {@code left.value} 非空即过
 * {@code checkVariableAssign}；输出留空（该类不产出可引用输出）；</li>
 * <li><b>ParameterExtractor</b> —— 样例 {@code 10027.json#ParameterExtractor_PDbI}；输入键固定 {@code input}，
 * {@code model_config} 照抄占位三元组、{@code instruction} 非空，输出键 = {@code extract_params} 的 key 加
 * {@code _is_completed} / {@code _reason}；{@code extract_params} 项不含 {@code value_from}（它是输出项形状）；</li>
 * <li><b>MCP</b> —— 样例 {@code 10007.json#MCP_TnJt}；{@code node_param} 三项身份字段只能取自提示里的选中工具，
 * {@code input_params} 的键是工具参数名，输出键固定 {@code output}；只有基类输入检查；</li>
 * <li><b>API</b> —— 样例 {@code 10015.json#API_DQrL}（{@code method=get}、{@code auth_type=NoAuth}、
 * {@code output_type=json}；样例填了真实 URL，而计划 §1 对 10015 的描述说"没有 {@code url}"——实测该样例的
 * {@code node_param} 确实带 {@code url}，此处以样例为准）；示例把 URL 换成 start 变量引用，以满足"占位 URL 必须改成
 * 引用"的规则；{@code method} 必须是小写的五个方法之一；</li>
 * <li><b>Plugin</b> —— 样例 {@code 10011.json#Plugin_VgX0}；身份四字段 + 两个配置块，{@code input_params} 的键是工具参数名，
 * 输出键取自工具声明；只有基类输入检查；</li>
 * <li><b>AppComponent</b>（<b>无样例佐证</b>）—— 形状按前端 {@code AppComponent/schema.tsx} 的 {@code defaultParams}
 * （{@code code} / {@code type} / {@code output_type} / {@code stream_switch} / {@code short_memory}）与处理器
 * {@code AppComponentExecuteProcessor#NodeParam} 的字段拼出；{@code type} 取前端默认的 {@code "basic"}（Agent 组件），
 * {@code output_type} 取 {@code "json"}；只有基类输入检查（简报 §1 把 {@code type} 误写成 {@code json}/{@code text}，
 * 见下方该类型的示例 Javadoc）；</li>
 * <li><b>Input</b>（<b>无样例佐证</b>）—— 形状按前端 {@code InputNode/schema.tsx}（{@code node_param: {}}、输入留空）
 * 与 {@code InputExecuteProcessor}（把任务置 PAUSE 等用户补充输入、只有基类检查）拼出。</li>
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
		examples.put("VariableHandle", variableHandleExample());
		examples.put("VariableAssign", variableAssignExample());
		examples.put("ParameterExtractor", parameterExtractorExample());
		examples.put("MCP", mcpExample());
		examples.put("API", apiExample());
		examples.put("Plugin", pluginExample());
		examples.put("AppComponent", appComponentExample());
		examples.put("Input", inputExample());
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
		rules.put("VariableHandle", variableHandleRules());
		rules.put("VariableAssign", variableAssignRules());
		rules.put("ParameterExtractor", parameterExtractorRules());
		rules.put("MCP", mcpRules());
		rules.put("API", apiRules());
		rules.put("Plugin", pluginRules());
		rules.put("AppComponent", appComponentRules());
		rules.put("Input", inputRules());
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

	/**
	 * VariableHandle：{@code template} 模式（样例 {@code 10014.json#VariableHandle_SIIq} 也是这条路径），
	 * {@code template_content} 非空以满足 {@code checkVariableHandle}；输出键固定 {@code output}。另外两种模式
	 * （{@code json} / {@code group}）与 {@code group_strategy} 只写在规则里——{@code node_param} 的允许键集
	 * （{@code group_strategy} / {@code groups} / {@code json_params} / {@code template_content} / {@code type}）
	 * 本来就同时容得下三模式，但一份最小示例不必把三模式的值都填上；{@code input_params} 留空（该处理器不查输入）。
	 */
	private static Map<String, Object> variableHandleExample() {
		Map<String, Object> nodeParam = obj("type", "template", "group_strategy", "firstNotNull",
				"template_content", "The weather in ${Start_a1b2.city} on ${Start_a1b2.date}", "groups", List.of(),
				"json_params", List.of());
		return config(List.of(), List.of(outputParam("output", "String", "")), nodeParam);
	}

	/**
	 * VariableAssign：{@code inputs[0]} 的 {@code left} 用 {@code value} 形式（没有 {@code key}），值是会话变量引用
	 * {@code ${conversation.var1}}——正是样例 {@code 10016.json#VariableAssign_HM3r} 的形状。这样 {@code left.value}
	 * 非空即过 {@code checkVariableAssign}（该处理器只看 {@code left.getValue()}；不带 {@code key} 时那段错误文案里
	 * 的 {@code left.key} 本就为空串）。输出留空：这类节点不产出可引用输出。
	 */
	private static Map<String, Object> variableAssignExample() {
		List<Object> inputs = List.of(obj("id", "assign1", "left", refer("String", "${conversation.var1}"),
				"right", refer("String", "${Start_a1b2.city}")));
		return config(List.of(), List.of(), obj("inputs", inputs));
	}

	/**
	 * ParameterExtractor：与样例 {@code 10027.json#ParameterExtractor_PDbI} 同形——输入键固定 {@code input}、
	 * {@code model_config} 是占位三元组、{@code instruction} 非空；输出键 = {@code extract_params} 的 key
	 * 加两个记账键 {@code _is_completed} / {@code _reason}。{@code extract_params} 的每项带 {@code value_from}：
	 * 运行时它反序列化成 {@code Node.InputParam}（{@code CommonParam} 的子类，确有 {@code value_from} 字段），
	 * 前端 {@code parameterExtractor} 面板不写它，但片段自检要求 {@code node_param} 下每个带 {@code key} 的对象
	 * 都显式声明 {@code value_from}，所以这里补上（取值 {@code "input"}，值由模型按提示词抽取，不是引用）。
	 */
	private static Map<String, Object> parameterExtractorExample() {
		Map<String, Object> modelConfig = obj("model_id", "<model_id>", "provider", "<provider>", "mode", "chat",
				"params", List.of(), "vision_config", obj("enable", false, "params", List.of()));
		List<Object> extractParams = List.of(extractParam("amount", "Number"), extractParam("carNumber", "String"));
		Map<String, Object> nodeParam = obj("model_config", modelConfig,
				"instruction", "Extract the required fields from the input.", "extract_params", extractParams,
				"short_memory", shortMemory());
		List<Object> outputParams = List.of(outputParam("amount", "Number", ""), outputParam("carNumber", "String", ""),
				outputParam("_is_completed", "Boolean", ""), outputParam("_reason", "String", ""));
		return config(List.of(inputParam("input", "refer", "${Start_a1b2.text}", "String")), outputParams, nodeParam);
	}

	/** MCP：{@code node_param} 的三项身份字段；{@code input_params} 的键是工具参数名（样例 {@code 10007.json#MCP_TnJt}）。 */
	private static Map<String, Object> mcpExample() {
		Map<String, Object> nodeParam = obj("server_code", "<server_code>", "server_name", "<server_name>",
				"tool_name", "<tool_name>");
		return config(List.of(inputParam("query", "refer", "${Start_a1b2.query}", "String")),
				List.of(outputParam("output", "String", "")), nodeParam);
	}

	/**
	 * API：样例 {@code 10015.json#API_DQrL} 的形状（{@code method=get}、{@code auth_type=NoAuth}、{@code output_type=json}），
	 * 但把那里的真实 URL（{@code https://v1.jinrishici.com/all}）换成一个 start 变量引用，{@code retry_config} /
	 * {@code try_catch_config} 与样例一致而省略样例里的 {@code try_catch_config.default_values}（那是失败分支的
	 * 回填值，最小示例不需要）。{@code url} 必须存在且是引用——真实样例没写 URL 正是这条规则要堵的坑。
	 */
	private static Map<String, Object> apiExample() {
		Map<String, Object> nodeParam = obj("output_type", "json",
				"authorization", obj("auth_type", "NoAuth"), "headers", List.of(), "method", "get", "params", List.of(),
				"body", obj("type", "raw", "data", ""), "timeout", obj("read", 10), "retry_config", retryConfig(),
				"try_catch_config", obj("strategy", "noop"), "url", "${Start_a1b2.endpoint}");
		return config(List.of(), List.of(outputParam("content", "String", "")), nodeParam);
	}

	/** Plugin：身份四字段 + 两个配置块；{@code input_params} 的键是工具参数名（样例 {@code 10011.json#Plugin_VgX0}）。 */
	private static Map<String, Object> pluginExample() {
		Map<String, Object> nodeParam = obj("plugin_id", "<plugin_id>", "tool_id", "<tool_id>", "tool_name", "<tool_name>",
				"plugin_name", "<plugin_name>", "retry_config", retryConfig(), "try_catch_config", obj("strategy", "noop"));
		return config(List.of(inputParam("encode", "refer", "${Start_a1b2.text}", "String")),
				List.of(outputParam("content", "String", "")), nodeParam);
	}

	/**
	 * AppComponent：<b>28 份样例里一次都没出现</b>，形状按前端 {@code AppComponent/schema.tsx} 的 {@code defaultParams}
	 * （{@code code} / {@code type} / {@code output_type} / {@code stream_switch} / {@code short_memory}）与处理器
	 * {@code AppComponentExecuteProcessor#NodeParam} 的字段拼出；{@code type} 取 {@code "basic"}（前端默认值，
	 * {@code AppComponentTypeEnum.Agent}，表示 Agent 组件），{@code output_type} 取 {@code "json"}；{@code code}
	 * 只能来自资源目录，示例用占位。注：任务简报 §1 把 {@code type} 写成了 {@code json}/{@code text}，那是把
	 * {@code type} 与 {@code output_type} 混为一谈——实测前端与处理器里 {@code type} 是组件类别（{@code basic}/
	 * {@code workflow}），{@code output_type} 才是 {@code json}/{@code text}。
	 */
	private static Map<String, Object> appComponentExample() {
		Map<String, Object> nodeParam = obj("code", "<component_code>", "type", "basic", "output_type", "json",
				"stream_switch", false, "short_memory", shortMemory());
		return config(List.of(), List.of(outputParam("output", "String", "")), nodeParam);
	}

	/**
	 * Input：<b>28 份样例里一次都没出现</b>，形状按前端 {@code InputNode/schema.tsx}（{@code input_params: []}、
	 * {@code node_param: {}}）+ 处理器 {@code InputExecuteProcessor}（只有基类检查、运行中把任务置为 PAUSE 等用户补充）拼出；
	 * {@code output_params} 就是运行时要收集的字段。
	 */
	private static Map<String, Object> inputExample() {
		return config(List.of(), List.of(outputParam("feedback", "String", "")), obj());
	}

	/** {@code extract_params} 的一项：{@code key} / {@code type} / {@code desc} / {@code required} / {@code value_from}。 */
	private static Map<String, Object> extractParam(String key, String type) {
		return obj("key", key, "type", type, "desc", "", "required", true, "value_from", "input");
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

	/**
	 * VariableHandle：三模式（{@code template} / {@code json} / {@code group}）与各自的输出键、{@code group_strategy}
	 * 的两个取值、模板的 {@code ${}} 写法。三者与输出键的对应取自 {@code AdminOutputDeclarations}（template → {@code output}；
	 * json → 各 {@code key}；group → 各 {@code group_name}）。
	 */
	private static String variableHandleRules() {
		return """
				- node_param.type is the mode and the three modes are mutually exclusive:
				  "template" concatenates text and needs template_content; its single output key is output;
				  "json" builds a JSON object from json_params and its output keys are those json_params keys;
				  "group" picks one value per group and its output keys are the groups group_name values.
				- template_content is a text template that interpolates other nodes with ${node_id.key}.
				- json_params entries are {key, value_from, type, value}; groups entries are {group_id, group_name, \
				output_type, variables: [{id, value_from, type, value}]}. The runner ignores an id.
				- Set node_param.group_strategy to "firstNotNull" or "lastNotNull" (only meaningful in group mode). \
				The strategy acts within each group, across that group's variables: firstNotNull takes the first \
				non-null variable, lastNotNull the last non-null one. Each group is evaluated on its own: it yields \
				its group_name as an output key only when at least one of its variables resolves to a non-null \
				value; a group whose variables all resolve to null yields no key.
				- Keep input_params empty: no mode reads them.

				""" + commonRules();
	}

	/**
	 * VariableAssign：赋值目标通常是会话变量 {@code ${conversation.<key>}}（必须在计划的 {@code conversation_variables}
	 * 里声明），{@code right.value_from} 的三种取值。
	 */
	private static String variableAssignRules() {
		return """
				- node_param.inputs is a list of assignments; each entry is {id, left, right}. left is the \
				assignment target and right the new value; id is a short string, different for each entry, that \
				the admin UI uses to tell rows apart (the runner ignores it).
				- The target is usually a conversation variable: node_param.inputs[i].left.value is ${conversation.<key>}. The \
				key you write must be declared in the plan's conversation_variables.
				- Spell value_from on both left and right: "refer" for another node's output \
				${node_id.key} or ${conversation.<key>}, "input" for a literal you supply, "clear" to reset.
				- This node produces no referenceable output; leave output_params empty.

				""" + commonRules();
	}

	/** ParameterExtractor：输入键固定 {@code input}；{@code extract_params} 声明要抽的参数；输出键含两个记账键；{@code model_config} 照抄。 */
	private static String parameterExtractorRules() {
		return """
				- The input key is fixed to input; its value is usually the text to parse, e.g. ${sys.query}.
				- node_param.instruction states what to extract; it must not be empty.
				- node_param.extract_params declares the parameters to pull out: each entry has key, type, desc and \
				required.
				- The output keys are exactly those extract_params keys plus the two bookkeeping keys _is_completed \
				and _reason; reference a parsed value as ${node_id.<key>}. There is no other output key.
				- model_config must copy the selected model from the prompt: keep model_id and provider exactly as \
				given, with mode "chat" and vision_config {enable: false, params: []}.

				""" + commonRules();
	}

	/** MCP：{@code node_param} 三项身份字段只能取自提示里给出的选中工具；{@code input_params} 的键是工具参数名；输出键 {@code output}。 */
	private static String mcpRules() {
		return """
				- node_param.server_code, server_name and tool_name take their values from the selected MCP tool \
				given in the prompt; never invent a server or tool that the prompt did not list.
				- input_params, when the tool takes arguments, uses the tool's parameter names as keys, each with \
				value_from and value.
				- The output key is output; reference it as ${node_id.output}.
				- This node checks only the base input rule.

				""" + commonRules();
	}

	/**
	 * API：{@code method} 的五个取值、{@code authorization.auth_type} 的三种取值、占位 URL 必须改成引用 start 变量、
	 * 输出由 {@code output_params} 声明。
	 */
	private static String apiRules() {
		return """
				- node_param.method must be one of get, post, put, delete, patch (matched case-insensitively; write \
				lowercase). Anything else, e.g. HEAD, is rejected by the publisher.
				- node_param.authorization.auth_type is NoAuth, ApiKeyAuth or BearerAuth. NoAuth needs no \
				auth_config. BearerAuth reads auth_config.value (the token); ApiKeyAuth reads auth_config.key and \
				auth_config.value, with auth_config.add_to set to exactly Header (the default when omitted or \
				blank) or QueryParams; any other non-blank add_to value adds no credential. With BearerAuth or \
				ApiKeyAuth, a missing auth_config makes the node fail at run time. No check rejects a misspelt \
				field name: a misspelt auth_type acts as NoAuth, a misspelt key or value sends no usable \
				credential, and a misspelt add_to field name falls back to Header. Keep node_param.headers and \
				node_param.params present as lists, even when empty: BearerAuth and header-mode ApiKeyAuth add \
				to headers, query-mode ApiKeyAuth adds to params, and when the list a mode adds to is missing \
				the node fails at run time.
				- node_param.url must not be a placeholder such as https://example.com or <your-domain>: replace any \
				placeholder with a reference to a Start variable, e.g. ${Start_a1b2.endpoint}.
				- output_type is json or primitive: with json declare the response keys in output_params; with \
				primitive the only output key is output.
				- Every params / headers entry must carry a non-null value.

				""" + commonRules();
	}

	/** Plugin：身份四字段取自提示；{@code input_params} 是工具参数；输出键取自工具声明的输出。 */
	private static String pluginRules() {
		return """
				- node_param.plugin_id, plugin_name, tool_id and tool_name take their values from the selected plugin \
				tool given in the prompt; never invent a plugin or tool that the prompt did not list.
				- input_params, when the tool takes arguments, uses the tool's parameter names as keys.
				- Declare the output keys in output_params exactly as the tool declares them, then reference them as \
				${node_id.<key>}.
				- This node checks only the base input rule.

				""" + commonRules();
	}

	/** AppComponent：仅在提示里列出应用组件时才可用；{@code code} 取自提示；{@code type} 取 {@code basic}/{@code workflow}；{@code output_type} 取 {@code json}/{@code text}。 */
	private static String appComponentRules() {
		return """
				- Use this node only when the prompt lists app components. node_param.code is the component code from \
				that list; never invent one.
				- node_param.type is "basic" (an agent component) or "workflow" (a workflow component); node_param.output_type \
				is "json" or "text".
				- node_param.short_memory is {enabled: false} unless a multi-turn conversation is really needed; \
				node_param.stream_switch is false.
				- Output depends on type: basic always returns the single key output; workflow with output_type json \
				returns the component's own result keys plus an internal key outputStream (the raw streamed text): \
				declare and reference the component's keys, never outputStream; workflow with output_type text \
				returns output. Declare those keys in output_params and reference them as ${node_id.<key>}.
				- This node checks only the base input rule.

				""" + commonRules();
	}

	/** Input：运行中暂停等待用户补充输入；{@code output_params} 声明要收集的字段；只在用户明确要求"中途补充信息"时使用。 */
	private static String inputRules() {
		return """
				- Input pauses the run and waits for the user to supply more information; it is not a workflow entry \
				like Start.
				- output_params declares the fields to collect from the user, each with key, type and desc.
				- Use it only when the user explicitly asks for mid-run information gathering; otherwise do not add one.
				- Leave node_param as an empty object: Input takes no node_param keys.
				- This node has no publish rule of its own; if the user does not answer within the server's input \
				timeout (5 minutes by default), the node fails.

				""" + commonRules();
	}

}
