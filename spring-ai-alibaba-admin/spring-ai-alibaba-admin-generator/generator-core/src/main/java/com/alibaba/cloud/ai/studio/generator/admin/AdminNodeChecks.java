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
import java.util.Set;

/**
 * admin 工作流的逐节点发布校验镜像与 {@code node_param} 允许键表（生成器侧的静态规则，无状态）。
 *
 * <p>
 * admin 发布（{@code AppController}）时走
 * {@code WorkflowExecuteManager#checkWorkflowConfig}（:794-809）：构图 + 对每个节点调
 * {@code <Type>ExecuteProcessor#checkNodeParam}，任一节点不通过即拒绝发布。本类把每个处理器的
 * {@code checkNodeParam} 判定与<b>文案逐字</b>镜像过来（英文、含全角冒号等标点都不改），使生成器能在提交给
 * admin 之前先自检，且用户在 admin 里看到的仍是同一句话。
 *
 * <p>
 * <b>基类</b>：{@code AbstractExecuteProcessor#checkNodeParam}（:854-860）恒返回成功——它不做任何输入检查；
 * 输入检查是另一个方法 {@code checkInputParams}（:867-884）：{@code input_params} 里任一项 {@code value == null}
 * 即报 {@code input param [<key>] is empty or is illegal}。<b>判的是 {@code null}，不是空串</b>：{@code ""}
 * 与 {@code " "} 都不算错。哪些类型会调这个方法由各自的 {@code checkNodeParam} 决定（见下），Start、Input 与
 * 四个容器标记节点都不调，因此恒通过。
 *
 * <p>
 * <b>Start</b>、<b>Input</b>、<b>IteratorStart</b>、<b>IteratorEnd</b>、<b>ParallelStart</b>、<b>ParallelEnd</b>
 * 只有基类检查（恒通过）；其余类型逐条镜像各自的 {@code checkNodeParam}：
 * <ul>
 * <li>{@code LLMExecuteProcessor}（:360-373）——{@code model_config} 缺失或 {@code model_id} 空白 →
 * {@code [modelConfig] is missing}；{@code prompt_content} 与 {@code sys_prompt_content} <b>同时</b>空白 →
 * {@code [User Prompt] and [System Prompt] are not empty at the same time}。<b>注意 LLM 不调</b>
 * {@code checkInputParams}；</li>
 * <li>{@code ScriptExecuteProcessor}（:241-258）——基类输入检查 + {@code script_content} 空白 →
 * {@code [Script] is empty}；</li>
 * <li>{@code RetrievalExecuteProcessor}（:175-190）——它<b>覆写</b>了 {@code checkInputParams}（:158-165）：
 * {@code input_params} 为空或首项 {@code value == null} → {@code Input is empty}（这条覆写<b>替换</b>了基类文案，
 * 所以 Retrieval 的输入错误从来不是 {@code input param [<key>] ...}）；外加
 * {@code knowledge_base_ids} 为空 → {@code [KnowledgeBase] is null}；</li>
 * <li>{@code JudgeExecuteProcessor}（:620-717）——基类输入检查 + 一段拼接文本（非 default 分支没有出边 /
 * 没有条件 / 条件没选算子等；每句都以换行结尾；default 分支没有出边 → {@code [default] The conditional branch
 * does not have a subsequent node;}）。出边匹配用<b>最终 handle</b>：{@code source + "_" + 分支 id} 与
 * {@code source + "_default"}。源码里 {@code right} 那一处判的是 {@code left.getValue() == null}（源码自身的
 * 疏忽）。本镜像<b>保留这处判定的实质</b>（判的仍是 {@code left} 的 value，不是 {@code right} 的），
 * 但<b>补上源码缺的 {@code left == null} 保护</b>——与全局约束"源码里的空指针隐患在镜像里做空值保护"一致；
 * 所以这里是"保留判定实质 + 补空值保护"，不是连崩溃一起照抄。另外 {@code branches} 缺失（含整个
 * {@code node_param} 缺失）时 admin 在 {@code :628-629} 空指针、没有任何文案，本镜像报<b>自拟</b>的
 * {@code [branches] is missing}；{@code branches} 为空数组时 admin 既不抛也不拦，镜像同样放行；</li>
 * <li>{@code ClassifierExecuteProcessor}（:538-575）——基类输入检查 + {@code [modelConfig] is missing} +
 * 一段拼接文本（{@code [conditions] is missing;} 或 {@code [conditions.<下标>.subject] is missing;}，
 * 长度与下标<b>从 0 起</b>，{@code id == "default"} 的那条跳过）；</li>
 * <li>{@code IteratorExecuteProcessor}（:1117-1139）——基类输入检查 + {@code byArray} 且 {@code input_params}
 * 为空 → {@code input_params is required}；{@code byCount} 且 {@code count_limit} 缺失 →
 * {@code count_limit is required}。整个 {@code node_param} 缺失时 admin 在 {@code :1126} 空指针；镜像先按缺省的
 * {@code byArray} 判定，若因此一条都没报（输入齐全时就是这样）则补 admin 在 Output / End 上的原句
 * {@code [nodeParam] is null}；</li>
 * <li>{@code ParallelExecuteProcessor}（:581-589）——只有基类输入检查；</li>
 * <li>{@code VariableHandleExecuteProcessor}（:247-265）——{@code type} 为 {@code template} 且
 * {@code template_content} 空白 → {@code Text content is empty}；{@code json} 且 {@code json_params} 空 →
 * {@code No variables added}；{@code group} 且 {@code groups} 空 → {@code Group content is empty}。
 * 三者是互斥的 {@code else if} 链，所以 {@code type} 缺失（含整个 {@code node_param} 缺失）时一条都不命中，
 * 而 admin 那时在 {@code :250} 空指针、没有任何文案——镜像报<b>自拟</b>的 {@code [type] is missing}；
 * <b>不调</b> {@code checkInputParams}；</li>
 * <li>{@code VariableAssignExecuteProcessor}（:164-181）——{@code inputs} 空 → {@code No variables added}；
 * 每项 {@code left.value} 为空 → {@code [<left.key>] is empty}（文案里是左值的 key）。源码在 {@code left} 为
 * {@code null} 时仍调 {@code left.getValue()}，本镜像做空值保护；<b>不调</b> {@code checkInputParams}；</li>
 * <li>{@code ParameterExtractorExecuteProcessor}（:298-312）——{@code [modelConfig] is missing} +
 * {@code [instruction] is empty}；<b>不调</b> {@code checkInputParams}；</li>
 * <li>{@code MCPExecuteProcessor}（:156-167）——只有基类输入检查；</li>
 * <li>{@code APIExecuteProcessor}（:457-489）——{@code node_param.params} 与 {@code node_param.headers} 各跑一遍
 * 基类输入检查 + {@code method} 不是 get/post/put/delete/patch（忽略大小写）→
 * {@code only POST/GET/PUT/DELETE/PATCH support}；<b>不调</b> {@code config.input_params} 的检查；</li>
 * <li>{@code PluginExecuteProcessor}（:113-126）——只有基类输入检查；</li>
 * <li>{@code AppComponentExecuteProcessor}（:321-330）——只有基类输入检查；</li>
 * <li>{@code OutputExecuteProcessor}（:235-248）——{@code node_param} 为 {@code null} 时只报
 * {@code [nodeParam] is null} 并立即返回，否则 {@code output} 空白 → {@code [output] is empty}；</li>
 * <li>{@code EndExecuteProcessor}（:250-269）——{@code [nodeParam] is null} 同样短路；否则读
 * {@code output_type}（空白按 {@code text}）：{@code text} 看 {@code text_template} 是否空白、
 * {@code json} 看 {@code json_params} 是否为空，不满足 → {@code [output] is empty}。</li>
 * </ul>
 *
 * <p>
 * {@link #NODE_PARAM_KEYS} 是另一件事：admin 反序列化 {@code node_param} 时
 * {@code DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES} 是关的，所以<b>不认识的键会被静默忽略</b>
 * （等于用户的配置丢了）。生成器必须自己拦：{@link #unknownNodeParamKeys(String, Map)} 报出不在表内的顶层键。
 * 表按类型列出各处理器 {@code NodeParam} 类的 {@code @JsonProperty} 与数据库样例的并集，外加 {@code MCP} 上的
 * {@code retry_config} / {@code try_catch_config}（它的 {@code NodeParam} 没声明这两个键，是基类按原始 Map 读的，
 * 见 {@code buildNodeParamKeys} 内的注释）；两级容器
 * （{@link AdminNodeTypes#ITERATOR} / {@link AdminNodeTypes#PARALLEL}）保留 {@code block}，因为 admin 的原始
 * 形状确实有它（流水线形状在解析时已把 {@code block} 展开并删掉，两种形状都按表来）。
 *
 * <p>
 * 本类只陈述规则，不含流程控制；正确性由计划 3·任务 6 的单测固定（13 份完整样例的每个节点都必须通过）。
 *
 * @see admin AbstractExecuteProcessor（spring-ai-alibaba-admin-server-core/.../workflow/processor/AbstractExecuteProcessor.java）
 * @see docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md §9.7
 */
