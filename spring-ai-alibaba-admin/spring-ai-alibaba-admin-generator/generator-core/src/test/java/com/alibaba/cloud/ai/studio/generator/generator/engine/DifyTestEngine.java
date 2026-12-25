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
package com.alibaba.cloud.ai.studio.generator.generator.engine;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.alibaba.cloud.ai.studio.generator.generator.GenerateError;
import com.alibaba.cloud.ai.studio.generator.generator.graph.PyRepr;
import com.alibaba.cloud.ai.studio.generator.generator.graph.ValidationContext;

/**
 * Dify 语义的测试引擎：<b>仅用于验证通用算法的移植，不是产品代码</b>。把 Dify runner 硬编码的引擎事实按原样搬过来，
 * 供任务 3–8 移植上游测试时当 {@link WorkflowEngine} 的实现（计划 4a 任务 2）。
 *
 * <p>
 * 每个方法都注明出处；行号是 Python 源文件按 {@code ast} 的 def → end_lineno 范围（控制者补充 A 节的校正行号）。
 *
 * <h3>未移植项</h3>
 * <ul>
 * <li><b>agent 输出契约</b>：{@code declares_native_agent_output}（runner.py:2551-2552 调用）依赖 pydantic 模型，
 * 不移植——agent 节点一律判为未声明。实现上整个 agent 分支被省略：没有其它分支会匹配 agent 节点的类型，链尾的
 * {@code return false} 正好给出"一律未声明"，所以也不需要 agent 的类型码常量（graphon 的
 * {@code BuiltinNodeTypes} 枚举不在本仓库，其成员字符串值没有直读证据——见 DifyEngineTest 顶部的常量注释）。</li>
 * <li><b>{@code _collect_unresolved_refs}</b>（runner.py:3612-3660）随校验器在任务 7 移植；这里只搬它的两个
 * <i>提示分支</i>（{@link #unresolvedReferenceHint}，runner.py:3649-3658）。</li>
 * </ul>
 *
 * <h3>有意的取舍（接口形状逼出来的，均已征得控制者裁决）</h3>
 * <ul>
 * <li><b>消毒计数器每次调用从 1 起算</b>：Dify 的 {@code fallback_seq} 是整图一次
 * {@code _sanitize_node_ids} 调用的函数内计数器（runner.py:2781、2789-2790），而
 * {@link #sanitizeNodeId(Map, Set)} 没有计数器参数——所以每次调用从 1 重新起算，只与 Dify 的"整图一次调用"在
 * 单个全非法 id 上等价；同一张图有多个全非法 id 时本引擎给 node_1、node_1_2（靠 used 冲突加后缀）而 Dify 给
 * node_1、node_2。DifyEngineTest 钉住了这一差异。</li>
 * <li><b>改写返回新树</b>：Dify 的 {@code _rewrite_variable_reference_in_data}（2346-2418）与
 * {@code _rewrite_refs_in_data}（2832-2857）都<b>原地</b>改写；接口约定这两个方法只读入参、返回新树
 * （WorkflowEngine Javadoc），所以这里实现成"逐层新建容器"的等价改写。</li>
 * <li><b>边装饰的容器类型从子节点印章读</b>：Dify 的 {@code _postprocess_graph} 先建整图的
 * {@code inner_node_to_parent} / {@code parent_type} 映射（runner.py:1916-1925）再算 isInIteration/isInLoop
 * （1969-1970）；{@link #decorateEdge} 只拿得到两个端点节点，所以容器类型改从子节点 data 上的印章读——那枚印章
 * 正是 {@code _assemble_parallel_graph} 盖的（1786-1790），两处事实对经过后处理的图恒一致；唯一分歧是 LLM
 * 直写了 parentId 而未经印章的图。</li>
 * </ul>
 *
 * @see dify/api/services/workflow_generation/runner.py
 * @see dify/api/services/workflow_generation/graph_normalizers.py
 * @see dify/api/services/dify_builder/native_http_output_contract.py
 * @see dify/api/services/dify_builder/native_api_output_contract.py
 */
public final class DifyTestEngine implements WorkflowEngine {

	// —— 节点类型码 ——

	// graphon.enums.BuiltinNodeTypes（runner.py:83 引入）不在本仓库、环境里也没装，成员字符串值没有直读证据
	// （事实表 task23-facts.md H 节）。按控制者裁决 C：不造枚举，只把用到的类型名写成常量，每个常量注明证据
	// 出处；没有证据的值一个不写（agent、end 等）。
	/** 上游测试写进 data.type：test_runner.py:4943、5652、6464（"start"）；另见 runner.py:3339 报错文案里的 'start'。 */
	private static final String TYPE_START = "start";
	/** 上游测试写进 data.type：test_runner.py:438、1610、2284（"end"）；另见 runner.py:3347 报错文案里的 'end'。 */
	private static final String TYPE_END = "end";
	/** 上游测试写进 data.type：test_runner.py:5542 等。 */
	private static final String TYPE_LLM = "llm";
	/** 上游测试写进 data.type：test_runner.py:5556。 */
	private static final String TYPE_CODE = "code";
	/** 上游测试写进 data.type：test_runner.py:5561。 */
	private static final String TYPE_KNOWLEDGE_RETRIEVAL = "knowledge-retrieval";
	/** 上游测试写进 data.type：test_runner.py:5566、2135。 */
	private static final String TYPE_PARAMETER_EXTRACTOR = "parameter-extractor";
	/** 上游测试写进 data.type：test_runner.py:5572。 */
	private static final String TYPE_HTTP_REQUEST = "http-request";
	/** 上游测试写进 data.type：test_runner.py:5575。 */
	private static final String TYPE_TEMPLATE_TRANSFORM = "template-transform";
	/** 上游测试写进 data.type：test_runner.py:5578、5686。 */
	private static final String TYPE_TOOL = "tool";
	/** 上游测试写进 data.type：test_runner.py:2139。 */
	private static final String TYPE_LIST_OPERATOR = "list-operator";
	/** 上游测试写进 data.type：test_runner.py:2119、2128；graph_normalizers.py:471 逐字比较。 */
	private static final String TYPE_HUMAN_INPUT = "human-input";
	/** graph_normalizers.py:471、589 逐字比较。 */
	private static final String TYPE_IF_ELSE = "if-else";
	/** graph_normalizers.py:471、591 逐字比较。 */
	private static final String TYPE_QUESTION_CLASSIFIER = "question-classifier";
	/** runner.py:1969 逐字比较；上游测试也写进 data.type（test_runner.py:2042、2865）。 */
	private static final String TYPE_ITERATION = "iteration";
	/** runner.py:1970 逐字比较；上游测试也写进 data.type（test_runner.py:1995）。 */
	private static final String TYPE_LOOP = "loop";
	/** 上游测试写进 data.type：test_runner.py:4765、4861、5670。 */
	private static final String TYPE_DOCUMENT_EXTRACTOR = "document-extractor";
	/** builder_prompts.py:161 的 snippet 键与 planner 提示词的节点类型清单（runner.py:231 引 BuiltinNodeTypes.AGENT）。 */
	private static final String TYPE_AGENT = "agent";
	/** 上游测试写进 data.type：test_runner.py:3546、5016。 */
	private static final String TYPE_VARIABLE_AGGREGATOR = "variable-aggregator";
	/**
	 * 配对推断，不是枚举直读：runner.py:2623-2624 把 VARIABLE_AGGREGATOR 与 LEGACY_VARIABLE_AGGREGATOR 并列成
	 * "都是聚合器"，而本仓库 native_api_output_contract.py:23、161 把 "variable-aggregator" 与
	 * "variable-assigner" 并列成两个聚合器类型字面量（前端 BlockEnum 亦然：web/app/components/workflow/types.ts
	 * VariableAssigner: 'variable-assigner'）。上游测试未覆盖此类型，若配对有误没有移植测试能发现。
	 */
	private static final String TYPE_LEGACY_VARIABLE_AGGREGATOR = "variable-assigner";

	// —— 词表与常量 ——

	/** Dify 自己合成、Planner 不得产出的标记类型（runner.py:1821 合成；3526 把它们排除出容器子节点）。 */
	private static final Set<String> GENERATOR_OWNED_MARKER_TYPES = Set.of("iteration-start", "loop-start");

	/** runner.py:3273 {@code _CONTAINER_TYPES = frozenset({ITERATION, LOOP})}（两成员的字面量另见 1969-1970）。 */
	private static final Set<String> CONTAINER_TYPES = Set.of(TYPE_ITERATION, TYPE_LOOP);

	/**
	 * {@code {{#id.var#}} 占位符的严格正则（runner.py:2156-2158），与运行时
	 * {@code graphon.runtime.variable_pool.VARIABLE_PATTERN} 一致；收割与校验都用它。
	 */
	private static final Pattern VAR_REF = Pattern
		.compile("\\{\\{#([a-zA-Z0-9_]{1,50})\\.([a-zA-Z_][a-zA-Z0-9_]{0,29}(?:\\.[a-zA-Z_][a-zA-Z0-9_]{0,29}){0,9})#\\}\\}");

