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

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * admin 工作流的输出声明表（生成器侧的静态事实表，无状态）。
 *
 * <p>
 * 本类是设计文档 §9.3 那张「输出声明表」的 admin 版：给定节点与一个变量引用，回答「这个根是不是该节点声明的输出」。
 * 判定依据全部来自各处理器的输出构造——LLM 在
 * {@code AbstractExecuteProcessor} 里用 {@code output} / {@code reasoning_content} 两个键回填
 * （OUTPUT_DECORATE_PARAM_KEY、REASONING_DECORATE_PARAM_KEY），Classifier 在
 * {@code ClassifierExecuteProcessor} 里固定写 {@code subject} / {@code thought}，其余类型各自读自己的
 * {@code output_params} / {@code node_param}。
 *
 * <p>
 * 节点是<b>内部形状</b>：{@code {"id", "type": "custom", "data": {type, input_params, output_params, node_param}}}；
 * 类型码取 {@code data.type}。带点的变量<b>只校验第一个点之前的根</b>（{@code chunk_list.title} 判根 {@code chunk_list}），
 * 深度留给运行时——<b>例外</b>是 {@code Start} / {@code Input}：这两类的带点变量一律判为未声明（设计文档那句「带点的
 * 引用只校验根」对它们不适用）。之所以例外，是因为 Start / Input 的输出名就是用户输入的名字，一个带点的写法不可能
 * 指向它们的某个根字段。
 *
 * <p>
 * 本表只陈述事实，不含流程控制；正确性由计划 3·任务 4 的单测逐条固定。
 *
 * @see docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md §9.3
 */
public final class AdminOutputDeclarations {

	/** LLM 回填的两个固定输出键（见 AbstractExecuteProcessor 的两个装饰键常量）。 */
	private static final Set<String> LLM_OUTPUTS = Set.of("output", "reasoning_content");

	/** Classifier 回填的两个固定输出键（见 ClassifierExecuteProcessor 的 subject / thought）。 */
	private static final Set<String> CLASSIFIER_OUTPUTS = Set.of("subject", "thought");

	/** Retrieval 的固定输出键。 */
	private static final Set<String> RETRIEVAL_OUTPUTS = Set.of("chunk_list");

	/** MCP 的固定输出键。 */
	private static final Set<String> MCP_OUTPUTS = Set.of("output");

	/** ParameterExtractor 除 {@code extract_params} 外恒有的两个记账键。 */
	private static final Set<String> PARAMETER_EXTRACTOR_FIXED = Set.of("_is_completed", "_reason");

	/** Iterator / Parallel 容器体内恒有的轮次键。 */
	private static final Set<String> CONTAINER_INDEX = Set.of("index");

	/** LLM 的别名集合：下游常写这三个名字，运行时其实都落在 {@code output} 上。 */
	private static final Set<String> LLM_ALIASES = Set.of("text", "result", "output_text");

	private AdminOutputDeclarations() {
	}

	/**
	 * 节点是否声明了 {@code variable} 的根。
	 * <p>
	 * {@code variable} 可带点，只校验第一个点之前的根；但 {@code Start} / {@code Input} 例外——这两类的带点变量一律判为
	 * 未声明。
	 * @param node 内部形状的节点
	 * @param variable 变量名（引用表达式中节点 id 之后的那一段，如 {@code chunk_list.title}）
	 * @return 根被该节点声明返回 {@code true}
	 */
	public static boolean declares(Map<String, Object> node, String variable) {
		if (node == null || variable == null) {
			return false;
		}
		String type = typeOf(node);
		int dot = variable.indexOf('.');
		if (dot >= 0) {
			// Start / Input 的带点变量判为未声明；其余类型只校验根
			if (isStartOrInput(type)) {
				return false;
			}
			return declaredRoots(node).contains(variable.substring(0, dot));
		}
		return declaredRoots(node).contains(variable);
	}

	/**
	 * LLM 的别名解析：{@code text} / {@code result} / {@code output_text} 映射到 {@code output}。
	 * <p>
	 * 只对类型为 {@code LLM} 的节点生效，其它类型一律返回 {@code null}。后面那句 {@code declares(node, "output")}
	 * 对 LLM 节点恒为真（设计 §9.3 给 LLM 的声明根是常量 {@code LLM_OUTPUTS}），所以它不是一道会被触发的保护，
	 * 只是把"别名必须落在可声明的根上"这条规则写明在代码里；真正起判定作用、也被测试钉住的是前面的类型判断。
	 * @param node 内部形状的节点
	 * @param variable 变量名
	 * @return 别名对应的真实键；不是 LLM 别名返回 {@code null}
	 */
	public static String aliasedOutput(Map<String, Object> node, String variable) {
		if (node == null || variable == null || !"LLM".equals(typeOf(node)) || !LLM_ALIASES.contains(variable)) {
			return null;
		}
		return declares(node, "output") ? "output" : null;
	}