public final class AdminNodeChecks {

	/** 基类输入检查的文案模板：{@code input param [} + 键 + {@code ] is empty or is illegal}。 */
	private static final String INPUT_PARAM_PREFIX = "input param [";

	private static final String INPUT_PARAM_SUFFIX = "] is empty or is illegal";

	/** Judge 的算子码里"不需要右值"的四个（语义相反的两对），用于右值那一处的判定。 */
	private static final Set<String> JUDGE_OPERATORS_WITHOUT_RIGHT = Set.of("isFalse", "isTrue", "isNull", "isNotNull");

	/** API 支持的 HTTP 方法（源码用忽略大小写的比较）。 */
	private static final Set<String> API_METHODS = Set.of("post", "get", "put", "delete", "patch");

	/** 每类节点 {@code node_param} 允许的顶层键；键集为不可变，键顺序无关。 */
	public static final Map<String, Set<String>> NODE_PARAM_KEYS = buildNodeParamKeys();

	private AdminNodeChecks() {
	}

	/**
	 * 镜像 admin 各处理器 {@code checkNodeParam}：返回错误文案列表，空表示通过。
	 * @param node 内部形状的节点（{@code {id, type, position, data:{type, input_params, output_params, node_param}}}）
	 * @param edges 内部形状的边列表（Judge / Classifier 的出边检查依赖它，必须传<b>整张图</b>的边）
	 * @return 错误文案列表（按 admin 添加的顺序：先输入检查、后本类型规则）；无错误返回空列表
	 */
	public static List<String> check(Map<String, Object> node, List<Map<String, Object>> edges) {
		List<String> errors = new ArrayList<>();
		String nodeId = asString(node.get("id"));
		String type = typeOf(node);

		switch (type == null ? "" : type) {
			case "LLM" -> checkLlm(node, errors);
			case "Retrieval" -> checkRetrieval(node, errors);
			case "Script" -> checkScript(node, errors);
			case "Judge" -> checkJudge(nodeId, node, edges, errors);
			case "Classifier" -> checkClassifier(node, errors);
			case "Iterator" -> checkIterator(node, errors);
			case "Parallel" -> checkBaseInput(node, errors);
			case "VariableHandle" -> checkVariableHandle(node, errors);
			case "VariableAssign" -> checkVariableAssign(node, errors);
			case "ParameterExtractor" -> checkParameterExtractor(node, errors);
			case "MCP" -> checkBaseInput(node, errors);
			case "API" -> checkApi(node, errors);
			case "Plugin" -> checkBaseInput(node, errors);
			case "AppComponent" -> checkBaseInput(node, errors);
			case "Output" -> checkOutput(node, errors);
			case "End" -> checkEnd(node, errors);
			// Start / Input / IteratorStart / IteratorEnd / ParallelStart / ParallelEnd 只有基类检查（恒通过）；
			// 其余类型（admin 没有处理器的码）没有规则可镜像
			default -> {
			}
		}
		return errors;
	}

