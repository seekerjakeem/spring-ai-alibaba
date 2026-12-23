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

import java.util.List;
import java.util.Optional;

/**
 * admin 工作流的节点类型词表与角色判定（生成器侧的静态事实表）。
 *
 * <p>
 * 常量值（{@link #code()}）与 admin 的
 * {@code com.alibaba.cloud.ai.studio.runtime.domain.workflow.NodeTypeEnum} 中的码**逐字一致**；
 * 但**声明顺序不同**：本枚举按角色分组（入口 → 生成 → 分支 → 容器 → 赋值 → 输出 → 容器标记 → 工具 → 数据），
 * admin 的 {@code NodeTypeEnum} 按它自己的声明顺序。之所以不照抄 admin 的顺序，是因为角色判定用
 * {@code values()} 过滤，次序本身就是这些角色的对外契约。
 *
 * <p>
 * 本表只收 admin 里**有运行时处理器**的码，收 22 个；admin {@code NodeTypeEnum} 另有
 * {@code AppCustom}（自定义应用节点）与 {@code AgentGroup}（智能体组节点）两个码**有意不收**：
 * 28 份数据库样例里这两个码一次都没有出现（样例出现过的码见任务简报统计），且二者在 admin 里没有对应的
 * {@code <Type>ExecuteProcessor}，生成器无法据此产出可运行的节点。相应地
 * {@link #fromCode(String)} 对 {@code "AppCustom"} 返回空。
 *
 * <p>
 * 该表由计划 3·任务 1 的 Interfaces 与设计文档 §9.1 的角色表共同定义。{@link #plannerVocabulary()} 的<b>成员</b>是
 * 设计文档 §9.1 的 18 个；它的<b>顺序</b>取自计划那段 Interfaces 的清单，<b>不是</b> §9.1 的书写顺序（实测 §9.1 把
 * {@code VariableHandle} 排在 {@code VariableAssign} 之前、把 {@code Input}/{@code Output}/{@code End} 排在最后，
 * 与这里的顺序不同）。{@link #plannerVocabulary()} 的顺序以常量 {@code PLANNER_VOCABULARY} 的书写顺序为准——它与本枚举
 * 常量的声明顺序也不同——并由 {@code AdminNodeTypesTest} 对它的断言冻结。
 *
 * @see admin NodeTypeEnum（spring-ai-alibaba-admin-server-runtime/.../domain/workflow/NodeTypeEnum.java）
 * @see docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md §9.1
 */
public enum AdminNodeTypes {

	/** 工作流入口；用户输入由它的 {@code output_params} 声明。 */
	START("Start"),

	/** 运行中暂停等待用户补充输入。 */
	INPUT("Input"),

	/** 大模型节点，使用选定模型。 */
	LLM("LLM"),

	/** 知识库检索节点。 */
	RETRIEVAL("Retrieval"),

	/** 脚本节点（Python / JavaScript），自己声明输出。 */
	SCRIPT("Script"),

	/** 条件判断节点（确定性取值判断），分支节点。 */
	JUDGE("Judge"),

	/** 问题分类节点（语义 / 意图路由），分支节点，使用选定模型。 */
	CLASSIFIER("Classifier"),

	/** 循环容器：逐项顺序处理，可提前终止。 */
	ITERATOR("Iterator"),

	/** 批处理容器：逐项并发处理。 */
	PARALLEL("Parallel"),

	/** 变量赋值；不产出可引用输出。 */
	VARIABLE_ASSIGN("VariableAssign"),

	/** 中途展示节点；不产出可引用输出，且必须有后继节点。 */
	OUTPUT("Output"),

	/** 工作流终止节点；不产出可引用输出。 */
	END("End"),

	/** 循环体起始标记，由生成器拥有，Planner 不得产出。 */
	ITERATOR_START("IteratorStart"),

	/** 循环体结束标记，由生成器拥有；终止节点。 */
	ITERATOR_END("IteratorEnd"),

	/** 批处理起始标记，由生成器拥有，Planner 不得产出。 */
	PARALLEL_START("ParallelStart"),

	/** 批处理结束标记，由生成器拥有；终止节点。 */
	PARALLEL_END("ParallelEnd"),

	/** Api 调用节点；支持 failBranch。 */
	API("API"),

	/** 插件工具节点；支持 failBranch，自己声明输出。 */
	PLUGIN("Plugin"),

	/** MCP 工具节点；支持 failBranch。 */
	MCP("MCP"),

	/** 参数提取节点；使用选定模型，自己声明输出。 */
	PARAMETER_EXTRACTOR("ParameterExtractor"),

	/** 变量处理节点（template / json / group）；自己声明输出。 */
	VARIABLE_HANDLE("VariableHandle"),

	/** 应用组件节点；仅在资源目录列出应用组件时才可选。 */
	COMPONENT("AppComponent");

