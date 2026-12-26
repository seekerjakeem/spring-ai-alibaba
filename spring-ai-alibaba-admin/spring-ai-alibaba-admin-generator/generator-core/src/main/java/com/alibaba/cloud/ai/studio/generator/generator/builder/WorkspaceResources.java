/*
 * Copyright 2025-2026 the original author or authors.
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
package com.alibaba.cloud.ai.studio.generator.generator.builder;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogueEntry;
import com.alibaba.cloud.ai.studio.generator.generator.graph.ValidationContext;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 从 admin 库只读导出的工作区资源目录（设计文档 §11 的文件格式）——生成流水线做目录类校验
 * （{@link ValidationContext}）与 CLI 组装请求时的资源事实。文件由运维手工导出（本地 admin 库的
 * {@code tools/export_workspace_resources.sql}），命令行只读它，绝不写库、绝不调 admin 接口。
 *
 * <p>
 * 文件键：{@code models}、{@code knowledge_bases}、{@code tools}、{@code mcp_servers}（仅参考，不进本
 * record）、{@code app_components}。语义要点：{@code tools[].parameters} 键<b>缺失</b>表示"未知"
 * （MCP 工具的参数不落库），保持 {@code null}，与空列表（"没有参数"）语义不同，勿混。
 *
 * @param models 模型目录（{@code provider} / {@code model_id} / {@code mode}）
 * @param knowledgeBases 知识库目录（{@code kb_id} / {@code name} / {@code description} / {@code document_count}）
 * @param tools 已安装工具目录；条目的 {@code extra} 收纳其余键（{@code tool_id}、{@code server_name} 等）
 * @param appComponents 应用组件目录
 */
