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
import java.util.List;

/**
 * Planner 提示词"Available node types"清单的 admin 版（生成器侧的静态表）。
 *
 * <p>
 * 本类对应 Dify {@code planner_prompts.py} 的那段类型清单，但**类型码与说明按 admin 重写**：清单的<b>成员</b>就是
 * {@link AdminNodeTypes#plannerVocabulary()} 的 18 个（设计文档 §9.1），顺序也照它；说明文字对应设计文档 §10 的
 * admin 节点清单。没有说明行的类型（{@code AppCustom}、{@code AgentGroup} 与四个生成器拥有的容器标记）
 * {@link #plannerLine(String)} 一律抛 {@link IllegalArgumentException}。
 *
 * <p>
 * <b>排版契约</b>：每行形如 {@code - "LLM"               — call the selected LLM ...}——类型码用双引号，破折号
 * （em dash，U+2014）落在<b>第 24 列</b>（每行行首下标 0）。前缀 {@code - "<类型码>"} 长度是 {@code 4 + 类型码长度}
 * （两个字符 {@code "- "}、两个引号、类型码本身），所以补空格数取 {@code 24 - 前缀长度}；本词表里最长的
 * {@code ParameterExtractor}（18 字符）也只到第 22 列，仍留得下两个空格。之所以要钉住列号，是因为 Dify 实测
 * （{@code planner_prompts.py:28-56}）的每一条破折号都起于下标 24，清单排版必须与它逐步对齐。
 *
 * @see AdminNodeTypes#plannerVocabulary() 清单的 18 个类型码与顺序
 * @see docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md §10
 */
public final class AdminNodeTypeDescriptions {

	/** 破折号的列号（每行行首下标 0）；Dify 清单的实测值。 */
	private static final int DASH_COLUMN = 24;

	/** 分隔类型码与说明的破折号（em dash，U+2014）。 */
	private static final String DASH = "—";

	private AdminNodeTypeDescriptions() {
	}

	/**
	 * Planner 清单里该类型的一行：{@code - "<类型码>"}（空格补齐到第 24 列）{@code — <说明>}。
	 * @param nodeType admin 节点类型码（如 {@code LLM}）
	 * @return 清单的一行（不含换行）
	 * @throws IllegalArgumentException 该类型没有说明行（未知类型、未收录的码或生成器拥有的标记）
	 */
	public static String plannerLine(String nodeType) {
		String code = "- \"" + nodeType + "\"";
		StringBuilder line = new StringBuilder(code);
		while (line.length() < DASH_COLUMN) {
			line.append(' ');
		}
		return line.append(DASH).append(' ').append(description(nodeType)).toString();
	}

	/**
	 * Planner 清单的全文：{@link AdminNodeTypes#plannerVocabulary()} 的 18 个类型各一行（用 {@code "\n"} 拼接，
	 * 末尾不带换行），顺序即词表顺序。
	 * @return 18 行清单
	 */
	public static String plannerTypeList() {
		List<String> lines = new ArrayList<>();
		for (String nodeType : AdminNodeTypes.plannerVocabulary()) {
			lines.add(plannerLine(nodeType));
		}
		return String.join("\n", lines);
	}

	/** 该类型的英文说明（设计文档 §10 的 admin 节点清单）；没有说明抛 {@link IllegalArgumentException}。 */
	private static String description(String nodeType) {
		if (nodeType == null) {
			throw new IllegalArgumentException("no planner description for node type: " + nodeType);
		}
		return switch (nodeType) {
			case "Start" -> "workflow entry point. Always present. Declares the workflow's user inputs.";
			case "Input" -> "pause the run and wait for the user to supply more information mid-workflow.";
			case "Output" -> "show an intermediate result while the workflow runs. Not a terminal node.";
			case "End" -> "workflow exit point. Exactly one per workflow; returns the final result.";
			case "LLM" -> "call the selected LLM with a system prompt and a user prompt.";
			case "Retrieval" -> "query the selected knowledge bases and return the matching chunks.";
			case "Script" -> "run a Python or JavaScript snippet and declare its own outputs.";
			case "Judge" -> "conditional branch on a value using deterministic comparison operators.";
			case "Classifier" -> "route to a labelled branch based on the free-text intent of the input.";
			case "Iterator" -> "run a sub-workflow over each item of a list, one round after another.";
			case "Parallel" -> "run a sub-workflow over each item of a list concurrently.";
			case "VariableAssign" -> "assign a value to a conversation variable. Produces no referenceable output.";
			case "VariableHandle" -> "template / json / group text handling. Declares its own outputs.";
			case "API" -> "call an external HTTP API.";
			case "Plugin" -> "call an installed plugin tool.";
			case "MCP" -> "call a tool on an installed MCP server.";
			case "ParameterExtractor" -> "extract structured parameters from free text using the selected LLM.";
			case "AppComponent" -> "call a component (a published workflow or agent) from the app component list.";
			default -> throw new IllegalArgumentException("no planner description for node type: " + nodeType);
		};
	}

}