	/**
	 * 宽松正则（runner.py:2165）——<b>只用于改写</b>，绝不做校验：node-id 槽放行任意字符（除 .、#、{、}），
	 * 这样才能改写 {{#node-1.var#}} 这类运行时永远解析不了的写法。
	 */
	private static final Pattern LENIENT_VAR_REF = Pattern.compile("\\{\\{#([^#.{}]+)\\.([^#]+)#\\}\\}");

	/** 运行时占位符正则在 id 槽拒绝的字符（runner.py:2169）；id 里出现的都要被消毒掉。 */
	private static final Pattern INVALID_ID_CHARS = Pattern.compile("[^a-zA-Z0-9_]");

	/**
	 * data 里存"另一个节点 id"的字段（runner.py:2173 frozenset；顺序在 frozenset 里无意义，这里按计划 4a
	 * L352 给出的顺序固定，便于确定性地做最长优先替换）。
	 */
	private static final List<String> ID_FIELDS = List.of("start_node_id", "iteration_id", "loop_id", "parentId");

	/**
	 * 子树里不会有 [node_id, var] 选择器的 data 键（runner.py:2193-2205）；闸门被子树继承。
	 */
	private static final Set<String> NON_SELECTOR_LIST_KEYS = Set.of("default", "options", "allowed_file_types",
			"allowed_file_extensions", "allowed_file_upload_methods", "structured_output", "required", "enum", "type");

	/** runner.py 模块级常量（185）：LLM 引擎恒定发布的输出名。 */
	private static final Set<String> LLM_ENGINE_OUTPUTS = Set.of("text", "reasoning_content", "usage", "finish_reason",
			"files");

	/** runner.py 模块级常量（190）。 */
	private static final String STRUCTURED_OUTPUT = "structured_output";

	/** runner.py 模块级常量（206）：只有这两类 start 输入下面还有东西可寻址。 */
	private static final Set<String> ADDRESSABLE_START_VARIABLE_TYPES = Set.of("file", "json_object");

	/** runner.py:209-216 {@code _MODEL_NODE_TYPES}（BuiltinNodeTypes.LLM / QUESTION_CLASSIFIER / PARAMETER_EXTRACTOR）。 */
	private static final Set<String> MODEL_NODE_TYPES = Set.of(TYPE_LLM, TYPE_QUESTION_CLASSIFIER,
			TYPE_PARAMETER_EXTRACTOR);

	/**
	 * runner.py:225-234 {@code _DECLARABLE_OUTPUT_NODE_TYPES}（CODE / PARAMETER_EXTRACTOR / HUMAN_INPUT /
	 * LLM / AGENT / LOOP）；TYPE_AGENT 的字面量证据：builder_prompts.py:161 的 snippet 键与 planner 提示词的
	 * 节点类型清单（上游测试未覆盖，若字面量有误没有移植测试能发现）。
	 */
	private static final Set<String> DECLARABLE_OUTPUT_NODE_TYPES = Set.of(TYPE_CODE, TYPE_PARAMETER_EXTRACTOR,
			TYPE_HUMAN_INPUT, TYPE_LLM, TYPE_AGENT, TYPE_LOOP);

	/**
	 * 已知的输出名笔误 → 真实输出（runner.py:2641-2656，键是 (node_type, wrong_name) 二元组，这里拼成一个键）。
	 * 已知 API 与 code/simple_code 契约在 aliasedOutput 里被排除（2643）。
	 */
	private static final Map<String, String> OUTPUT_ALIASES = Map.of(TYPE_TOOL + "\nresult", "text",
			TYPE_LLM + "\n__structured_output__", "text", TYPE_LLM + "\n__structured_output", "text",
			TYPE_LLM + "\nstructured_output", "text", TYPE_LLM + "\noutput", "text", TYPE_LLM + "\nresult", "text");

	/** native api 工具只认这三个整体信封根（native_api_output_contract.py:13 {@code _NATIVE_OUTPUTS}）。 */
	private static final Set<String> NATIVE_OUTPUTS = Set.of("text", "json", "files");

	/** http-request 的固定输出根（native_http_output_contract.py:14-15 {@code _OUTPUT_TYPES}/{@code _OUTPUT_ROOTS}）。 */
	private static final Set<String> HTTP_OUTPUT_ROOTS = Set.of("body", "status_code", "headers", "files");

	/** native_api_output_contract.py:73-80 {@code native_api_output_error_hint()}——逐字照抄（追加到未解析引用详情后）。 */
	private static final String NATIVE_API_HINT = "; native api tools expose only the standard roots text, files, json. "
			+ "The json output is an array of message payloads, not named response fields; text is scalar. "
			+ "Pass the whole json or text envelope to a native Code node, explicitly parse and validate "
			+ "the response there, and declare typed outputs before consuming business fields.";

	/** runner.py:3653-3658——builtin code/simple_code 工具的提示，逐字照抄（追加到未解析引用详情后）。 */
	private static final String SIMPLE_CODE_HINT = "; builtin/code/simple_code exposes only the standard roots text, "
			+ "files, json. Printed JSON remains scalar text and does not declare named fields. "
			+ "Use a native Code node with declared typed outputs (for example boolean valid and array items), "
			+ "or explicitly parse the text into declared typed outputs before consuming those fields.";

	// —— 分支 handle 的常量（graph_normalizers.py） ——

	/** Planner 给 if-else 两臂用的名字（graph_normalizers.py:456-458）。 */
	private static final Set<String> ELSE_ALIASES = Set.of("else", "otherwise", "default", "no", "not", "elsebranch",
			"else_branch", "false_branch", "falsebranch");

	/**（graph_normalizers.py:459-461）。 */
	private static final Set<String> IF_ALIASES = Set.of("if", "then", "yes", "true_branch", "truebranch", "if_branch",
			"ifbranch", "case", "case1", "case_1");

	/** graph_normalizers.py:471——节点自己声明命名 handle 的类型。 */
	private static final Set<String> NAMED_BRANCH_TYPES = Set.of("if-else", "question-classifier", "human-input");

	/** human-input 的隐式超时臂（graph_normalizers.py:478，即 core.workflow.nodes.human_input.constants.TIMEOUT_HANDLE）。 */
	private static final String HUMAN_INPUT_TIMEOUT_HANDLE = "__timeout";

	/** Planner 可能给隐式超时臂用的名字（graph_normalizers.py:480-482）。 */
	private static final Set<String> HUMAN_INPUT_TIMEOUT_ALIASES = Set.of("timeout", "time_out", "timed_out", "timedout",
			"on_timeout", "expired", "expire", "expiry");

	/** fail-branch 节点成功臂的名字（graph_normalizers.py:490）——只在非分支类型节点上加。 */
	private static final Set<String> FAIL_BRANCH_SUCCESS_ALIASES = Set.of("success", "ok", "next", "on_success");

	/** fail-branch 节点失败臂的名字（graph_normalizers.py:495-510）——任何 fail-branch 节点都加。 */
	private static final Set<String> FAIL_BRANCH_FAILURE_ALIASES = Set.of("fail", "failure", "failed", "error",
			"on_error", "on_failure", "exception", "fail_branch", "failbranch", "error_branch", "on_fail", "fallback");

	/** 分配键位时不计入"未用"的键（graph_normalizers.py:524）。 */
	private static final Set<String> UNCOUNTED_UNUSED_KEYS = Set.of(HUMAN_INPUT_TIMEOUT_HANDLE, "fail-branch");

	/** 前缀匹配的最短词干（graph_normalizers.py:465，"no" 不得吞掉 "nothing"）。 */
	private static final int MIN_STEM = 3;

	/** 布局常量（runner.py:128-134）。 */
	private static final double NODE_X_OFFSET = 80;

	/**（runner.py:129）。 */
	private static final double NODE_X_STEP = 320;

	/**（runner.py:130）。 */
	private static final double NODE_Y = 280;

	/**（runner.py:134）。 */
	private static final double NODE_Y_STEP = 160;

	/** 默认视口（runner.py:135）。 */
	private static final Map<String, Object> DEFAULT_VIEWPORT = viewPort();

	/** 默认节点尺寸（runner.py:136-137）。 */
	private static final int DEFAULT_NODE_WIDTH = 244;

	/**（runner.py:137）。 */
	private static final int DEFAULT_NODE_HEIGHT = 100;

	private static Map<String, Object> viewPort() {
		Map<String, Object> viewport = new LinkedHashMap<>();
		viewport.put("x", 0.0);
		viewport.put("y", 0.0);
		viewport.put("zoom", 0.7);
		return viewport;
	}

	// —— 词表 ——

	@Override
	public Set<String> generatorOwnedMarkerTypes() {
		return GENERATOR_OWNED_MARKER_TYPES;
	}

	@Override
	public Set<String> containerTypes() {
		return CONTAINER_TYPES;
	}