	/**
	 * 节点唯一可预知的输出名（用于两遍调和的兜底修复）。
	 * <p>
	 * 只对「输出名不由节点自己的 {@code output_params} 定义」的类型给出确定答案：LLM → {@code output}；Retrieval →
	 * {@code chunk_list}；MCP → {@code output}；VariableHandle 且 {@code node_param.type} 为 {@code template} →
	 * {@code output}。其余类型返回 {@code null}（<b>不猜</b>——Script、ParameterExtractor 与 json / group 模式的
	 * VariableHandle 的输出名承载自身契约，不能替它们假设）。
	 * @param node 内部形状的节点
	 * @return 唯一输出名；没有唯一输出返回 {@code null}
	 */
	public static String soleDeclaredVariable(Map<String, Object> node) {
		if (node == null) {
			return null;
		}
		switch (typeOf(node)) {
			case "LLM":
				return "output";
			case "Retrieval":
				return "chunk_list";
			case "MCP":
				return "output";
			case "VariableHandle":
				return "template".equals(string(nodeParamOf(node).get("type"))) ? "output" : null;
			default:
				return null;
		}
	}

	// 节点声明了哪些输出根：按类型查表（设计文档 §9.3）
	private static Set<String> declaredRoots(Map<String, Object> node) {
		Map<String, Object> data = mapOf(node.get("data"));
		Map<String, Object> nodeParam = nodeParamOf(node);
		switch (typeOf(node)) {
			case "Start", "Input", "Script", "Plugin", "AppComponent":
				return keySet(data.get("output_params"));
			case "LLM":
				return LLM_OUTPUTS;
			case "Classifier":
				return CLASSIFIER_OUTPUTS;
			case "Retrieval":
				return RETRIEVAL_OUTPUTS;
			case "MCP":
				return MCP_OUTPUTS;
			case "Iterator":
				// 容器入参（input_params）与轮次（index）在循环体内可见；variable_parameters 的 key 同理
				return union(keySet(data.get("output_params")), keySet(data.get("input_params")), CONTAINER_INDEX,
						keySet(nodeParam.get("variable_parameters")));
			case "Parallel":
				return union(keySet(data.get("output_params")), keySet(data.get("input_params")), CONTAINER_INDEX);
			case "ParameterExtractor":
				return union(keySet(nodeParam.get("extract_params")), PARAMETER_EXTRACTOR_FIXED);
			case "VariableHandle":
				return variableHandleRoots(nodeParam);
			case "API":
				return "primitive".equals(string(nodeParam.get("output_type"))) ? MCP_OUTPUTS
						: keySet(data.get("output_params"));
			default:
				// Judge、VariableAssign、Output、End 与四种容器标记：不声明任何输出
				return Set.of();
		}
	}

	// VariableHandle 的声明取决于 node_param.type（template / json / group）；未知模式不声明
	private static Set<String> variableHandleRoots(Map<String, Object> nodeParam) {
		String mode = string(nodeParam.get("type"));
		if ("template".equals(mode)) {
			return MCP_OUTPUTS;
		}
		if ("json".equals(mode)) {
			return keySet(nodeParam.get("json_params"));
		}
		if ("group".equals(mode)) {
			Set<String> names = new LinkedHashSet<>();
			for (Map<String, Object> group : listOfMaps(nodeParam.get("groups"))) {
				addIfPresent(names, string(group.get("group_name")));
			}
			return names;
		}
		return Set.of();
	}

	private static boolean isStartOrInput(String type) {
		return "Start".equals(type) || "Input".equals(type);
	}

	@SuppressWarnings("unchecked")
	private static String typeOf(Map<String, Object> node) {
		// 没有 data 或 data 里没有 type 的节点在这里按"未知类型"处理：返回空串而不是 null，
		// 这样下面按类型分派的 switch 里没有任何分支会命中，等同于"什么都不声明"，而不是抛 NPE。
		String type = string(((Map<String, Object>) mapOf(node.get("data"))).get("type"));
		return type == null ? "" : type;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> nodeParamOf(Map<String, Object> node) {
		Map<String, Object> data = (Map<String, Object>) mapOf(node.get("data"));
		return mapOf(data.get("node_param"));
	}

	// 取一组 "key" 字段（input_params / output_params / json_params / extract_params / variable_parameters）
	private static Set<String> keySet(Object list) {
		Set<String> keys = new LinkedHashSet<>();
		for (Map<String, Object> item : listOfMaps(list)) {
			addIfPresent(keys, string(item.get("key")));
		}
		return keys;
	}

	private static Set<String> union(Set<String> first, Set<String>... rest) {
		Set<String> out = new LinkedHashSet<>(first);
		for (Set<String> other : rest) {
			out.addAll(other);
		}
		return out;
	}

	private static void addIfPresent(Set<String> set, String value) {
		if (value != null) {
			set.add(value);
		}
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> listOfMaps(Object value) {
		if (value instanceof List<?> list) {
			List<Map<String, Object>> out = new java.util.ArrayList<>();
			for (Object item : list) {
				if (item instanceof Map<?, ?>) {
					out.add((Map<String, Object>) item);
				}
			}
			return out;
		}
		return List.of();
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> mapOf(Object value) {
		return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
	}

	private static String string(Object value) {
		return value instanceof String text ? text : null;
	}

}