	/**
	 * {@code nodeParam} 顶层键里不在 {@code nodeType} 允许集合内的那些（admin 运行时会静默忽略它们）。
	 * <p>
	 * 按 {@code nodeParam} 的插入顺序返回，结果稳定；{@code nodeParam} 为 {@code null} 时返回空列表；
	 * {@code nodeType} 不在 {@link #NODE_PARAM_KEYS} 里（未知类型）时视为允许集合为空，即它的每个键都会被报出。
	 * @param nodeType admin 节点类型码（如 {@code LLM}）
	 * @param nodeParam 该节点的 {@code node_param} 子树（可为 {@code null}）
	 * @return 不在允许集合内的顶层键
	 */
	public static List<String> unknownNodeParamKeys(String nodeType, Map<String, Object> nodeParam) {
		if (nodeParam == null) {
			return new ArrayList<>();
		}
		Set<String> allowed = NODE_PARAM_KEYS.getOrDefault(nodeType, Set.of());
		List<String> unknown = new ArrayList<>();
		for (String key : nodeParam.keySet()) {
			if (!allowed.contains(key)) {
				unknown.add(key);
			}
		}
		return unknown;
	}

	/**
	 * 各类型节点 {@code node_param} 允许的顶层键（来源：各处理器 {@code NodeParam} 类的
	 * {@code @JsonProperty} 与数据库样例）。
	 * @return 类型码 → 允许键集合
	 */
	private static Map<String, Set<String>> buildNodeParamKeys() {
		Map<String, Set<String>> keys = new LinkedHashMap<>();
		keys.put("Start", Set.of());
		keys.put("Input", Set.of());
		keys.put("LLM",
				Set.of("model_config", "prompt_content", "retry_config", "short_memory", "sys_prompt_content",
						"try_catch_config"));
		keys.put("Retrieval",
				Set.of("knowledge_base_ids", "prompt_strategy", "short_memory", "similarity_threshold", "top_k"));
		keys.put("Script",
				Set.of("retry_config", "script_content", "script_params", "script_type", "try_catch_config", "type"));
		keys.put("Judge", Set.of("branches"));
		keys.put("Classifier",
				Set.of("conditions", "instruction", "mode_switch", "model_config", "short_memory"));
		keys.put("Iterator",
				Set.of("block", "count_limit", "iterator_type", "terminations", "variable_parameters"));
		keys.put("Parallel", Set.of("batch_size", "block", "concurrent_size", "error_strategy"));
		keys.put("VariableAssign", Set.of("inputs"));
		keys.put("VariableHandle", Set.of("group_strategy", "groups", "json_params", "template_content", "type"));
		keys.put("API", Set.of("authorization", "body", "headers", "method", "output_type", "params", "retry_config",
				"timeout", "try_catch_config", "url"));
		keys.put("Plugin",
				Set.of("plugin_id", "plugin_name", "retry_config", "tool_id", "tool_name", "try_catch_config"));
		// MCP 的 NodeParam 只声明三个身份字段，但运行时按"原始 node_param Map"读取 retry_config 与
		// try_catch_config（AbstractExecuteProcessor:247、:312），且两个支持集都含 MCP
		// （CommonConfig.retrySupportNodeTypeSet / tryCatchSupportNodeTypeSet）。所以这两个键在 MCP 上
		// 是真实生效的，不能当未知键报出来；样例里的 MCP 节点只带三个身份字段，扫描发现不了这条。
		keys.put("MCP", Set.of("server_code", "server_name", "tool_name", "retry_config", "try_catch_config"));
		keys.put("ParameterExtractor", Set.of("extract_params", "instruction", "model_config", "short_memory"));
		keys.put("AppComponent", Set.of("code", "output_type", "short_memory", "stream_switch", "type"));
		keys.put("Output", Set.of("output", "stream_switch"));
		keys.put("End", Set.of("json_params", "output_type", "stream_switch", "text_template"));
		keys.put("IteratorStart", Set.of());
		keys.put("IteratorEnd", Set.of());
		keys.put("ParallelStart", Set.of());
		keys.put("ParallelEnd", Set.of());
		return java.util.Collections.unmodifiableMap(keys);
	}