	/**
	 * runner.py:1803-1828：Dify 只有起始标记（iteration → iteration-start、loop → loop-start），没有结束标记——
	 * {@code start=false} 与未知类型都返回 {@code null}。
	 */
	@Override
	public String containerMarkerType(String containerType, boolean start) {
		if (!start) {
			return null;
		}
		if (TYPE_ITERATION.equals(containerType)) {
			return "iteration-start";
		}
		if (TYPE_LOOP.equals(containerType)) {
			return "loop-start";
		}
		return null;
	}

	/** runner.py:3533 的报错文案 "is not an iteration or loop node"。 */
	@Override
	public String containerKindPhrase() {
		return "an iteration or loop";
	}

	/** runner.py:3334（比较 START 成员；字面量证据见 TYPE_START 的注释）。 */
	@Override
	public String startNodeType() {
		return TYPE_START;
	}

	/**
	 * runner.py:3343-3348 按模式区分：advanced-chat → answer，否则 end。接口方法没有 mode 参数。
	 * <p>
	 * 取 <b>workflow</b> 语义返回 {@code end}：上游 129 个用例写 {@code mode="workflow"}（终止节点 {@code end}），
	 * 只有 5 个写 {@code mode="advanced-chat"}，且它们全部落在未移植清单里。任务 2 的 D1 裁决取 advanced-chat
	 * 语义，在任务 7 端到端合并时被实测推翻——那会让全部 workflow 用例报
	 * {@code MISSING_TERMINAL}（本引擎是测试域夹具，只在移植测试里用）。
	 */
	@Override
	public String workflowTerminalType() {
		return TYPE_END;
	}

	// —— id ——

	/**
	 * runner.py:2779、2784：id 是 str 且 {@code [^a-zA-Z0-9_]} 不中即合法。空串因此<b>合法</b>；非字符串 id 不合法
	 * （2778 的 isinstance 过滤把它整个筛掉）。注意这与 {@code ^[a-zA-Z0-9_]+$} 有可测差别（DifyEngineTest 钉住）。
	 */
	@Override
	public boolean isValidNodeId(Map<String, Object> node) {
		if (node == null) {
			return false;
		}
		return node.get("id") instanceof String id && !INVALID_ID_CHARS.matcher(id).find();
	}

	/**
	 * runner.py:2786-2798 的单节点部分：剥离非法字符；剥完为空则 {@code node_N}，N 是<b>本次调用</b>的计数器
	 * （接口没有计数器参数，每次调用从 1 起算——见类 Javadoc 的取舍说明；Dify 的 N 是整图一次调用的函数内计数器，
	 * 2781、2789-2790）；与 {@code used} 冲突时依次试 {@code base_2}、{@code base_3}…（2791-2795），选中即加入
	 * {@code used}。按接口约定本方法不写 {@code node["id"]}（NodeIdSanitizer 统一落盘）；对合法 id 原样返回。
	 */
	@Override
	public String sanitizeNodeId(Map<String, Object> node, Set<String> used) {
		Object old = node.get("id");
		if (!(old instanceof String oldId) || !INVALID_ID_CHARS.matcher(oldId).find()) {
			// 接口契约：只对不合法的节点调用；合法 id 在 Dify 的整图调用里也只是 continue（2784-2785）
			return old instanceof String s ? s : null;
		}
		String base = INVALID_ID_CHARS.matcher(oldId).replaceAll("");
		if (base.isEmpty()) {
			// id 全是非法字符（如"节点"、"--"）→ node_N，每次调用从 1 重新起算（控制者裁决 A）
			base = "node_1";
		}
		String candidate = base;
		int suffix = 2;
		while (used.contains(candidate)) {
			candidate = base + "_" + suffix;
			suffix++;
		}
		used.add(candidate);
		return candidate;
	}

	/** runner.py:1804：{@code start_id = f"{node_id}start"}——标记 id = 容器 id + "start"（1852 同式）。 */
	@Override
	public String markerNodeId(String containerId, String markerType) {
		return containerId + "start";
	}

	/** runner.py:2173（内容）+ 计划 4a L352（顺序）。 */
	@Override
	public List<String> dataIdFields() {
		return ID_FIELDS;
	}

	// —— 引用 ——

	/**
	 * runner.py:2421-2474 {@code _collect_refs_in_data}：字符串按严格正则收割占位符（组 1、组 2 各自 strip 后
	 * 非空才收）；dict 逐键递归、{@code _NON_SELECTOR_LIST_KEYS} 之下的子树关掉选择器闸；list 在闸开着且全是
	 * 字符串时——二元列表收选择器、中段是 structured_output 的三元列表收三段选择器（收成
	 * {@code structured_output.<field>}，不管目标是什么类型——2457-2469），随后逐元素原闸递归。
	 */
	@Override
	public void collectRefs(Object value, Set<Ref> out) {
		collectRefs(value, out, true);
	}

	private void collectRefs(Object value, Set<Ref> out, boolean allowSelector) {
		if (value instanceof String text) {
			Matcher matcher = VAR_REF.matcher(text);
			while (matcher.find()) {
				String nodeId = matcher.group(1).strip();
				String var = matcher.group(2).strip();
				if (!nodeId.isEmpty() && !var.isEmpty()) {
					out.add(new Ref(nodeId, var));
				}
			}
			return;
		}
		if (value instanceof Map<?, ?> map) {
			for (Map.Entry<?, ?> entry : map.entrySet()) {
				boolean nextAllow = allowSelector && !NON_SELECTOR_LIST_KEYS.contains(String.valueOf(entry.getKey()));
				collectRefs(entry.getValue(), out, nextAllow);
			}
			return;
		}
		if (value instanceof List<?> list) {
			if (allowSelector && allStrings(list)) {
				if (list.size() == 2) {
					String nodeId = ((String) list.get(0)).strip();
					String var = ((String) list.get(1)).strip();
					if (!nodeId.isEmpty() && !var.isEmpty()) {
						out.add(new Ref(nodeId, var));
					}
				}
				else if (list.size() == 3 && ((String) list.get(1)).strip().equals(STRUCTURED_OUTPUT)) {
					// 引擎用三段选择器寻址 llm 的结构化输出；收割成与等价占位符相同的点尾名（2450-2455）。
					// 收割不看目标类型——指向别处的这类选择器必须报出来而不是跳过（2457-2469）。
					String nodeId = ((String) list.get(0)).strip();
					String field = ((String) list.get(2)).strip();
					if (!nodeId.isEmpty() && !field.isEmpty()) {
						out.add(new Ref(nodeId, STRUCTURED_OUTPUT + "." + field));
					}
				}
			}
			for (Object item : list) {
				collectRefs(item, out, allowSelector);
			}
		}
	}

	/**
	 * runner.py:2346-2418 {@code _rewrite_variable_reference_in_data} 的等价移植，默认参数
	 * {@code allow_selector=true}、{@code target_is_llm=false}。Dify 原地改写，接口要求返回新树——实现成逐层新建
	 * 容器（见类 Javadoc）。占位符只改 (node_id, old_variable) 完全相等的写法（2366）；选择器两侧 strip 后比较
	 * （2384-2388）；三段 structured_output 选择器的改写照抄收割的闸（llm 目标 + 中段），但接口不暴露
	 * {@code target_is_llm}，恒为 false（2402-2408 的注释解释了为什么这个闸承载作用）。
	 */
	@Override
	public Object rewriteVariable(Object value, String nodeId, String oldVariable, String newVariable) {
		return rewriteVariable(value, nodeId, oldVariable, newVariable, true, false);
	}

	private Object rewriteVariable(Object value, String nodeId, String oldVariable, String newVariable,
			boolean allowSelector, boolean targetIsLlm) {
		if (value instanceof String text) {
			StringBuilder out = new StringBuilder();
			Matcher matcher = VAR_REF.matcher(text);
			int copied = 0;
			while (matcher.find()) {
				out.append(text, copied, matcher.start());
				if (matcher.group(1).equals(nodeId) && matcher.group(2).equals(oldVariable)) {
					out.append("{{#").append(nodeId).append('.').append(newVariable).append("#}}");
				}
				else {
					out.append(matcher.group());
				}
				copied = matcher.end();
			}
			out.append(text.substring(copied));
			return out.toString();
		}
		if (value instanceof Map<?, ?> map) {
			Map<String, Object> out = new LinkedHashMap<>();
			for (Map.Entry<?, ?> entry : map.entrySet()) {
				String key = String.valueOf(entry.getKey());
				boolean nextAllow = allowSelector && !NON_SELECTOR_LIST_KEYS.contains(key);
				out.put(key, rewriteVariable(entry.getValue(), nodeId, oldVariable, newVariable, nextAllow,
						targetIsLlm));
			}
			return out;
		}
		if (value instanceof List<?> list) {
			if (allowSelector && allStrings(list)) {
				List<String> segments = list.stream().map(item -> ((String) item).strip()).toList();
				if (segments.size() == 2 && segments.get(0).equals(nodeId) && segments.get(1).equals(oldVariable)) {
					List<Object> replaced = new ArrayList<>();
					replaced.add(nodeId);
					replaced.add(newVariable);
					return replaced;
				}
				// 三段 structured_output 选择器：改写与收割同闸（llm 目标 + 中段），替换恒是两段（2396-2408）。
				if (targetIsLlm && segments.size() == 3 && segments.get(1).equals(STRUCTURED_OUTPUT)
						&& segments.get(0).equals(nodeId)
						&& (STRUCTURED_OUTPUT + "." + segments.get(2)).equals(oldVariable)) {
					List<Object> replaced = new ArrayList<>();
					replaced.add(nodeId);
					replaced.add(newVariable);
					return replaced;
				}
			}
			List<Object> out = new ArrayList<>(list.size());
			for (Object item : list) {
				out.add(rewriteVariable(item, nodeId, oldVariable, newVariable, allowSelector, targetIsLlm));
			}
			return out;
		}
		return value;
	}

