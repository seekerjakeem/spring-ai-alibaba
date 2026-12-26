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
package com.alibaba.cloud.ai.studio.generator.generator;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogueEntry;
import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.Sleeper;
import com.alibaba.cloud.ai.studio.generator.generator.prompts.PromptTemplates;
import com.alibaba.cloud.ai.studio.generator.llm.LlmClient;

/**
 * 一次工作流生成的全部入参——{@code generate_workflow_graph} 关键字参数的 record 化
 * （runner.py:602-619），供 {@link WorkflowGenerator} 消费。
 *
 * <p>
 * admin 适配：上游的 {@code provider / model_name / model_mode} 三个标量收进
 * {@link ModelSelection}；{@code mode} 不在参数里（单模式移植，恒为 workflow）；refine 的
 * {@code current_graph} 与预格式化目录文本 {@code tool_catalogue_text} 不移植（refine 不在本计划范围）。
 *
 * @param instruction 自然语言指令（必填，进流水线前先过 {@link BoundaryGuard}）
 * @param idealOutput 理想输出说明，可空
 * @param llm 已构造好的模型客户端（Dify 域层约定：接收模型实例，不自建）
 * @param modelParameters 调用参数（temperature 等；Planner / Tool Router 各自再夹紧）
 * @param modelMaxTokens 调用方显式给的 max_tokens 上限，可空（缺失时 Planner 注入默认值）
 * @param selectedModel 选定的模型三元组（进 Planner / Builder 提示词与后处理的模型字段）
 * @param engine 引擎事实（admin 用 {@code AdminEngine}，测试用 Dify 侧引擎）
 * @param templates 提示词模板
 * @param knowledgeBases 知识库目录（{@code kb_id} / {@code name} / {@code description}），可空
 * @param toolCatalogueEntries 已安装工具目录；{@code null} 是"无目录"哨兵——工具路由与目录校验全部关闭
 * @param replyLanguage 会话回复语言（BCP-47），可空
 * @param nodeBuilderMaxWorkers 节点构建器的最大并发数
 * @param nodeBuilderExecutor 构建器执行器，可空（缺省自建、自关）
 * @param sleeper 重试退避的睡眠函数，可空（缺省真睡）
 */
public record GenerationRequest(String instruction, String idealOutput, LlmClient llm,
		Map<String, Object> modelParameters, Long modelMaxTokens, ModelSelection selectedModel,
		WorkflowEngine engine, PromptTemplates templates, List<Map<String, Object>> knowledgeBases,
		List<ToolCatalogueEntry> toolCatalogueEntries, String replyLanguage, int nodeBuilderMaxWorkers,
		Executor nodeBuilderExecutor, Sleeper sleeper) {

	/**
	 * 换掉指令、其余入参原样——外层重试循环（{@code BuilderLoop}）把纠正指令换入时用。
	 * @param instruction 新指令
	 * @return 除指令外与当前请求相同的新实例
	 */
	public GenerationRequest withInstruction(String instruction) {
		return new GenerationRequest(instruction, idealOutput, llm, modelParameters, modelMaxTokens, selectedModel,
				engine, templates, knowledgeBases, toolCatalogueEntries, replyLanguage, nodeBuilderMaxWorkers,
				nodeBuilderExecutor, sleeper);
	}

	/**
	 * 换掉驱动生成的模型客户端、其余入参原样——外层重试的调用方想在不重建请求的情况下换模型时用。
	 * @param llm 新的模型客户端
	 * @return 除 {@code llm} 外与当前请求相同的新实例
	 */
	public GenerationRequest withLlmClient(LlmClient llm) {
		return new GenerationRequest(instruction, idealOutput, llm, modelParameters, modelMaxTokens, selectedModel,
				engine, templates, knowledgeBases, toolCatalogueEntries, replyLanguage, nodeBuilderMaxWorkers,
				nodeBuilderExecutor, sleeper);
	}

}