	/** {@code LLMExecuteProcessor#checkNodeParam}（:360-373）；不调输入检查。 */
	private static void checkLlm(Map<String, Object> node, List<String> errors) {
		Map<String, Object> nodeParam = paramOf(node);
		Map<String, Object> modelConfig = asMap(nodeParam.get("model_config"));
		if (modelConfig == null || isBlank(asString(modelConfig.get("model_id")))) {
			errors.add("[modelConfig] is missing");
		}
		if (isBlank(asString(nodeParam.get("prompt_content"))) && isBlank(asString(nodeParam.get("sys_prompt_content")))) {
			errors.add("[User Prompt] and [System Prompt] are not empty at the same time");
		}
	}

	/**
	 * {@code RetrievalExecuteProcessor#checkNodeParam}（:175-190）。
	 * <p>
	 * 输入检查走的是本类<b>覆写</b>的 {@code checkInputParams}（:158-165）：{@code input_params} 为空或首项
	 * {@code value == null} → {@code Input is empty}——它替换了基类文案。
	 */
	private static void checkRetrieval(Map<String, Object> node, List<String> errors) {
		List<Map<String, Object>> inputParams = inputParamsOf(node);
		if (inputParams.isEmpty() || inputParams.get(0).get("value") == null) {
			errors.add("Input is empty");
		}
		Map<String, Object> nodeParam = paramOf(node);
		if (isEmptyList(nodeParam.get("knowledge_base_ids"))) {
			errors.add("[KnowledgeBase] is null");
		}
	}

	/** {@code ScriptExecuteProcessor#checkNodeParam}（:241-258）：基类输入检查 + script_content 非空。 */
	private static void checkScript(Map<String, Object> node, List<String> errors) {
		checkBaseInput(node, errors);
		if (isBlank(asString(paramOf(node).get("script_content")))) {
			errors.add("[Script] is empty");
		}
	}