	/**
	 * runner.py:2832-2864（{@code _rewrite_refs_in_data} + {@code _rewrite_var_ref}）的等价移植，id_map 是
	 * 单对 {oldId: newId}（整图的成对改写由调用方逐对驱动；最长优先替换在单对下自然成立，2841 的排序键）。
	 * Dify 原地改写，接口要求返回新树——实现成逐层新建容器（见类 Javadoc）。id 字段先做字符串替换（结果喂给
	 * 下一轮，2844），再落到占位符/选择器分支（2845-2854）；二元选择器只在首元素<b>精确</b>命中时改（2850）；
	 * 其余子树递归（2853-2854、2855-2857）。
	 */
	@Override
	public Object rewriteId(Object value, String oldId, String newId) {
		return rewriteRefsInData(value, oldId, newId);
	}

	private Object rewriteRefsInData(Object value, String oldId, String newId) {
		if (value instanceof Map<?, ?> map) {
			Map<String, Object> out = new LinkedHashMap<>();
			for (Map.Entry<?, ?> entry : map.entrySet()) {
				String key = String.valueOf(entry.getKey());
				Object v = entry.getValue();
				if (ID_FIELDS.contains(key) && v instanceof String idValue) {
					// 直接 id 字段——先替换（单对即最长优先），2837-2844
					if (idValue.contains(oldId)) {
						idValue = idValue.replace(oldId, newId);
					}
					v = idValue;
				}
				if (v instanceof String text) {
					String rewritten = rewriteVarRefs(text, oldId, newId);
					out.put(key, rewritten);
				}
				else if (v instanceof List<?> list && list.size() == 2 && list.get(0) instanceof String head
						&& list.get(1) instanceof String tail && head.equals(oldId)) {
					// 二元 [node-id, var] 选择器：首元素精确命中才改（2850-2852）
					List<Object> replaced = new ArrayList<>();
					replaced.add(newId);
					replaced.add(tail);
					out.put(key, replaced);
				}
				else {
					out.put(key, rewriteRefsInData(v, oldId, newId));
				}
			}
			return out;
		}
		if (value instanceof List<?> list) {
			List<Object> out = new ArrayList<>(list.size());
			for (Object item : list) {
				out.add(rewriteRefsInData(item, oldId, newId));
			}
			return out;
		}
		return value;
	}

	/** runner.py:2859-2864 {@code _rewrite_var_ref}：宽松正则改写，点尾原样保留（2165 的 {@code [^#]+}）。 */
	private String rewriteVarRefs(String text, String oldId, String newId) {
		Matcher matcher = LENIENT_VAR_REF.matcher(text);
		StringBuilder out = new StringBuilder();
		int copied = 0;
		while (matcher.find()) {
			out.append(text, copied, matcher.start());
			String nodeId = matcher.group(1);
			String rest = matcher.group(2);
			String mapped = nodeId.equals(oldId) ? newId : nodeId;
			out.append("{{#").append(mapped).append('.').append(rest).append("#}}");
			copied = matcher.end();
		}
		out.append(text.substring(copied));
		return out.toString();
	}

	/** runner.py:2248-2251、2261-2264、3634-3636：advanced-chat 语义下只有 sys 恒定可解析。 */
	@Override
	public boolean alwaysResolved(String nodeId) {
		return "sys".equals(nodeId);
	}

	/** runner.py:3635：Dify 只特殊处理 sys 一个命名空间（advanced-chat 语义），一律视为已声明；其余不是命名空间。 */
	@Override
	public Optional<Boolean> namespaceStatus(Map<String, Object> graph, String nodeId, String variable) {
		if ("sys".equals(nodeId)) {
			return Optional.of(true);
		}
		return Optional.empty();
	}

	/**
	 * runner.py:2504-2634 {@code _declares_variable}。var 可带点：按第一段切根与尾（2523 partition）。agent 分支
	 * （2551-2552）不移植——agent 节点一律未声明（见类 Javadoc）。
	 */
	@Override
	public boolean declaresVariable(Map<String, Object> node, String variable) {
		Map<String, Object> data = orEmptyMap(node.get("data"));
		String nodeType = pyStr(data.get("type"));
		String var = variable == null ? "" : variable;
		int dot = var.indexOf('.');
		String root = dot < 0 ? var : var.substring(0, dot);
		String tail = dot < 0 ? "" : var.substring(dot + 1);
		if (TYPE_START.equals(nodeType)) {
			Map<String, Object> declared = null;
			for (Object item : orEmptyList(data.get("variables"))) {
				if (item instanceof Map<?, ?> v && root.equals(v.get("variable"))) {
					declared = asMap(v);
					break;
				}
			}
			if (declared == null) {
				return false;
			}
			// 只有 file / json_object 输入下面还有东西可寻址；其余是标量（2531-2534）
			return tail.isEmpty() || ADDRESSABLE_START_VARIABLE_TYPES.contains(pyStr(firstTruthy(declared.get("type"), "")));
		}
		if (TYPE_LLM.equals(nodeType)) {
			// 引擎恒定输出直接放行（2545-2546）；structured_output 是唯一对象输出，schema 属性不是平铺输出
			// （2536-2544、2550）
			if (LLM_ENGINE_OUTPUTS.contains(var)) {
				return true;
			}
			return STRUCTURED_OUTPUT.equals(root) && !llmIsSchemaLess(data);
		}
		if (TYPE_CODE.equals(nodeType)) {
			return orEmptyMap(data.get("outputs")).containsKey(root);
		}
		if (TYPE_KNOWLEDGE_RETRIEVAL.equals(nodeType)) {
			return "result".equals(root);
		}
		if (TYPE_PARAMETER_EXTRACTOR.equals(nodeType)) {
			for (Object item : orEmptyList(data.get("parameters"))) {
				if (item instanceof Map<?, ?> p && root.equals(p.get("name"))) {
					return true;
				}
			}
			return false;
		}
		if (TYPE_HTTP_REQUEST.equals(nodeType)) {
			return declaresHttpOutput(var);
		}
		if (TYPE_TEMPLATE_TRANSFORM.equals(nodeType)) {
			return "output".equals(root);
		}
		if (TYPE_TOOL.equals(nodeType)) {
			if (isNativeApiTool(data)) {
				return declaresNativeApiOutput(var);
			}
			if (isBuiltinSimpleCode(data)) {
				// simple_code.py 只产文本消息；打印的 JSON 仍是标量文本（2566-2570）
				return ("text".equals(root) || "files".equals(root) || "json".equals(root))
						&& !("text".equals(root) && !tail.isEmpty());
			}
			// 其它供应方可能发声明过或动态 VARIABLE 输出：标准信封放行、读不到 properties 时兜底放行（2571-2580）
			if ("text".equals(root) || "files".equals(root) || "json".equals(root)) {
				return true;
			}
			Map<String, Object> properties = mapProperty(data.get("output_schema"), "properties");
			if (properties == null || properties.isEmpty()) {
				return true;
			}
			return properties.containsKey(root);
		}
		if (TYPE_ITERATION.equals(nodeType)) {
			// iteration 发布 output / item / index 三个名字（2581-2599）
			return "output".equals(root) || "item".equals(root) || "index".equals(root);
		}
		if (TYPE_LOOP.equals(nodeType)) {
			// loop 与 iteration 不同形：没有 item / index（2600-2616）
			if ("output".equals(root) || "loop_round".equals(root)) {
				return true;
			}
			if (orEmptyMap(data.get("outputs")).containsKey(root)) {
				return true;
			}
			for (Object item : orEmptyList(data.get("loop_variables"))) {
				if (item instanceof Map<?, ?> v && root.equals(v.get("label"))) {
					return true;
				}
			}
			return false;
		}
		if (TYPE_QUESTION_CLASSIFIER.equals(nodeType)) {
			return "class_id".equals(root) || "class_name".equals(root);
		}
		if (TYPE_DOCUMENT_EXTRACTOR.equals(nodeType)) {
			// 唯一 text 输出（2619-2622）
			return "text".equals(root);
		}
		if (TYPE_VARIABLE_AGGREGATOR.equals(nodeType) || TYPE_LEGACY_VARIABLE_AGGREGATOR.equals(nodeType)) {
			return "output".equals(root);
		}
		if (TYPE_LIST_OPERATOR.equals(nodeType)) {
			return "result".equals(root) || "first_record".equals(root) || "last_record".equals(root);
		}
		if (TYPE_HUMAN_INPUT.equals(nodeType)) {
			for (Object item : orEmptyList(data.get("inputs"))) {
				if (item instanceof Map<?, ?> v && root.equals(v.get("output_variable_name"))) {
					return true;
				}
			}
			return false;
		}
		// 其它类型（if-else、iteration-start、loop-start、agent…）不产出自己的输出（2632-2634）
		return false;
	}

