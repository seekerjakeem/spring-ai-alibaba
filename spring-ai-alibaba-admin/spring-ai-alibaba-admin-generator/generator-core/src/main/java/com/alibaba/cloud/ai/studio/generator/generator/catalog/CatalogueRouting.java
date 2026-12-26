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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;

import com.alibaba.cloud.ai.studio.generator.generator.GenerationRequest;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.LlmInvoker;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.ParamClamp;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.StageJsonException;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.StageSchemaException;
import com.alibaba.cloud.ai.studio.generator.generator.prompts.PromptFormatting;
import com.alibaba.cloud.ai.studio.generator.generator.prompts.PromptTemplates;
import com.alibaba.cloud.ai.studio.generator.generator.response.ResponseParser;
import com.alibaba.cloud.ai.studio.generator.generator.text.PyText;
import com.alibaba.cloud.ai.studio.generator.llm.LlmClient;

/**
 * Planner 提示词的动态工具目录路由——大目录先经一次廉价的路由调用挑出相关条目，失败永不阻塞生成
 * （runner.py:947-1040 {@code _resolve_prompt_tool_catalogue} 与 runner.py:1042-1101 {@code _run_tool_router}）。
 *
 * <p>admin 适配：上游的预格式化文本 {@code tool_catalogue_text} 与既有图 {@code current_graph} 不移植
 * （refine 不在本计划范围），二者恒为空/{@code null}，所以入口直接按目录规模分流。
 */
public final class CatalogueRouting {

	private static final Logger LOG = Logger.getLogger(CatalogueRouting.class.getName());

	/** 上游 {@code _MAX_OMITTED_TOOL_PREVIEW}（runner.py:533）：回退日志里身份预览的条数上限。 */
	private static final int MAX_OMITTED_TOOL_PREVIEW = 20;

	/** 上游 {@code _run_tool_router} 里 queries 与 keywords 的硬上限（runner.py:1086、1093）。 */
	private static final int MAX_ROUTER_QUERIES = 5;

	private static final int MAX_ROUTER_KEYWORDS = 8;

	private CatalogueRouting() {
	}

	/** 路由调用的产物：是否需要外部工具 + 能力查询列表（上游的 {@code (needs_tools, queries)} 二元组）。 */
	public record ToolRouterResult(boolean needsTools, List<ToolCatalogue.ToolCapabilityQuery> queries) {
	}

	/**
	 * 返回给 Planner 提示词的相关已安装工具文本。
	 *
	 * <p>目录为空（或无目录哨兵 {@code null}）→ 空串；不超过
	 * {@link ToolCatalogue#DIRECT_TOOL_INJECTION_LIMIT} → 全量注入；再大 → 先跑
	 * {@link #runToolRouter}，有未匹配查询或路由抛错都回退 legacy 全量提示词——路由失败只记日志，
	 * 永不阻塞生成。
	 * @param request 生成请求（用其 {@code llm} / {@code modelParameters} / {@code templates} / 目录）
	 * @return 目录文本；无工具时为空串
	 * @see runner.py:947-1040
	 */
	public static String resolvePromptToolCatalogue(GenerationRequest request) {
		List<ToolCatalogueEntry> entries = request.toolCatalogueEntries() == null ? List.of()
				: request.toolCatalogueEntries();
		int toolCount = entries.size();
		if (entries.isEmpty()) {
			return "";
		}
		if (toolCount <= ToolCatalogue.DIRECT_TOOL_INJECTION_LIMIT) {
			LOG.info("Workflow generator: tool catalogue selection mode=direct total=" + toolCount
					+ " query_count=0 candidates=" + toolCount + " elapsed_ms=0.0");
			return ToolCatalogue.formatToolCatalogue(entries, null);
		}

		long startedAt = System.nanoTime();
		String explicitText = request.instruction() + "\n" + (request.idealOutput() == null ? "" : request.idealOutput());
		int queryCount = 0;
		try {
			ToolRouterResult routed = runToolRouter(request, request.instruction(), request.idealOutput());
			queryCount = routed.queries().size();
			ToolCandidateSelection selection = ToolCatalogue.selectToolCandidates(entries,
					routed.needsTools() ? routed.queries() : List.of(), explicitText, null);
			int candidateCount = selection.entries().size();
			if (!selection.unmatchedQueries().isEmpty()) {
				LegacyToolFallbackSelection fallback = ToolCatalogue.selectLegacyFallbackSelection(entries,
						explicitText, null);
				logFallback("unmatched_query", toolCount, queryCount, fallback, startedAt);
				return ToolCatalogue.formatToolCatalogue(fallback.entries(), null);
			}
			LOG.info("Workflow generator: tool catalogue selection mode=routed total=" + toolCount + " needs_tools="
					+ routed.needsTools() + " query_count=" + queryCount + " candidates=" + candidateCount + " pinned="
					+ selection.pinnedCount() + " elapsed_ms=" + String.format(Locale.ROOT, "%.1f", elapsedMillis(startedAt)));
			return ToolCatalogue.formatToolCatalogue(selection.entries(), null);
		}
		catch (RuntimeException e) {
			LegacyToolFallbackSelection fallback = ToolCatalogue.selectLegacyFallbackSelection(entries, explicitText,
					null);
			logFallback(e.getClass().getSimpleName(), toolCount, queryCount, fallback, startedAt);
			return ToolCatalogue.formatToolCatalogue(fallback.entries(), null);
		}
	}