	/**
	 * {@code JudgeExecuteProcessor#checkNodeParam}（:620-717）：基类输入检查 + 一段拼接文本。
	 * <p>
	 * 出边匹配用最终 handle：{@code source + "_" + 分支 id} 与 {@code source + "_default"}。源码那段拼接逻辑里
	 * 有三处要照源码来：[1] 非 default 分支一旦缺出边/缺条件就给自己加 {@code "No.<i>Branch configuration error："}
	 * 前缀；[2] 条件段里 {@code needSubPrefix} 一旦为真，后续每个条件都会被 {@code insert(0, ...)} 再插一遍前缀；
	 * [3] 右值那一处源码判的其实是 {@code left.getValue() == null}（源码自身的疏忽）——这一处本镜像保留判定实质、
	 * 并补上源码缺的 {@code left == null} 保护（见类注释），不是把崩溃也照抄。
	 * @param nodeId 节点 id
	 * @param node 内部形状节点
	 * @param edges 整张图的边
	 * @param errors 累积错误文案的列表
	 */
	private static void checkJudge(String nodeId, Map<String, Object> node, List<Map<String, Object>> edges,
			List<String> errors) {
		checkBaseInput(node, errors);
		Map<String, Object> nodeParam = paramOf(node);
		// admin 在 :628-629 无条件调 config.getBranches().stream()：branches 缺失（或 node_param 整个缺失）即空指针，
		// 没有文案可抄；下面两段循环都以 branches 为准，缺失时一条都不会报，所以必须在这里补一条。
		// 空数组不算缺失：admin 对空数组既不抛也不拦，镜像同样放行。下面的 return 在行为上是多余的
		// （branches 缺失时，后面两段循环本来就不会执行），留着只是为了读起来明确。
		if (nodeParam.get("branches") == null) {
			errors.add("[branches] is missing");
			return;
		}
		List<Map<String, Object>> branches = asList(nodeParam.get("branches"));

		List<Map<String, Object>> notDefault = new ArrayList<>();
		for (Map<String, Object> branch : branches) {
			if (!"default".equals(branch.get("id"))) {
				notDefault.add(branch);
			}
		}

		StringBuilder stringBuilder = new StringBuilder();
		if (!notDefault.isEmpty()) {
			for (int i = 0; i < notDefault.size(); i++) {
				boolean needPrefix = false;
				Map<String, Object> branch = notDefault.get(i);
				List<String> targetIds = targetIds(edges, nodeId, nodeId + "_" + branch.get("id"));
				if (targetIds.isEmpty()) {
					needPrefix = true;
					stringBuilder.append("There are one or more conditional branches with no subsequent nodes;\n");
				}
				List<Map<String, Object>> conditions = asList(branch.get("conditions"));
				if (conditions.isEmpty()) {
					needPrefix = true;
					stringBuilder.append("No conditions selected;\n");
				}
				else {
					StringBuilder subStringBuilder = new StringBuilder();
					boolean needSubPrefix = false;
					for (int j = 0; j < conditions.size(); j++) {
						Map<String, Object> condition = conditions.get(j);
						Map<String, Object> left = asMap(condition.get("left"));
						if (left == null || left.get("value") == null) {
							needSubPrefix = true;
							subStringBuilder.append("The left value is empty;\n");
						}
						String operator = asString(condition.get("operator"));
						if (isBlank(operator)) {
							needSubPrefix = true;
							subStringBuilder.append("Operator not selected;\n");
						}
						Map<String, Object> right = asMap(condition.get("right"));
						if (right == null || left == null || left.get("value") == null) {
							if (!isBlank(operator) && !JUDGE_OPERATORS_WITHOUT_RIGHT.stream()
								.anyMatch(code -> code.equalsIgnoreCase(operator))) {
								needSubPrefix = true;
								subStringBuilder.append("The left value is empty;\n");
							}
						}
						if (needSubPrefix) {
							subStringBuilder.insert(0, "No." + (j + 1) + "Condition configuration error：\n");
						}
					}
					String subStr = subStringBuilder.toString();
					if (!isBlank(subStr)) {
						stringBuilder.append(subStr);
					}
				}
				if (needPrefix) {
					stringBuilder.insert(0, "No." + (i + 1) + "Branch configuration error：\n");
				}
			}
		}

		for (Map<String, Object> branch : branches) {
			if ("default".equals(branch.get("id"))) {
				if (targetIds(edges, nodeId, nodeId + "_default").isEmpty()) {
					stringBuilder.append("[default] The conditional branch does not have a subsequent node;");
				}
				break;
			}
		}

		String errorInfo = stringBuilder.toString();
		if (!isBlank(errorInfo)) {
			errors.add(errorInfo);
		}
	}