	/**
	 * runner.py:2678-2697 {@code _aliased_output}。{@code http_producer_is_unique} 接口不暴露，恒取缺省 true
	 * （2678 的 keyword 缺省）。
	 */
	@Override
	public String aliasedOutput(Map<String, Object> node, String variable) {
		Map<String, Object> data = orEmptyMap(node.get("data"));
		String nodeType = pyStr(data.get("type"));
		// 2683：原生 API 工具与内置 code/simple_code 走各自契约；data.type 不是 str 也没有别名表可查
		if (isNativeApiTool(data) || isBuiltinSimpleCode(data) || !(data.get("type") instanceof String)) {
			return null;
		}
		if (TYPE_HTTP_REQUEST.equals(nodeType)) {
			return aliasedHttpOutput(data, variable, true);
		}
		String replacement = OUTPUT_ALIASES.get(nodeType + "\n" + variable);
		if (replacement == null) {
			return null;
		}
		if (TYPE_LLM.equals(nodeType) && !llmIsSchemaLess(data)) {
			// 真开了结构化输出的 LLM 可能真有同名 schema 属性；只有 schema-less 的节点才改写（2690-2694）
			return null;
		}
		if (declaresVariable(node, replacement)) {
			return replacement;
		}
		return null;
	}

	/**
	 * runner.py:2700-2749 {@code _sole_declared_variable}。LLM 看 schema-less（不是只看 schema 在不在，
	 * 2704-2711）；code 恒不猜（2712-2716）；parameter-extractor / human-input 唯一输出才给（2717-2732）；
	 * iteration 与 loop 有意缺席——多输出类型不猜（2735-2741）。
	 */
	@Override
	public String soleDeclaredVariable(Map<String, Object> node) {
		Map<String, Object> data = orEmptyMap(node.get("data"));
		Object typeValue = data.get("type");
		if (TYPE_LLM.equals(pyStr(typeValue))) {
			return llmIsSchemaLess(data) ? "text" : null;
		}
		if (TYPE_CODE.equals(pyStr(typeValue))) {
			return null;
		}
		if (TYPE_PARAMETER_EXTRACTOR.equals(pyStr(typeValue))) {
			List<String> parameters = new ArrayList<>();
			for (Object item : orEmptyList(data.get("parameters"))) {
				if (item instanceof Map<?, ?> p && p.get("name") instanceof String name) {
					parameters.add(name);
				}
			}
			return parameters.size() == 1 ? parameters.get(0) : null;
		}
		if (TYPE_HUMAN_INPUT.equals(pyStr(typeValue))) {
			List<String> humanOutputs = new ArrayList<>();
			for (Object item : orEmptyList(data.get("inputs"))) {
				if (item instanceof Map<?, ?> v && v.get("output_variable_name") instanceof String name) {
					humanOutputs.add(name);
				}
			}
			return humanOutputs.size() == 1 ? humanOutputs.get(0) : null;
		}
		if (!(typeValue instanceof String)) {
			return null;
		}
		// 单输出类型表（2742-2749）
		if (TYPE_KNOWLEDGE_RETRIEVAL.equals(typeValue)) {
			return "result";
		}
		if (TYPE_TEMPLATE_TRANSFORM.equals(typeValue)) {
			return "output";
		}
		if (TYPE_DOCUMENT_EXTRACTOR.equals(typeValue)) {
			return "text";
		}
		if (TYPE_VARIABLE_AGGREGATOR.equals(typeValue) || TYPE_LEGACY_VARIABLE_AGGREGATOR.equals(typeValue)) {
			return "output";
		}
		return null;
	}

	/**
	 * runner.py:3101-3116 {@code _inject_start_variable}（原地修改，与 Dify 一致）：已有同名声明则不动（3105-3106）；
	 * 新声明是 paragraph / required / max_length 4096 / options []，label 由 {@code _label_from_variable}
	 * （3709-3714）推出。
	 */
	@Override
	public void injectStartVariable(Map<String, Object> startNode, String variable) {
		Map<String, Object> data = setDefault(startNode, "data", new LinkedHashMap<>());
		List<Object> existing = setDefault(data, "variables", new ArrayList<>());
		for (Object item : existing) {
			if (item instanceof Map<?, ?> v && variable.equals(v.get("variable"))) {
				return;
			}
		}
		Map<String, Object> declaration = new LinkedHashMap<>();
		declaration.put("variable", variable);
		declaration.put("label", labelFromVariable(variable));
		declaration.put("type", "paragraph");
		declaration.put("required", true);
		declaration.put("max_length", 4096);
		declaration.put("options", new ArrayList<>());
		existing.add(declaration);
	}

	/**
	 * runner.py:3642、3649 报错文案里的引用写法。上游是 f-string 里的字面量
	 * {@code f"Reference {{#{node_id}.{var}#}} …"}，双写的大括号渲染成<b>单</b>大括号（实测
	 * {@code python3 -c} 得 {@code Reference {#node2.mystery#} …}），所以这里回 {@code {#id.var#}}
	 * ——与提示词里的双大括号占位符不是一回事。
	 */
	@Override
	public String referenceDisplay(String nodeId, String variable) {
		return "{#" + nodeId + "." + variable + "#}";
	}

	/**
	 * runner.py:3649-3658 的两个提示分支：目标是原生 API 工具时追加 native_api_output_error_hint()（3650-3651，
	 * 文本 native_api_output_contract.py:73-80）；目标是内置 code/simple_code 工具时追加 3653-3658 那句话；
	 * 普通节点什么都不追加（3649 之后直接落 out.append）。三段提示文本都逐字照抄源码（控制者裁决 D2）。
	 */
	@Override
	public String unresolvedReferenceHint(Map<String, Object> nodeData) {
		Map<String, Object> data = orEmptyMap(nodeData);
		if (isNativeApiTool(data)) {
			return NATIVE_API_HINT;
		}
		if (isBuiltinSimpleCode(data)) {
			return SIMPLE_CODE_HINT;
		}
		return "";
	}

	// —— 分支 handle（键空间） ——

	/**
	 * graph_normalizers.py:568-601 {@code declared_branch_handles}：if-else 声明 case id（无 cases 的旧形是一个
	 * id 为 "true" 的 case，555-565）加隐式 "false" 臂；question-classifier 声明 classes 的 id；human-input 声明
	 * user_actions 的 id 加隐式 "__timeout"；error_strategy 为 fail-branch 时——分支类型节点追加 "fail-branch"，
	 * 其它节点直接改声明 ["source", "fail-branch"]（600 的赋值是<b>替换</b>不是追加）。
	 */
	@Override
	public List<String> declaredBranchKeys(Map<String, Object> node) {
		if (!(node.get("data") instanceof Map<?, ?> dataMap)) {
			return List.of();
		}
		Map<String, Object> data = asMap(dataMap);
		String nodeType = pyStr(data.get("type"));
		List<String> handles = new ArrayList<>();
		if (TYPE_IF_ELSE.equals(nodeType)) {
			handles.addAll(ifElseCaseIds(data));
			handles.add("false");
		}
		else if (TYPE_QUESTION_CLASSIFIER.equals(nodeType)) {
			for (Object item : orEmptyList(data.get("classes"))) {
				if (item instanceof Map<?, ?> k && truthy(k.get("id"))) {
					handles.add(pyStr(k.get("id")));
				}
			}
		}
		else if (TYPE_HUMAN_INPUT.equals(nodeType)) {
			for (Object item : orEmptyList(data.get("user_actions"))) {
				if (item instanceof Map<?, ?> a && truthy(a.get("id"))) {
					handles.add(pyStr(a.get("id")));
				}
			}
			handles.add(HUMAN_INPUT_TIMEOUT_HANDLE);
		}
		if ("fail-branch".equals(data.get("error_strategy"))) {
			if (NAMED_BRANCH_TYPES.contains(nodeType)) {
				handles.add("fail-branch");
			}
			else {
				handles = new ArrayList<>(List.of("source", "fail-branch"));
			}
		}
		return handles;
	}