	/**
	 * 跑一次 Tool Router：两条消息（system 路由提示词 + user 指令模板）、夹紧后的调用参数、带瞬时重试，
	 * 解析并校验 {@code needs_tools} / {@code queries}。
	 * @param request 生成请求
	 * @param instruction 用户指令（回模板前去首尾空白）
	 * @param idealOutput 理想输出说明
	 * @return 路由产物；{@code needs_tools=false} 时查询为空列表
	 * @throws StageJsonException 响应不是合法 JSON 对象
	 * @throws StageSchemaException {@code needs_tools} 不是布尔、{@code queries} 不是数组，
	 * 或 {@code needs_tools=true} 却没有一条有效查询
	 * @see runner.py:1042-1101
	 */
	public static ToolRouterResult runToolRouter(GenerationRequest request, String instruction, String idealOutput) {
		PromptTemplates templates = request.templates();
		String userPrompt = templates.toolRouterUserPrompt(PyText.strip(instruction),
				PromptFormatting.formatIdealOutputSection(idealOutput));
		List<LlmClient.Message> messages = List.of(LlmClient.Message.system(templates.toolRouterSystemPrompt()),
				LlmClient.Message.user(userPrompt));
		LlmClient.LlmResponse response = LlmInvoker.invokeWithRetry(request.llm(), messages,
				ParamClamp.clampForToolRouter(request.modelParameters()), "Tool Router", request.sleeper());
		String responseText = response.text() == null ? "" : response.text();
		Object parsed;
		try {
			parsed = ResponseParser.parse(responseText);
		}
		catch (RuntimeException e) {
			throw new StageJsonException("Tool Router", e.getMessage() == null ? e.toString() : e.getMessage());
		}
		if (!(parsed instanceof Map<?, ?> parsedMap)) {
			throw new StageJsonException("Tool Router", "Non-object JSON: " + LlmInvoker.pythonTypeName(parsed));
		}

		Object needsToolsValue = parsedMap.get("needs_tools");
		Object rawQueries = parsedMap.get("queries");
		if (!(needsToolsValue instanceof Boolean needsTools)) {
			throw new StageSchemaException("Tool Router", "needs_tools must be a boolean");
		}
		if (!(rawQueries instanceof List<?> rawQueryList)) {
			throw new StageSchemaException("Tool Router", "queries must be an array");
		}
		if (!needsTools) {
			return new ToolRouterResult(false, List.of());
		}

		List<ToolCatalogue.ToolCapabilityQuery> queries = new ArrayList<>();
		int bound = Math.min(MAX_ROUTER_QUERIES, rawQueryList.size());
		for (int i = 0; i < bound; i++) {
			if (!(rawQueryList.get(i) instanceof Map<?, ?> rawQuery)) {
				continue;
			}
			Object rawCapability = rawQuery.get("capability");
			String capability = rawCapability instanceof String text ? PyText.strip(text) : "";
			List<String> keywords = new ArrayList<>();
			if (rawQuery.get("keywords") instanceof List<?> rawKeywords) {
				int keywordBound = Math.min(MAX_ROUTER_KEYWORDS, rawKeywords.size());
				for (int k = 0; k < keywordBound; k++) {
					if (rawKeywords.get(k) instanceof String keyword && !PyText.strip(keyword).isEmpty()) {
						keywords.add(PyText.strip(keyword));
					}
				}
			}
			if (!capability.isEmpty()) {
				queries.add(new ToolCatalogue.ToolCapabilityQuery(capability, keywords));
			}
		}
		if (queries.isEmpty()) {
			throw new StageSchemaException("Tool Router", "needs_tools=true requires at least one capability query");
		}
		return new ToolRouterResult(true, queries);
	}

	/** 上游 {@code _log_tool_catalogue_fallback}（runner.py:545-568）：回退只记警告，不抛。 */
	private static void logFallback(String reason, int total, int queryCount, LegacyToolFallbackSelection selection,
			long startedAt) {
		LOG.warning("Workflow generator: tool catalogue selection mode=fallback reason=" + reason + " total=" + total
				+ " query_count=" + queryCount + " candidates=" + selection.entries().size() + " omitted="
				+ selection.omittedEntries().size() + " pinned=" + selection.pinnedCount() + " limit="
				+ selection.limit() + " overflow=" + selection.overflowCount() + " omitted_tools="
				+ formatOmittedToolPreview(selection.omittedEntries()) + " elapsed_ms="
				+ String.format(Locale.ROOT, "%.1f", elapsedMillis(startedAt)));
	}

	/** 上游 {@code _format_omitted_tool_preview}（runner.py:536-542）。 */
	private static String formatOmittedToolPreview(List<ToolCatalogueEntry> entries) {
		List<String> identifiers = new ArrayList<>();
		for (ToolCatalogueEntry entry : entries) {
			identifiers.add(entry.providerName() + "/" + entry.toolName());
		}
		StringBuilder preview = new StringBuilder(String.join(",",
				identifiers.subList(0, Math.min(MAX_OMITTED_TOOL_PREVIEW, identifiers.size()))));
		if (identifiers.size() > MAX_OMITTED_TOOL_PREVIEW) {
			preview.append(",...(+").append(identifiers.size() - MAX_OMITTED_TOOL_PREVIEW).append(")");
		}
		return preview.toString();
	}

	private static double elapsedMillis(long startedAt) {
		return (System.nanoTime() - startedAt) / 1_000_000.0;
	}

}
