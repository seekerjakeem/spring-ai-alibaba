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

/**
 * 生成失败时写进结果信封的错误码，即 {@link GenerateError#code()}；常量名就是信封里 {@code code} 的字符串。
 *
 * <p>
 * 前 17 个与 Dify 的 {@code WorkflowGenerateErrorCode} 一一对应，名称与顺序都相同；后 6 个是 admin 运行时的要求新增的
 * （设计文档 §6、§9.7）。阶段异常只映射到其中的三个（Dify 的 {@code _stage_error_to_envelope_code}）：JSON 解析失败为
 * {@code INVALID_JSON}，schema 校验失败为 {@code INVALID_SCHEMA}，其余异常为 {@code MODEL_ERROR}。
 *
 * @see types.py:33-55 WorkflowGenerateErrorCode（core/workflow/generator）
 * @see runner.py:571-577 _stage_error_to_envelope_code
 */
public enum ErrorCode {

	// Dify 原有的 17 个，顺序同 types.py:34-55
	INVALID_JSON, INVALID_SCHEMA, EMPTY_INSTRUCTION, INSTRUCTION_TOO_LONG, DUPLICATE_NODE_ID, GRAPH_CYCLE, EMPTY_PLAN,
	UNKNOWN_NODE_REFERENCE, INVALID_CONTAINER, UNRESOLVED_REFERENCE, UNKNOWN_TOOL, MISSING_TERMINAL, MISSING_START,
	DANGLING_EDGE, INVALID_BRANCH_HANDLE, INVALID_HTTP_BODY, MODEL_ERROR,

	// admin 侧新增的 6 个（设计文档 §6）
	/** 非终止节点没有出边（运行时 preCheck 报错）。 */
	MISSING_SUCCESSOR,
	/** 顶层 {@code End} 节点多于一个（运行时在第一个成功的终止节点处停止）。 */
	MULTIPLE_TERMINAL,
	/** 节点 id 不符合 {@code {Type}_[A-Za-z0-9]{4}}（设计文档 §9.2）。 */
	INVALID_NODE_ID,
	/** Judge / Classifier 没有 default 分支（运行时无命中即失败或抛异常）。 */
	MISSING_DEFAULT_BRANCH,
	/** 某个已声明的分支、分类或 default 没有出边。 */
	UNWIRED_BRANCH,
	/** 引用了资源目录里不存在的知识库、模型、MCP 工具或插件工具。 */
	UNKNOWN_RESOURCE

}