	/**
	 * graph_normalizers.py:616-658 {@code _name_aliases}：规范名 → 声明键；一个名字落到多个键时整个名字丢弃
	 * （619-622：歧义要失败关闭）。别名集与落点逐字照搬源码（456-461、480-482、490、495-510、631-656）。
	 */
	@Override
	public Map<String, String> nameAliases(Map<String, Object> node, List<String> declaredKeys) {
		Map<String, Object> data = orEmptyMap(node.get("data"));
		String nodeType = pyStr(data.get("type"));
		Map<String, Set<String>> candidates = new LinkedHashMap<>();
		if (TYPE_IF_ELSE.equals(nodeType)) {
			for (String alias : ELSE_ALIASES) {
				addAlias(candidates, alias, "false");
			}
			// 一个 case（旧形算一个）+ 隐式 ELSE 时 IF 别名才无歧义（634-637）
			if (ifElseCaseIds(data).size() == 1) {
				for (String alias : IF_ALIASES) {
					addAlias(candidates, alias, declaredKeys.get(0));
				}
			}
		}
		else if (TYPE_QUESTION_CLASSIFIER.equals(nodeType)) {
			for (Object item : orEmptyList(data.get("classes"))) {
				if (item instanceof Map<?, ?> k && truthy(k.get("id")) && truthy(k.get("name"))) {
					addAlias(candidates, pyStr(k.get("name")), pyStr(k.get("id")));
				}
			}
		}
		else if (TYPE_HUMAN_INPUT.equals(nodeType)) {
			for (Object item : orEmptyList(data.get("user_actions"))) {
				if (item instanceof Map<?, ?> a && truthy(a.get("id"))) {
					for (String key : List.of("title", "label", "name")) {
						if (truthy(a.get(key))) {
							addAlias(candidates, pyStr(a.get(key)), pyStr(a.get("id")));
						}
					}
				}
			}
			for (String alias : HUMAN_INPUT_TIMEOUT_ALIASES) {
				addAlias(candidates, alias, HUMAN_INPUT_TIMEOUT_HANDLE);
			}
		}
		if ("fail-branch".equals(data.get("error_strategy"))) {
			if (!NAMED_BRANCH_TYPES.contains(nodeType)) {
				// 只有普通节点才声明 "source"（652）
				for (String alias : FAIL_BRANCH_SUCCESS_ALIASES) {
					addAlias(candidates, alias, "source");
				}
			}
			for (String alias : FAIL_BRANCH_FAILURE_ALIASES) {
				addAlias(candidates, alias, "fail-branch");
			}
		}
		Map<String, String> out = new LinkedHashMap<>();
		for (Map.Entry<String, Set<String>> entry : candidates.entrySet()) {
			if (entry.getValue().size() == 1) {
				out.put(entry.getKey(), entry.getValue().iterator().next());
			}
		}
		return out;
	}

	/** graph_normalizers.py:604-613 {@code _is_plain_fail_branch}。 */
	@Override
	public boolean isPlainFailBranch(Map<String, Object> node) {
		if (!(node.get("data") instanceof Map<?, ?> dataMap)) {
			return false;
		}
		Map<String, Object> data = asMap(dataMap);
		return !NAMED_BRANCH_TYPES.contains(pyStr(data.get("type")))
				&& "fail-branch".equals(data.get("error_strategy"));
	}

	/** graph_normalizers.py:524 {@code _UNCOUNTED_UNUSED_HANDLES}。 */
	@Override
	public Set<String> uncountedUnusedKeys() {
		return UNCOUNTED_UNUSED_KEYS;
	}

	/**
	 * graph_normalizers.py:774 在修复算法里内联的失败臂键名；它同时是 {@code _UNCOUNTED_UNUSED_HANDLES} 的
	 * 成员（:524，那一面已由 {@link #uncountedUnusedKeys()} 表达），这里只回答键名本身（控制者补充 A）。
	 */
	@Override
	public String failBranchHandle() {
		return "fail-branch";
	}

	/**
	 * graph_normalizers.py:545-552 {@code _effective_handle}：只有 {@code null} 变 "source"，空串原样保留——
	 * 与 admin 引擎"null / 空串 / 节点 id 都算默认"的宽规则<b>不同</b>（控制者补充 A·G10）。sourceId 在 Dify 的
	 * 规则里不参与（admin 的"节点 id 即默认 handle"约定才用它）。
	 */
	@Override
	public String edgeKey(String rawSourceHandle, String sourceId) {
		return rawSourceHandle == null ? "source" : rawSourceHandle;
	}

	/**
	 * graph_normalizers.py:690-799：Dify 的修复直接写裸声明 handle（756、784、788），没有"拼前缀"这一步——
	 * 原样返回 key。
	 */
	@Override
	public String qualifyHandle(String sourceId, String key) {
		return key;
	}

	// —— 形状 ——

	/**
	 * runner.py:3248-3261 + 1900-1914（原地修改，与 Dify 一致）：标记的包装层 type 被强制（3255-3256），其余节点
	 * 只在缺键时补 "custom"（3258）；title 缺键时补 {@code node.get("id", "Node")}——"Node" 只在 id 键<b>缺席</b>
	 * 时出现，空串 id 的 title 就是空串；随后是包装层默认（zIndex/extent 只对 truthy parentId 的内层节点；
	 * position 缺省 {0.0, 0.0}，positionAbsolute 是 position 的<b>拷贝</b>、在 position 缺省之后取）。
	 */
	@Override
	public void fillNodeDefaults(Map<String, Object> node, List<Map<String, Object>> allNodes) {
		Map<String, Object> data = setDefault(node, "data", new LinkedHashMap<>());
		String markerFlowType = switch (pyStr(data.get("type"))) {
			case "iteration-start" -> "custom-iteration-start";
			case "loop-start" -> "custom-loop-start";
			default -> null;
		};
		if (markerFlowType != null) {
			node.put("type", markerFlowType);
		}
		else {
			setDefault(node, "type", "custom");
		}
		if (!data.containsKey("title")) {
			data.put("title", node.containsKey("id") ? node.get("id") : "Node");
		}
		setDefault(data, "desc", "");
		setDefault(data, "selected", false);
		if (truthy(node.get("parentId"))) {
			setDefault(node, "zIndex", 1002);
			setDefault(node, "extent", "parent");
		}
		if (!node.containsKey("position")) {
			Map<String, Object> position = new LinkedHashMap<>();
			position.put("x", 0.0);
			position.put("y", 0.0);
			node.put("position", position);
		}
		if (!node.containsKey("positionAbsolute") && node.get("position") instanceof Map<?, ?> position) {
			node.put("positionAbsolute", new LinkedHashMap<>(asMap(position)));
		}
		setDefault(node, "width", DEFAULT_NODE_WIDTH);
		setDefault(node, "height", DEFAULT_NODE_HEIGHT);
		setDefault(node, "sourcePosition", "right");
		setDefault(node, "targetPosition", "left");
	}

	/** runner.py:3265-3268（原地修改）：type custom、sourceHandle source、targetHandle target，缺键才补。 */
	@Override
	public void fillEdgeDefaults(Map<String, Object> edge) {
		setDefault(edge, "type", "custom");
		setDefault(edge, "sourceHandle", "source");
		setDefault(edge, "targetHandle", "target");
	}

	/**
	 * runner.py:1957-1978 的边装饰（原地修改）：data.sourceType / targetType 取端点 data.type（1959-1960，整图
	 * type_by_id 的逐边等价）；isInIteration / isInLoop 需要"两个端点共享同一父容器且该容器是对应类型"——Dify 从
	 * 整图的 parent_type 映射读容器类型（1969-1970），这里改从子节点 data 的印章读（1786-1790 盖的，见类 Javadoc
	 * 的取舍说明）；命中时补 iteration_id / loop_id 与 zIndex 1002（1973-1978）。
	 */
	@Override
	public void decorateEdge(Map<String, Object> edge, Map<String, Object> sourceNode, Map<String, Object> targetNode) {
		Map<String, Object> data = setDefault(edge, "data", new LinkedHashMap<>());
		setDefault(data, "sourceType", pyStr(orEmptyMap(sourceNode.get("data")).get("type")));
		setDefault(data, "targetType", pyStr(orEmptyMap(targetNode.get("data")).get("type")));
		Object srcParent = sourceNode.get("parentId");
		Object tgtParent = targetNode.get("parentId");
		Map<String, Object> sourceData = orEmptyMap(sourceNode.get("data"));
		boolean sameParent = truthy(srcParent) && srcParent.equals(tgtParent);
		boolean inIter = sameParent && Boolean.TRUE.equals(sourceData.get("isInIteration"));
		boolean inLoop = sameParent && Boolean.TRUE.equals(sourceData.get("isInLoop"));
		setDefault(data, "isInIteration", inIter);
		setDefault(data, "isInLoop", inLoop);
		if (inIter) {
			setDefault(data, "iteration_id", srcParent);
			setDefault(edge, "zIndex", 1002);
		}
		if (inLoop) {
			setDefault(data, "loop_id", srcParent);
			setDefault(edge, "zIndex", 1002);
		}
	}

