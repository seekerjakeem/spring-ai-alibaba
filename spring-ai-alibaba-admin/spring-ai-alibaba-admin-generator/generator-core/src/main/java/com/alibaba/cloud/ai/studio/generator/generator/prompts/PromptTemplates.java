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

import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogueEntry;

/**
 * 提示词的<b>文本来源</b>接缝：所有会进 LLM 提示词的措辞都从这里取，全部只读（不改入参）。
 *
 * <p>
 * 计划 4b·任务 2 的接口：文字在模板里、结构在代码里——{@link PromptFormatting} 照搬 Dify 通用格式化函数的
 * 结构（遍历顺序、去重、空行、repr 风格、紧凑 JSON），而两半的句子、目录段、模式段等措辞经本接口注入。
 * Dify 侧的实现是测试域的 {@code DifyPromptTemplates}（逐字节移植，用于跑上游提示词测试）；admin 侧的
 * 实现由任务 6 的装配层给出。
 *
 * <p>
 * 各方法的 Dify 出处（行号为控制者补充的 {@code ast} 实测范围）见每个方法的 {@code @see}。
 */
public interface PromptTemplates {

	/**
	 * Planner 的完整 system 提示词（角色、节点类型清单、规则、输出 schema，含 builder_prompts 四段共享规则的拼接）。
	 * @return 完整 system 提示词
	 * @see planner_prompts.py:21-196（字面量）+ 199-204（+= 四段规则）
	 */
	String plannerSystemPrompt();

	/**
	 * Planner 的已安装工具目录段；空目录 → {@code ""}。
	 * @param catalogueText 目录文本（调用方保证非 {@code null}）
	 * @return 目录段；空白目录返回空串
	 * @see planner_prompts.py:277-289 format_tool_catalogue_section
	 */
	String plannerToolCatalogueSection(String catalogueText);

	/**
	 * 节点构建器的 system 提示词：通用头 + 该类型速查片段 + 该类型的附加规则（code/tool 才附加参数与输出语义）。
	 * @param nodeType 节点类型码
	 * @return 完整 system 提示词
	 * @see node_builder_prompts.py:90-100 get_node_builder_system_prompt
	 */
	String nodeBuilderSystemPrompt(String nodeType);

	/**
	 * 节点构建器的工具目录段；空目录 → {@code ""}。
	 * @param catalogueText 目录文本
	 * @return 目录段；空白目录返回空串
	 * @see node_builder_prompts.py:240-249 format_tool_catalogue_section
	 */
	String nodeBuilderToolCatalogueSection(String catalogueText);

	/**
	 * 工具节点解析到某个已安装条目时的精确身份段（Dify 的 {@code format_tool_builder_context}）。
	 * <p>
	 * 措辞与字段名按各引擎自己的工具节点形状写：Dify 的身份字段在节点 {@code data} 上
	 * （{@code provider_id} / {@code tool_name} …），admin 的在 {@code node_param} 里（MCP 的
	 * {@code server_code} / {@code server_name} / {@code tool_name}，Plugin 的
	 * {@code plugin_id} / {@code plugin_name} / {@code tool_id} / {@code tool_name}）。
	 * @param entry 选中的目录条目
	 * @param nodeType 目标节点的类型码（同一引擎可有多种工具节点，身份键集随类型不同）
	 * @return 身份段文本
	 * @see tool_catalogue.py:620-688 format_tool_builder_context
	 */
	String toolBuilderContextSection(ToolCatalogueEntry entry, String nodeType);

	/**
	 * 应用模式段。接口没有 mode 参数（与 DifyTestEngine 的裁决 D1 同源）：实现返回<b>单模式</b>的那一段
	 * （Dify 侧为 workflow 段；advanced-chat 段在 DifyPromptTemplates 的未移植清单里）。
	 * @return 模式段
	 * @see node_builder_prompts.py:140-159 format_mode_section
	 */
	String modeSection();

	/**
	 * 选定模型段（"Selected model (copy verbatim)"）。只对使用选定模型的节点类型输出——是否附加由调用方经
	 * {@code WorkflowEngine.usesSelectedModel(nodeType)} 判断后决定，本方法只负责措辞。
	 * @param provider 模型供应方
	 * @param modelId 模型名
	 * @param mode 模型模式（chat / completion）
	 * @return 模型段
	 * @see runner.py:1501-1505（Dify 在 _run_node_builder 里拼这一段）
	 */
	String modelSection(String provider, String modelId, String mode);

	/**
	 * 对<b>目标节点</b>的那半句：必须恰好暴露这些输出名（名字按 Python {@code repr} 风格带引号）。
	 * @param names 计划为该节点声明的输出名
	 * @return 目标节点半句
	 * @see node_builder_prompts.py:208-216（format_node_outputs_section 的 own 分支）
	 */
	String declaredOutputsOwnSection(List<String> names);

	/**
	 * 对<b>其它节点</b>的逐行清单：只能引用这些名字。llm 生产者的声明名是 schema 字段，实现要写成
	 * {@code structured_output.<name>} 三段式；其余类型平铺。
	 * @param nodeId 其它节点的 id
	 * @param nodeType 其它节点的类型码（{@code node_types} 里查不到时为 {@code null}）
	 * @param names 该节点声明的输出名
	 * @return 一行清单
	 * @see node_builder_prompts.py:221-229（format_node_outputs_section 的 others 分支）
	 */
	String declaredOutputsOtherLine(String nodeId, String nodeType, List<String> names);

	/**
	 * 工具路由器的 system 提示词。
	 * @return 完整 system 提示词
	 * @see tool_router_prompts.py:8-33 TOOL_ROUTER_SYSTEM_PROMPT
	 */
	String toolRouterSystemPrompt();

	/**
	 * 工具路由器的 user 提示词（模板 + 两个字段；单遍替换，插入值不被再扫描）。
	 * @param instruction 用户指令
	 * @param idealOutputSection 理想输出段（{@code PromptFormatting.formatIdealOutputSection} 的产物）
	 * @return 完整 user 提示词
	 * @see tool_router_prompts.py:36-41 TOOL_ROUTER_USER_PROMPT
	 */
	String toolRouterUserPrompt(String instruction, String idealOutputSection);

	/**
	 * 计划的额外负载段：Dify 在计划里有 variable-aggregator 时给 {@code native_variable_aggregator_contract}
	 * 段（返回形如 {@code {"native_variable_aggregator_contract": {"node_ids": […], "rules": …}}} 的单键映射，
	 * 由 {@code PromptFormatting.formatParallelPlan} 原样并入负载）；没有时返回 {@link Optional#empty()}
	 * （整段不输出）。admin 恒 {@code Optional.empty()}。
	 * @param planNodes 计划节点列表
	 * @return 额外负载段；没有为空
	 * @see node_builder_prompts.py:127-136（format_parallel_plan 的 aggregator 分支）
	 */
	Optional<Map<String, Object>> parallelPlanExtras(List<Map<String, Object>> planNodes);

	/**
	 * 知识库目录段（admin 侧专用；Dify 没有这一段，返回 {@code ""}）。
	 * @param knowledgeBases 可用知识库的描述列表
	 * @return 目录段；Dify 恒为空串
	 */
	String knowledgeBasesSection(List<Map<String, Object>> knowledgeBases);

}