	/** {@code ClassifierExecuteProcessor#checkNodeParam}（:538-575）。 */
	private static void checkClassifier(Map<String, Object> node, List<String> errors) {
		checkBaseInput(node, errors);
		Map<String, Object> nodeParam = paramOf(node);
		Map<String, Object> modelConfig = asMap(nodeParam.get("model_config"));
		if (modelConfig == null || isBlank(asString(modelConfig.get("model_id")))) {
			errors.add("[modelConfig] is missing");
		}
		StringBuilder stringBuilder = new StringBuilder();
		List<Map<String, Object>> conditions = asList(nodeParam.get("conditions"));
		if (conditions.isEmpty()) {
			stringBuilder.append("[conditions] is missing;\n");
		}
		else {
			for (int i = 0; i < conditions.size(); i++) {
				Map<String, Object> condition = conditions.get(i);
				if (!"default".equals(condition.get("id")) && isEmpty(asString(condition.get("subject")))) {
					stringBuilder.append("[conditions.").append(i).append(".subject] is missing;\n");
				}
			}
		}
		String errorInfo = stringBuilder.toString();
		if (!isBlank(errorInfo)) {
			errors.add(errorInfo);
		}
	}

	/** {@code IteratorExecuteProcessor#checkNodeParam}（:1117-1139）：基类输入检查 + iterator_type 的两种必填。 */
	private static void checkIterator(Map<String, Object> node, List<String> errors) {
		checkBaseInput(node, errors);
		int before = errors.size();
		Map<String, Object> nodeParam = paramOf(node);
		// NodeParam.iteratorType 的 Jackson 默认值是 byArray，缺键就按 byArray 处理（与 admin 一致；键显式为 null
		// 时用 admin 自己的 JsonUtils 实测也落到 byArray）
		String iteratorType = asString(nodeParam.get("iterator_type"));
		if (iteratorType == null) {
			iteratorType = "byArray";
		}
		if ("byArray".equals(iteratorType)) {
			if (inputParamsOf(node).isEmpty()) {
				errors.add("input_params is required");
			}
		}
		else if ("byCount".equals(iteratorType) && nodeParam.get("count_limit") == null) {
			errors.add("count_limit is required");
		}
		// admin 在 :1126 无条件调 nodeParam.getIteratorType()：node_param 整个缺失即空指针。上面两条规则只有 byArray
		// 且输入为空才会报，输入齐全时一条不报——补 admin 在 Output / End 上的原句，不让它放行；已报出时不叠加
		if (errors.size() == before && nodeParamIsNull(node)) {
			errors.add("[nodeParam] is null");
		}
	}

	/**
	 * {@code VariableHandleExecuteProcessor#checkNodeParam}（:247-265）：三者互斥的 else if 链；不调输入检查。
	 * <p>
	 * admin 在 {@code :250} 无条件调 {@code nodeParam.getType().equals(...)}：{@code type} 缺失（或整个
	 * {@code node_param} 缺失）即空指针，没有文案可抄。三个分支又是 else if 链，{@code type} 缺失时一条都不命中，
	 * 不补这条就会放行一个 admin 发布不了的节点。后面的 return 同理是多余的（三个分支对 null 都不命中）。
	 */
	private static void checkVariableHandle(Map<String, Object> node, List<String> errors) {
		Map<String, Object> nodeParam = paramOf(node);
		String type = asString(nodeParam.get("type"));
		if (type == null) {
			errors.add("[type] is missing");
			return;
		}
		if ("template".equals(type) && isBlank(asString(nodeParam.get("template_content")))) {
			errors.add("Text content is empty");
		}
		else if ("json".equals(type) && asList(nodeParam.get("json_params")).isEmpty()) {
			errors.add("No variables added");
		}
		else if ("group".equals(type) && asList(nodeParam.get("groups")).isEmpty()) {
			errors.add("Group content is empty");
		}
	}