	/**
	 * runner.py:1810-1828 的标记节点 dict（"id" 按接口约定由调用方经 {@link #markerNodeId} 补上——1804 的
	 * {@code <containerId>start}）；包装层 type 是 custom-iteration-start / custom-loop-start（1813），data.type 是
	 * iteration-start / loop-start（1821）；位置固定 {60, 78}（1819），没有结束标记所以 realChildCount 用不上
	 * （Dify 的 1803-1828 不依赖子节点数）。
	 */
	@Override
	public Map<String, Object> newMarkerNode(String containerId, String markerType, int realChildCount) {
		boolean isIteration = "iteration-start".equals(markerType);
		Map<String, Object> node = new LinkedHashMap<>();
		node.put("type", isIteration ? "custom-iteration-start" : "custom-loop-start");
		node.put("parentId", containerId);
		node.put("extent", "parent");
		node.put("draggable", false);
		node.put("selectable", false);
		node.put("zIndex", 1002);
		Map<String, Object> position = new LinkedHashMap<>();
		position.put("x", 60);
		position.put("y", 78);
		node.put("position", position);
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("type", isIteration ? "iteration-start" : "loop-start");
		data.put("title", "");
		data.put("desc", "");
		data.put("selected", false);
		data.put(isIteration ? "isInIteration" : "isInLoop", true);
		node.put("data", data);
		return node;
	}

	/** 形状关是 admin 的入口，Dify 侧是按 schema 检查模型输出，不在逐函数移植范围（接口 Javadoc 同此裁决）。 */
	@Override
	public List<String> shapeProblems(Map<String, Object> node) {
		return List.of();
	}

	/**
	 * runner.py:1779-1791（原地修改）：parentId 覆盖写（1781 赋值）；position 缺省 {240 + 260 × childIndex, 60}
	 * （1782 setdefault）；data 印章按容器类型落 isInIteration / iteration_id 或 isInLoop / loop_id（1785-1790
	 * setdefault）。
	 */
	@Override
	public void stampContainerChild(Map<String, Object> child, String parentId, String parentType, int childIndex) {
		child.put("parentId", parentId);
		if (!child.containsKey("position")) {
			Map<String, Object> position = new LinkedHashMap<>();
			position.put("x", 240 + 260 * childIndex);
			position.put("y", 60);
			child.put("position", position);
		}
		Map<String, Object> data = setDefault(child, "data", new LinkedHashMap<>());
		if (TYPE_ITERATION.equals(parentType)) {
			setDefault(data, "isInIteration", true);
			setDefault(data, "iteration_id", parentId);
		}
		else if (TYPE_LOOP.equals(parentType)) {
			setDefault(data, "isInLoop", true);
			setDefault(data, "loop_id", parentId);
		}
	}

	/** runner.py:128-134。 */
	@Override
	public double layoutXOffset() {
		return NODE_X_OFFSET;
	}

	/** runner.py:129。 */
	@Override
	public double layoutXStep() {
		return NODE_X_STEP;
	}

	/** runner.py:130。 */
	@Override
	public double layoutYOffset() {
		return NODE_Y;
	}

	/** runner.py:134。 */
	@Override
	public double layoutYStep() {
		return NODE_Y_STEP;
	}

	// —— 修复与校验 ——

	/** 计划 4a L355：任务 2 的测试引擎不做确定性修复（Dify 的 heal_nodes_for_preflight 属任务 5）。 */
	@Override
	public List<String> healNodes(List<Map<String, Object>> nodes) {
		return List.of();
	}

	/**
	 * runner.py:3575-3610 {@code _collect_unknown_tools} 的单节点版（接口逐节点调用）：type 不是 tool 返回空；
	 * provider = (provider_id or provider_name).strip()、tool = tool_name.strip()（3591-3592，Python 的 or 取第一个
	 * truthy）；缺失 → "Tool node {id!r} missing provider / tool name"（3597）；不在目录 →
	 * "Tool {provider}/{tool} is not installed for this tenant"（3606）。installedTools 是 "provider/tool" 拼接的
	 * 字符串集合（Dify 的 set[tuple] 在接口上落成这样）；{@code null} = 不查目录（接口约定：跳过目录比对，只报
	 * 身份缺失），空集合 = 接了目录但没有工具（照常报）。{id!r} 用 {@link PyRepr} 渲染。
	 */
	@Override
	public List<String> toolIdentityProblems(Map<String, Object> node, Set<String> installedTools) {
		List<String> out = new ArrayList<>();
		Map<String, Object> data = orEmptyMap(node.get("data"));
		if (!TYPE_TOOL.equals(data.get("type"))) {
			return out;
		}
		String provider = pyStr(firstTruthy(data.get("provider_id"), data.get("provider_name"))).strip();
		String tool = pyStr(data.get("tool_name")).strip();
		if (provider.isEmpty() || tool.isEmpty()) {
			out.add("Tool node " + PyRepr.repr(node.get("id")) + " missing provider / tool name");
			return out;
		}
		if (installedTools != null && !installedTools.contains(provider + "/" + tool)) {
			out.add("Tool " + provider + "/" + tool + " is not installed for this tenant");
		}
		return out;
	}

	/** 计划 4a L355：Dify 之外的结构检查不在任务 2 范围（任务 7 补）。 */
	@Override
	public List<GenerateError> extraStructuralChecks(Map<String, Object> graph, ValidationContext ctx) {
		return List.of();
	}