	/** Planner 可选的 18 个类型码；成员取自设计文档 §9.1，顺序取自计划 3·任务 1 的 Interfaces 清单（与枚举声明顺序不同）。 */
	private static final List<String> PLANNER_VOCABULARY = List.of("Start", "Input", "Output", "End", "LLM", "Retrieval",
			"Script", "Judge", "Classifier", "Iterator", "Parallel", "VariableAssign", "VariableHandle", "API", "Plugin",
			"MCP", "ParameterExtractor", "AppComponent");

	private final String code;

	AdminNodeTypes(String code) {
		this.code = code;
	}

	/** 该类型在 admin 里的类型码（与 {@code NodeTypeEnum} 的值逐字一致）。 */
	public String code() {
		return code;
	}

	/**
	 * 按类型码精确（大小写敏感）反查；无处理器因而未收的码返回空。
	 * @param code 类型码
	 * @return 对应的枚举常量，找不到为空
	 */
	public static Optional<AdminNodeTypes> fromCode(String code) {
		if (code == null) {
			return Optional.empty();
		}
		for (AdminNodeTypes type : values()) {
			if (type.code.equals(code)) {
				return Optional.of(type);
			}
		}
		return Optional.empty();
	}

	/** 是否 Planner 可选（设计文档 §9.1 的 18 个）。 */
	public boolean plannerSelectable() {
		return PLANNER_VOCABULARY.contains(code);
	}

	/** 是否由生成器拥有、Planner 不得产出的容器标记。 */
	public boolean generatorOwnedMarker() {
		return this == ITERATOR_START || this == ITERATOR_END || this == PARALLEL_START || this == PARALLEL_END;
	}

	/** 是否是容器（循环 / 批处理）。 */
	public boolean container() {
		return this == ITERATOR || this == PARALLEL;
	}

	/**
	 * 容器的起始标记类型码；非容器抛 {@link IllegalStateException}。
	 * @return 起始标记码（{@code IteratorStart} / {@code ParallelStart}）
	 */
	public String startMarker() {
		if (this == ITERATOR) {
			return ITERATOR_START.code();
		}
		if (this == PARALLEL) {
			return PARALLEL_START.code();
		}
		throw new IllegalStateException(notAContainerMessage());
	}

	/**
	 * 容器的结束标记类型码；非容器抛 {@link IllegalStateException}。
	 * @return 结束标记码（{@code IteratorEnd} / {@code ParallelEnd}）
	 */
	public String endMarker() {
		if (this == ITERATOR) {
			return ITERATOR_END.code();
		}
		if (this == PARALLEL) {
			return PARALLEL_END.code();
		}
		throw new IllegalStateException(notAContainerMessage());
	}

	/** 是否终止节点（运行时在其处停止，豁免出边检查）。 */
	public boolean terminal() {
		return this == END || this == ITERATOR_END || this == PARALLEL_END;
	}

	/** 是否使用选定模型（{@code node_param.model_config} 必须以选定模型覆盖）。 */
	public boolean usesSelectedModel() {
		return this == LLM || this == CLASSIFIER || this == PARAMETER_EXTRACTOR;
	}

	/** 是否自己声明输出（{@code node_outputs} 只对这些类型生效）。 */
	public boolean declaresOwnOutputs() {
		return this == SCRIPT || this == PARAMETER_EXTRACTOR || this == VARIABLE_HANDLE;
	}

	/** 是否是工具节点。 */
	public boolean toolNode() {
		return this == MCP || this == PLUGIN;
	}

	/** 是否是分支节点（判定分支键、需要 default 分支）。 */
	public boolean branchNode() {
		return this == JUDGE || this == CLASSIFIER;
	}

	/** 是否支持 failBranch（{@code node_param.try_catch_config.strategy == "failBranch"}）。 */
	public boolean supportsTryCatch() {
		return this == SCRIPT || this == API || this == PLUGIN || this == MCP;
	}

	/** 是否不产出可引用输出。 */
	public boolean producesNoOutputs() {
		return this == JUDGE || this == VARIABLE_ASSIGN || this == OUTPUT || this == END || this == ITERATOR_START
				|| this == ITERATOR_END || this == PARALLEL_START || this == PARALLEL_END;
	}

	/**
	 * Planner 可选的类型码清单（18 个）；成员是设计文档 §9.1 的 18 个。顺序取自计划 3·任务 1 的 Interfaces 清单，既不是 §9.1
	 * 的书写顺序，也不是枚举常量的声明顺序（见类注释），并由测试冻结。
	 * @return 类型码列表
	 */
	public static List<String> plannerVocabulary() {
		return PLANNER_VOCABULARY;
	}

	private String notAContainerMessage() {
		return code() + " is not a container";
	}

}