	/** {@code VariableAssignExecuteProcessor#checkNodeParam}（:164-181）：不调输入检查。 */
	private static void checkVariableAssign(Map<String, Object> node, List<String> errors) {
		List<Map<String, Object>> inputs = asList(paramOf(node).get("inputs"));
		if (inputs.isEmpty()) {
			errors.add("No variables added");
		}
		for (Map<String, Object> pair : inputs) {
			// 源码在 left 为 null 时仍调 left.getValue()；本镜像做空值保护
			Map<String, Object> left = asMap(pair.get("left"));
			if (left == null || left.get("value") == null) {
				errors.add("[" + (left == null ? "" : asString(left.get("key"))) + "] is empty");
			}
		}
	}

	/** {@code ParameterExtractorExecuteProcessor#checkNodeParam}（:298-312）；不调输入检查。 */
	private static void checkParameterExtractor(Map<String, Object> node, List<String> errors) {
		Map<String, Object> nodeParam = paramOf(node);
		Map<String, Object> modelConfig = asMap(nodeParam.get("model_config"));
		if (modelConfig == null || isBlank(asString(modelConfig.get("model_id")))) {
			errors.add("[modelConfig] is missing");
		}
		if (isBlank(asString(nodeParam.get("instruction")))) {
			errors.add("[instruction] is empty");
		}
	}

	/** {@code APIExecuteProcessor#checkNodeParam}（:457-489）：params / headers 的输入检查 + method 枚举。 */
	private static void checkApi(Map<String, Object> node, List<String> errors) {
		Map<String, Object> nodeParam = paramOf(node);
		checkInputParamList(asList(nodeParam.get("params")), errors);
		checkInputParamList(asList(nodeParam.get("headers")), errors);
		String method = asString(nodeParam.get("method"));
		if (method == null || !API_METHODS.stream().anyMatch(m -> m.equalsIgnoreCase(method))) {
			errors.add("only POST/GET/PUT/DELETE/PATCH support");
		}
	}

	/** {@code OutputExecuteProcessor#checkNodeParam}（:235-248）：node_param 为 null 时短路。 */
	private static void checkOutput(Map<String, Object> node, List<String> errors) {
		if (nodeParamIsNull(node)) {
			errors.add("[nodeParam] is null");
			return;
		}
		if (isBlank(asString(paramOf(node).get("output")))) {
			errors.add("[output] is empty");
		}
	}

	/** {@code EndExecuteProcessor#checkNodeParam}（:250-269）：node_param 为 null 时短路；读 output_type。 */
	private static void checkEnd(Map<String, Object> node, List<String> errors) {
		if (nodeParamIsNull(node)) {
			errors.add("[nodeParam] is null");
			return;
		}
		Map<String, Object> nodeParam = paramOf(node);
		// OutputType.fromString：空白与不认识的值都落到 text
		String outputType = asString(nodeParam.get("output_type"));
		boolean json = "json".equalsIgnoreCase(outputType);
		if (!json && isBlank(asString(nodeParam.get("text_template")))) {
			errors.add("[output] is empty");
		}
		else if (json && asList(nodeParam.get("json_params")).isEmpty()) {
			errors.add("[output] is empty");
		}
	}

	/** 基类 {@code checkInputParams}（:867-884）作用于 {@code data.input_params}。 */
	private static void checkBaseInput(Map<String, Object> node, List<String> errors) {
		checkInputParamList(inputParamsOf(node), errors);
	}

	/**
	 * 基类 {@code checkInputParams} 的判定：列表里任一项 {@code value == null} → 一项文案；空列表通过。
	 * @param inputParams 待检查的输入项列表（空列表/缺键都按"无输入"通过；本类不会传 {@code null}）
	 * @param errors 累积错误文案的列表
	 */
	private static void checkInputParamList(List<Map<String, Object>> inputParams, List<String> errors) {
		if (inputParams.isEmpty()) {
			return;
		}
		for (Map<String, Object> inputParam : inputParams) {
			if (inputParam.get("value") == null) {
				errors.add(INPUT_PARAM_PREFIX + asString(inputParam.get("key")) + INPUT_PARAM_SUFFIX);
			}
		}
	}

	/**
	 * 收集 source 等于 {@code sourceId} 且 {@code sourceHandle} 等于 {@code handle} 的边的目标节点 id。
	 * @param edges 整张图的边（可为 {@code null}）
	 * @param sourceId 边起点的节点 id
	 * @param handle 期望的最终 handle（如 {@code Judge_zMrH_default}）
	 * @return 命中的目标节点 id 列表
	 */
	private static List<String> targetIds(List<Map<String, Object>> edges, String sourceId, String handle) {
		List<String> targets = new ArrayList<>();
		if (edges == null) {
			return targets;
		}
		for (Map<String, Object> edge : edges) {
			if (Objects.equals(sourceId, edge.get("source")) && Objects.equals(handle, edge.get("sourceHandle"))) {
				targets.add(asString(edge.get("target")));
			}
		}
		return targets;
	}