	/** runner.py:2031：{@code {"nodes": …, "edges": …, "viewport": …}}；viewport 缺省取 135 的默认视口。 */
	@Override
	public Map<String, Object> serialize(Map<String, Object> graph) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("nodes", graph.get("nodes"));
		out.put("edges", graph.get("edges"));
		out.put("viewport", graph.get("viewport") != null ? graph.get("viewport") : new LinkedHashMap<>(DEFAULT_VIEWPORT));
		return out;
	}

	// —— 装配（提示词管线的引擎事实，计划 4b·任务 2） ——

	/** runner.py:225-234 {@code _DECLARABLE_OUTPUT_NODE_TYPES}。 */
	@Override
	public Set<String> declarableOutputNodeTypes() {
		return DECLARABLE_OUTPUT_NODE_TYPES;
	}

	/** runner.py:209-216 {@code _MODEL_NODE_TYPES}。 */
	@Override
	public boolean usesSelectedModel(String nodeType) {
		return MODEL_NODE_TYPES.contains(nodeType);
	}

	/** runner.py:1513 的工具类型判定：Dify 只有一个 {@code tool} 类型码。 */
	@Override
	public Set<String> toolNodeTypes() {
		return Set.of(TYPE_TOOL);
	}

	/** runner.py:1757-1762：{@code {type, title, desc, **config}}——config 的键覆盖同名的共享键。 */
	@Override
	public Map<String, Object> nodeData(String nodeType, String title, String desc, Map<String, Object> config) {
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("type", nodeType);
		data.put("title", title);
		data.put("desc", desc);
		if (config != null) {
			data.putAll(config);
		}
		return data;
	}

	// —— Dify 两个契约文件的纯函数（native_http_output_contract.py / native_api_output_contract.py） ——

	/**
	 * native_api_output_contract.py:51-61 {@code is_native_api_tool}：type == "tool"、provider_type == "api"、
	 * provider_id 是 str 且 {@code str(UUID(provider_id)) == provider_id}——只认规范的小写 UUID 字符串。
	 * Java 陷阱（控制者裁决 D3，已在 OpenJDK 17 实测）：{@code UUID.fromString("1-1-1-1-1")} 会接受而 Python 抛
	 * ValueError，所以必须 {@code fromString(s).toString().equals(s)} 再包 try/catch。
	 */
	private static boolean isNativeApiTool(Map<String, Object> data) {
		if (!TYPE_TOOL.equals(data.get("type")) || !"api".equals(data.get("provider_type"))) {
			return false;
		}
		if (!(data.get("provider_id") instanceof String providerId)) {
			return false;
		}
		try {
			return UUID.fromString(providerId).toString().equals(providerId);
		}
		catch (IllegalArgumentException ex) {
			return false;
		}
	}

	/** native_api_output_contract.py:64-70 {@code declares_native_api_output}：只有整体信封可引用。 */
	private static boolean declaresNativeApiOutput(String variable) {
		return NATIVE_OUTPUTS.contains(variable);
	}

	/** native_http_output_contract.py:55-57 {@code is_native_http_v1}：version 键缺席才算缺省 "1"。 */
	private static boolean isNativeHttpV1(Map<String, Object> data) {
		if (!TYPE_HTTP_REQUEST.equals(data.get("type"))) {
			return false;
		}
		Object version = data.containsKey("version") ? data.get("version") : "1";
		return "1".equals(version);
	}

	/** native_http_output_contract.py:60-62 {@code declares_http_output}：保留带点的根声明行为。 */
	private static boolean declaresHttpOutput(String variable) {
		int dot = variable.indexOf('.');
		String root = dot < 0 ? variable : variable.substring(0, dot);
		return HTTP_OUTPUT_ROOTS.contains(root);
	}

	/**
	 * native_http_output_contract.py:65-75 {@code aliased_http_output}：精确的 response 别名（与版本无关）与
	 * http_response_body（v1 且生产者唯一时）都改写到 body。
	 */
	private static String aliasedHttpOutput(Map<String, Object> data, String variable, boolean producerIsUnique) {
		if (!TYPE_HTTP_REQUEST.equals(data.get("type"))) {
			return null;
		}
		if ("response".equals(variable)
				|| ("http_response_body".equals(variable) && producerIsUnique && isNativeHttpV1(data))) {
			return "body";
		}
		return null;
	}

	// —— 私有辅助（Python 语义的小件） ——

	/** runner.py:2477-2486 {@code _llm_schema_properties}：取不到就当空。 */
	private Map<String, Object> llmSchemaProperties(Map<String, Object> data) {
		Map<String, Object> properties = mapProperty(mapProperty(data.get("structured_output"), "schema"),
				"properties");
		return properties != null ? properties : Map.of();
	}

	/**
	 * runner.py:2659-2675 {@code _llm_is_schema_less}：开关 falsy 或 schema 没有 properties，任一即 schema-less。
	 */
	private boolean llmIsSchemaLess(Map<String, Object> data) {
		if (!truthy(data.get("structured_output_enabled"))) {
			return true;
		}
		return llmSchemaProperties(data).isEmpty();
	}

	/** runner.py:2489-2501 {@code _is_builtin_simple_code}。 */
	private static boolean isBuiltinSimpleCode(Map<String, Object> data) {
		return TYPE_TOOL.equals(data.get("type")) && "builtin".equals(data.get("provider_type"))
				&& "code".equals(firstTruthy(data.get("provider_id"), data.get("provider_name")))
				&& "simple_code".equals(data.get("tool_name"));
	}

	/** runner.py:555-565 {@code _if_else_case_ids}：cases 缺席/None 是旧形（一个 id 为 "true" 的 case）；空列表不是旧形。 */
	private static List<String> ifElseCaseIds(Map<String, Object> data) {
		Object cases = data.get("cases");
		if (cases == null) {
			return List.of("true");
		}
		List<String> out = new ArrayList<>();
		for (Object item : orEmptyList(cases)) {
			if (item instanceof Map<?, ?> c && truthy(c.get("case_id"))) {
				out.add(pyStr(c.get("case_id")));
			}
		}
		return out;
	}

	/** graph_normalizers.py:628-629 的 add：规范名 → 落点集合。 */
	private static void addAlias(Map<String, Set<String>> candidates, Object name, String target) {
		candidates.computeIfAbsent(canonName(name), key -> new LinkedHashSet<>()).add(target);
	}

	/**
	 * graph_normalizers.py:527-532 {@code _canon}：handle 的小写规范形——字母数字与下划线保留（"__timeout"、
	 * "true_branch" 里的下划线有义），其余（连字符、空格）丢弃。
	 */
	private static String canon(Object handle) {
		String text = truthy(handle) ? String.valueOf(handle) : "";
		StringBuilder out = new StringBuilder(text.length());
		text.toLowerCase(Locale.ROOT).codePoints().forEach(cp -> {
			if (isAlnum(cp) || cp == '_') {
				out.appendCodePoint(cp);
			}
		});
		return out.toString();
	}

	/**
	 * graph_normalizers.py:535-542 {@code _canon_name}：人写的名字（类名 / 动作标题 / 别名词）的小写规范形——
	 * 下划线也折掉（"Tech Support" / "tech_support" / "tech-support" 同键）；对真实 handle id 的精确/词干匹配
	 * 仍走 {@link #canon}（"__timeout" 不得与字面 handle "timeout" 相撞）。
	 */
	private static String canonName(Object text) {
		String value = truthy(text) ? String.valueOf(text) : "";
		StringBuilder out = new StringBuilder(value.length());
		value.toLowerCase(Locale.ROOT).codePoints().forEach(cp -> {
			if (isAlnum(cp)) {
				out.appendCodePoint(cp);
			}
		});
		return out.toString();
	}

	/**
	 * Python {@code str.isalnum()} 的 Java 近似：字母（L*）∪ 十进制数字（Nd）∪ 字母数字（Nl）∪ 其它数字（No）。
	 * 用 {@link Character#isLetter} 加三类数字类别拼出；task23-facts.md H 节标注过这一等的 Unicode 侧未逐码点
	 * 验证——别名表与 handle 都是 ASCII，ASCII 上两语言完全一致。
	 */
	private static boolean isAlnum(int codePoint) {
		if (Character.isLetter(codePoint)) {
			return true;
		}
		int type = Character.getType(codePoint);
		return type == Character.DECIMAL_DIGIT_NUMBER || type == Character.LETTER_NUMBER
				|| type == Character.OTHER_NUMBER;
	}

	/** runner.py:3709-3714 {@code _label_from_variable}：snake_case / camelCase → Title Case 的 UI 标签。 */
	private static String labelFromVariable(String var) {
		if (var == null || var.isEmpty()) {
			return "";
		}
		// re.sub(r"(?<!^)(?=[A-Z])", "_", var)：在每个"非开头的大写 ASCII 字母"前插下划线
		StringBuilder snake = new StringBuilder(var.length() + 8);
		for (int i = 0; i < var.length(); i++) {
			char c = var.charAt(i);
			if (i > 0 && c >= 'A' && c <= 'Z') {
				snake.append('_');
			}
			snake.append(c);
		}
		List<String> parts = new ArrayList<>();
		for (String part : snake.toString().toLowerCase(Locale.ROOT).split("_")) {
			if (!part.isEmpty()) {
				parts.add(capitalize(part));
			}
		}
		return String.join(" ", parts);
	}

	/** Python {@code str.capitalize()}：首字符大写、其余小写。 */
	private static String capitalize(String part) {
		if (part.isEmpty()) {
			return part;
		}
		return Character.toUpperCase(part.charAt(0)) + part.substring(1).toLowerCase(Locale.ROOT);
	}

	// —— Python 语义的工具函数 ——

	/** Python 的 truthiness（本引擎处理到的形状）：null / false / 空串 / 数值 0 都算 falsy。 */
	private static boolean truthy(Object value) {
		if (value == null || Boolean.FALSE.equals(value)) {
			return false;
		}
		if (value instanceof String s) {
			return !s.isEmpty();
		}
		if (value instanceof Number number) {
			return number.doubleValue() != 0.0;
		}
		return true;
	}

	/** Python 的 {@code a or b}（两元）：第一个 truthy 的值，全 falsy 时 null。 */
	private static Object firstTruthy(Object a, Object b) {
		return truthy(a) ? a : truthy(b) ? b : null;
	}

	/** Python {@code str(x)} 的近似：null → ""（配合 {@code or ""} 的用法），字符串原样，其余 {@link String#valueOf}。 */
	private static String pyStr(Object value) {
		if (value == null) {
			return "";
		}
		if (value instanceof String s) {
			return s;
		}
		return String.valueOf(value);
	}

	/** {@code data.get(k) or {}}：缺键或 null 给空 Map；是 Map 给自身；其余给空 Map（Python 会炸的形状，这里兜住）。 */
	private static Map<String, Object> orEmptyMap(Object value) {
		return value instanceof Map<?, ?> map ? asMap(map) : new LinkedHashMap<>();
	}

	/** {@code x or []}：缺键或 null 给空 List；是 List 给自身；其余给空 List。 */
	private static List<Object> orEmptyList(Object value) {
		return value instanceof List<?> list ? asList(list) : new ArrayList<>();
	}

	/** Python {@code dict.setdefault(k, v)}：键缺席才放。 */
	@SuppressWarnings("unchecked")
	private static <T> T setDefault(Map<String, Object> map, String key, T fallback) {
		if (!map.containsKey(key)) {
			map.put(key, fallback);
		}
		return (T) map.get(key);
	}

	/** {@code value.get(k) 是 Map} 时取它，否则 null。 */
	private static Map<String, Object> mapProperty(Object container, String key) {
		if (container instanceof Map<?, ?> map && map.get(key) instanceof Map<?, ?> inner) {
			return asMap(inner);
		}
		return null;
	}

	private static Map<String, Object> asMap(Map<?, ?> map) {
		@SuppressWarnings("unchecked")
		Map<String, Object> result = (Map<String, Object>) map;
		return result;
	}

	private static List<Object> asList(List<?> list) {
		@SuppressWarnings("unchecked")
		List<Object> result = (List<Object>) list;
		return result;
	}

	private static boolean allStrings(List<?> list) {
		for (Object item : list) {
			if (!(item instanceof String)) {
				return false;
			}
		}
		return true;
	}

}
