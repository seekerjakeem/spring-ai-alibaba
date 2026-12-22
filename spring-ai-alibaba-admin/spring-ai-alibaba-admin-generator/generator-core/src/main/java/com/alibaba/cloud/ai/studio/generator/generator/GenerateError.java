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

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 结果信封里的一条结构化错误：错误码、给用户看的说明，以及可选的节点 id。
 *
 * <p>
 * 对应 Dify 的 {@code WorkflowGenerateErrorDict} 与构造它的 {@code _err}。{@code detail} 是原样输出给用户的诊断文字，
 * 也是 {@link GenerateResult#withErrors} 拼进 {@code error} 的内容；{@code nodeId} 只在错误落到具体节点时才有。
 *
 * @param code 错误码
 * @param detail 诊断说明
 * @param nodeId 出错的节点 id；没有具体节点时为 {@code null}
 * @see types.py:58-69 WorkflowGenerateErrorDict（core/workflow/generator）
 * @see runner.py:302-307 _err
 */
public record GenerateError(ErrorCode code, String detail, String nodeId) {

	/**
	 * 不带节点 id 的错误。
	 * @param code 错误码
	 * @param detail 诊断说明
	 * @return {@code nodeId} 为 {@code null} 的错误
	 * @see runner.py:302-307 _err（{@code node_id} 取缺省值）
	 */
	public static GenerateError of(ErrorCode code, String detail) {
		return new GenerateError(code, detail, null);
	}

	/**
	 * 带节点 id 的错误；{@code nodeId} 为 {@code null} 或空串时存 {@code null}（对应 Dify 的 {@code if node_id:}，
	 * 空串与缺省一样不算设置）。
	 * @param code 错误码
	 * @param detail 诊断说明
	 * @param nodeId 出错的节点 id，可为 {@code null}
	 * @return 结构化错误
	 * @see runner.py:302-307 _err
	 */
	public static GenerateError of(ErrorCode code, String detail, String nodeId) {
		return new GenerateError(code, detail, nodeId == null || nodeId.isEmpty() ? null : nodeId);
	}

	/**
	 * 转成输出用的 Map，键序为 {@code code}、{@code detail}、{@code node_id}；{@code code} 是枚举名，
	 * {@code node_id} 只在 {@link #nodeId()} 非 {@code null} 时才放进去（对应 Dify 的 {@code _err}）。
	 * @return 每次调用新建的 {@link LinkedHashMap}
	 * @see runner.py:302-307 _err
	 */
	public Map<String, Object> toMap() {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("code", code.name());
		out.put("detail", detail);
		if (nodeId != null) {
			out.put("node_id", nodeId);
		}
		return out;
	}

}
