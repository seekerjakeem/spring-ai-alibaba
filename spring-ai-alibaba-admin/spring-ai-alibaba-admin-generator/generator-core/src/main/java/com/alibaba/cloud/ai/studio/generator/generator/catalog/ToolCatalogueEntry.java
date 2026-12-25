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
package com.alibaba.cloud.ai.studio.generator.generator.catalog;

import java.util.List;
import java.util.Map;

/**
 * 工具目录的单条条目 —— Dify {@code tool_catalogue.py} 里 {@code ToolCatalogueEntry}（TypedDict，
 * tool_catalogue.py:74-98）的 Java 镜像。四个固定字段照搬上游核心身份；上游的 NotRequired 字段
 * （plugin_id、plugin_unique_identifier、needs_credentials、provider_label、provider_description、
 * provider_tags、input_schema、output_schema、response_contracts、mcp_cached_auth、
 * authorization_metadata）统一放进 {@code extra}（可为 {@code null}），取值语义用本 record 的
 * 访问器对齐上游 {@code entry.get(key, default)}。
 *
 * <p>
 * {@code providerType} 上游取值 {@code "builtin" | "api" | "workflow" | "mcp"}；对 admin 主要是
 * {@code mcp} / {@code plugin}。{@code parameters} / {@code outputs} 为 {@code null} 表示"未知"
 * （上游用键缺省表达）；{@code null} 与空列表语义不同，勿混。
 */
public record ToolCatalogueEntry(String providerName, String providerType, String toolName, String toolLabel,
		String description, List<Map<String, Object>> parameters, List<Map<String, Object>> outputs,
		Map<String, Object> extra) {

	/**
	 * 上游 {@code tool_entry_identifier}（tool_catalogue.py:286-289）：MCP 之外的命名空间保留旧式
	 * {@code provider/tool}；仅 MCP 加 {@code mcp:} 前缀。
	 */
	public String toolEntryIdentifier() {
		String prefix = "mcp".equals(providerType) ? "mcp:" : "";
		return prefix + providerName + "/" + toolName;
	}

	/** 上游 {@code entry.get("plugin_id", "")}（build_tool_catalogue 对缺失值序列化成空串）。 */
	public String pluginId() {
		return extraString("plugin_id", "");
	}

	/** 上游 {@code entry.get("plugin_unique_identifier", "")}。 */
	public String pluginUniqueIdentifier() {
		return extraString("plugin_unique_identifier", "");
	}

	/** 上游 {@code entry.get("provider_label") or ""}（能力检索的低权重元数据）。 */
	public String providerLabel() {
		return extraString("provider_label", "");
	}

	/** 上游 {@code entry.get("provider_description") or ""}。 */
	public String providerDescription() {
		return extraString("provider_description", "");
	}

	/** 上游 {@code entry.get("provider_tags") or []}；缺失/非列表按空列表处理。 */
	public List<String> providerTags() {
		Object value = extra == null ? null : extra.get("provider_tags");
		if (value instanceof List<?> list) {
			return list.stream().map(String::valueOf).toList();
		}
		return List.of();
	}

	/** 上游 {@code "input_schema" in entry}（仅 MCP 声明输入 schema 时存在）。 */
	public boolean hasInputSchema() {
		return extra != null && extra.containsKey("input_schema");
	}

	/** 上游 {@code entry["input_schema"]}；调用方须先用 {@link #hasInputSchema()} 判断。 */
	public Map<String, Object> inputSchema() {
		@SuppressWarnings("unchecked")
		Map<String, Object> schema = (Map<String, Object>) (extra == null ? null : extra.get("input_schema"));
		return schema;
	}

	private String extraString(String key, String fallback) {
		Object value = extra == null ? null : extra.get(key);
		if (value instanceof String string && !string.isEmpty()) {
			return string;
		}
		return value instanceof String ? "" : fallback;
	}

}