	/** 节点的 {@code data} 子树；没有 {@code data} 时返回空映射。 */
	@SuppressWarnings("unchecked")
	private static Map<String, Object> dataOf(Map<String, Object> node) {
		Object data = node.get("data");
		return data instanceof Map<?, ?> ? (Map<String, Object>) data : Map.of();
	}

	/** 节点的 {@code data.type}；没有返回 {@code null}。 */
	private static String typeOf(Map<String, Object> node) {
		return asString(dataOf(node).get("type"));
	}

	/**
	 * 节点的 {@code data.node_param}；没有这个键时返回<b>空映射</b>，永不返回 {@code null}。
	 * <p>
	 * 这是本类对 admin 源码空指针隐患的统一保护：{@code Judge} / {@code Classifier} / {@code Iterator} /
	 * {@code VariableHandle} / {@code VariableAssign} / {@code API} / {@code LLM} / {@code Retrieval} /
	 * {@code Script} / {@code ParameterExtractor} 的处理器都无条件解引用自己的 {@code NodeParam}，admin 在
	 * {@code node_param} 缺失时会抛 {@code NullPointerException}（发布直接失败）；镜像不模拟这次崩溃，而是把缺失
	 * 当成"空配置"继续按同一套规则判定，因此这十类都会报出错误：多数是各自的必填错误，{@code Judge} /
 * {@code Iterator} / {@code VariableHandle} 的规则在缺失时本来一条都不报，由各自方法里显式补一条（见类注释）。
 * {@code Output} / {@code End}
	 * 不适用这条：它们的处理器<b>显式</b>判 {@code nodeParam == null} 并报 {@code [nodeParam] is null}，
	 * 所以那两个类型仍用 {@link #nodeParamIsNull(Map)} 区分。
	 * @param node 内部形状节点
	 * @return {@code node_param} 子树，缺失时为空映射
	 */
	private static Map<String, Object> paramOf(Map<String, Object> node) {
		Map<String, Object> nodeParam = asMap(dataOf(node).get("node_param"));
		return nodeParam == null ? Map.of() : nodeParam;
	}

	/** {@code data.node_param} 是否缺失（只为 {@code Output} / {@code End} 的短路分支服务）。 */
	private static boolean nodeParamIsNull(Map<String, Object> node) {
		return asMap(dataOf(node).get("node_param")) == null;
	}

	/** 节点的 {@code data.input_params}；没有返回<b>空列表</b>，永不返回 {@code null}（调用方按 admin 的
	 * {@code CollectionUtils.isEmpty} 语义判空即可）。 */
	private static List<Map<String, Object>> inputParamsOf(Map<String, Object> node) {
		return asList(dataOf(node).get("input_params"));
	}

	/** 把值看成映射；不是映射（含 {@code null}）返回 {@code null}。 */
	@SuppressWarnings("unchecked")
	private static Map<String, Object> asMap(Object value) {
		return value instanceof Map<?, ?> ? (Map<String, Object>) value : null;
	}

	/** 把值看成映射列表；不是列表（含 {@code null}）返回空列表，列表里的非映射元素跳过。 */
	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> asList(Object value) {
		List<Map<String, Object>> list = new ArrayList<>();
		if (value instanceof List<?> raw) {
			for (Object element : raw) {
				if (element instanceof Map<?, ?>) {
					list.add((Map<String, Object>) element);
				}
			}
		}
		return list;
	}

	/** JSON 数组本身是否为空（不做元素类型过滤，元素是字符串的数组也要算非空）。 */
	private static boolean isEmptyList(Object value) {
		return !(value instanceof List<?> raw) || raw.isEmpty();
	}

	/** 值转字符串；非字符串（含 {@code null}）返回 {@code null}。 */
	private static String asString(Object value) {
		return value instanceof String text ? text : null;
	}

	/** 是否为空串或 {@code null}（对应 admin 的 {@code String.isEmpty()} 用法）。 */
	private static boolean isEmpty(String value) {
		return value == null || value.isEmpty();
	}

	/** 是否为 {@code null}、空串或只含空白（对应 admin 的 {@code StringUtils.isBlank}）。 */
	private static boolean isBlank(String value) {
		if (value == null) {
			return true;
		}
		for (int i = 0; i < value.length(); i++) {
			if (!Character.isWhitespace(value.charAt(i))) {
				return false;
			}
		}
		return true;
	}

}