public record WorkspaceResources(List<Map<String, Object>> models, List<Map<String, Object>> knowledgeBases,
		List<ToolCatalogueEntry> tools, List<Map<String, Object>> appComponents) {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	/** 导出文件里已消费的键，其余键进条目的 {@code extra}。 */
	private static final List<String> TOOL_ENTRY_KEYS = List.of("provider_name", "provider_type", "tool_name",
			"tool_label", "description", "parameters", "outputs");

	/**
	 * 读导出文件（§11 格式）。相对路径先按字面找，找不到再试工作目录上一级的同尾路径——surefire 的工作目录
	 * 是模块目录（generator-core），导出文件在其上一级的 {@code docs/} 下，CLI 从仓库根跑时字面路径直接命中。
	 * @param json 导出文件路径
	 * @return 解析好的资源目录；缺失的顶层键按空列表处理
	 */
	public static WorkspaceResources load(Path json) {
		Path file = json;
		if (!Files.isRegularFile(file)) {
			Path fromParent = Path.of("..").resolve(json).normalize();
			if (Files.isRegularFile(fromParent)) {
				file = fromParent;
			}
		}
		try {
			Map<String, Object> root = MAPPER.readValue(Files.readString(file), new TypeReference<>() {
			});
			return new WorkspaceResources(maps(root.get("models")), maps(root.get("knowledge_bases")),
					tools(root.get("tools")), maps(root.get("app_components")));
		}
		catch (IOException e) {
			throw new UncheckedIOException("failed to read workspace resources: " + file, e);
		}
	}

	/** 全空的资源目录：没有模型、知识库、工具、组件——目录类校验全部关闭（CLI 没给 {@code --resources} 时）。 */
	public static WorkspaceResources empty() {
		return new WorkspaceResources(List.of(), List.of(), List.of(), List.of());
	}

	/**
	 * 已安装工具的身份键，供 {@link ValidationContext#installedTools()}：与 admin 引擎
	 * {@code AdminEngine#toolIdentityProblems} 生成的节点身份同款——{@code mcp:<server_code>/<tool>}、
	 * {@code plugin:<plugin_id>/<tool>}（注意不是 {@link ToolCatalogue#installedToolKeys} 的提示词侧
	 * {@code provider/tool} 显示键，那套不带类型前缀）。
	 */
	public List<String> installedToolKeys() {
		List<String> keys = new ArrayList<>(tools.size());
		for (ToolCatalogueEntry tool : tools) {
			String prefix = switch (tool.providerType()) {
				case "mcp" -> "mcp:";
				case "plugin" -> "plugin:";
				default -> "";
			};
			keys.add(prefix + tool.providerName() + "/" + tool.toolName());
		}
		return keys;
	}

	/** 知识库 id 集合（条目的 {@code kb_id}）。 */
	public Set<String> knowledgeBaseIds() {
		Set<String> ids = new LinkedHashSet<>();
		for (Map<String, Object> knowledgeBase : knowledgeBases) {
			if (knowledgeBase.get("kb_id") instanceof String id) {
				ids.add(id);
			}
		}
		return ids;
	}

	/** 模型键集合：{@code provider + "/" + model_id}。 */
	public Set<String> modelKeys() {
		Set<String> keys = new LinkedHashSet<>();
		for (Map<String, Object> model : models) {
			if (model.get("provider") instanceof String provider && model.get("model_id") instanceof String modelId) {
				keys.add(provider + "/" + modelId);
			}
		}
		return keys;
	}

	/**
	 * 目录类校验的上下文：没有目录 → 三个集合都是 {@code null}（关闭全部目录类检查，生成照常进行）；
	 * 有目录 → 工具身份、知识库 id、模型键各自成集合（空工具目录 = 空集合，表示"没有任何工具可用"，
	 * 任何工具节点都会被拒——与"没给目录"语义不同）。
	 */
	public ValidationContext validationContext() {
		if (!hasCatalogue()) {
			return new ValidationContext(null, null, null);
		}
		return new ValidationContext(Set.copyOf(installedToolKeys()), knowledgeBaseIds(), modelKeys());
	}

	/** 是否带着真目录：四个列表全空（与 {@link #empty()} 等价）时为假。 */
	public boolean hasCatalogue() {
		return !models.isEmpty() || !knowledgeBases.isEmpty() || !tools.isEmpty() || !appComponents.isEmpty();
	}

	/** 顶层键的通用读取：对象列表，缺失时为空列表。 */
	private static List<Map<String, Object>> maps(Object value) {
		List<Map<String, Object>> out = new ArrayList<>();
		if (value instanceof List<?> list) {
			for (Object item : list) {
				if (item instanceof Map<?, ?> map) {
					out.add(new LinkedHashMap<>(castStrings(map)));
				}
			}
		}
		return out;
	}

	/** 工具条目的读取：固定字段进 record，其余键（tool_id、server_name 等）进 {@code extra}。 */
	private static List<ToolCatalogueEntry> tools(Object value) {
		List<ToolCatalogueEntry> out = new ArrayList<>();
		for (Map<String, Object> map : maps(value)) {
			// parameters / outputs 键缺失保持 null = 未知（导出侧 MCP 工具的参数不落库），不是空列表
			List<Map<String, Object>> parameters = listOfMaps(map.get("parameters"));
			List<Map<String, Object>> outputs = listOfMaps(map.get("outputs"));
			Map<String, Object> extra = new LinkedHashMap<>(castStrings(map));
			TOOL_ENTRY_KEYS.forEach(extra::remove);
			out.add(new ToolCatalogueEntry(string(map.get("provider_name")), string(map.get("provider_type")),
					string(map.get("tool_name")), string(map.get("tool_label")), string(map.get("description")),
					parameters, outputs, extra));
		}
		return out;
	}

	private static List<Map<String, Object>> listOfMaps(Object value) {
		List<Map<String, Object>> out = new ArrayList<>();
		if (value instanceof List<?> list) {
			for (Object item : list) {
				if (item instanceof Map<?, ?> map) {
					out.add(castStrings(map));
				}
			}
			return out;
		}
		return null; // 键缺失或不是数组都算"未知"
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> castStrings(Map<?, ?> map) {
		return (Map<String, Object>) map;
	}

	private static String string(Object value) {
		return value instanceof String string ? string : "";
	}

}
