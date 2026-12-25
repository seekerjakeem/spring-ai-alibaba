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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogue.ToolCapabilityQuery;

/**
 * 移植的上游测试（方法名保持上游原名；源
 * {@code dify/api/tests/unit_tests/core/workflow/generator/test_tool_catalogue.py}，行号写在各方法注释里）。
 *
 * <p>
 * <b>已移植清单（26 条）</b>：
 * <ol>
 * <li>TestInstalledToolKeys::test_empty_input_returns_empty_set（68）</li>
 * <li>TestInstalledToolKeys::test_returns_provider_tool_tuples（71）</li>
 * <li>TestInstalledToolKeys::test_dedupes_duplicate_entries（80）</li>
 * <li>TestFormatToolCatalogue::test_empty_input_returns_empty_string（89）</li>
 * <li>TestFormatToolCatalogue::test_renders_provider_slash_tool_per_line（92）</li>
 * <li>TestFormatToolCatalogue::test_includes_label_when_different_from_tool_name（105）</li>
 * <li>TestFormatToolCatalogue::test_omits_label_when_identical_to_tool_name（113）</li>
 * <li>TestFormatToolCatalogue::test_caps_only_prompt_text_while_full_inventory_remains_available（121）</li>
 * <li>TestFormatToolCatalogue::test_can_disable_prompt_cap_for_an_already_selected_catalogue（131）</li>
 * <li>TestFormatToolCatalogue::test_truncates_long_descriptions（139）</li>
 * <li>TestFormatToolCatalogue::test_strips_newlines_from_descriptions（146）</li>
 * <li>TestSelectToolCandidates::test_routes_english_capability_query_to_relevant_tool_description（153）</li>
 * <li>TestSelectToolCandidates::test_pins_explicit_identifier_and_existing_refine_tool_without_queries（174；
 * refine 图夹具按 admin 节点形状改写，见该方法注释）</li>
 * <li>TestSelectToolCandidates::test_explicit_identifier_does_not_also_pin_a_hyphenated_prefix（206）</li>
 * <li>TestSelectToolCandidates::test_reports_unmatched_capability_for_legacy_fallback（221）</li>
 * <li>TestSelectToolCandidates::test_deduplicates_one_tool_selected_by_multiple_queries（230）</li>
 * <li>TestSelectToolCandidates::test_enforces_provider_diversity（248）</li>
 * <li>TestSelectToolCandidates::test_500_tool_catalogue_never_exceeds_global_candidate_limit（262）</li>
 * <li>TestSelectToolCandidates::test_legacy_fallback_keeps_explicit_tool_beyond_first_80（279）</li>
 * <li>TestLegacyFallbackSelection::test_returns_selected_and_omitted_tools（294）</li>
 * <li>TestLegacyFallbackSelection::test_keeps_legacy_fallback_tools_compatible（305）</li>
 * <li>TestLegacyFallbackSelection::test_reports_pinned_overflow_without_fabricated_omissions（310）</li>
 * <li>TestLegacyFallbackSelection::test_empty_catalogue_has_no_omissions_or_overflow（322）</li>
 * <li>TestToolBuilderContext::test_finds_exact_provider_and_tool_pair（333）</li>
 * <li>TestToolBuilderContext::test_renders_trusted_identity_and_parameter_contract（339）</li>
 * <li>TestInstalledInventoryCatalogue::test_routing_matches_a_tool_by_its_provider_capability_metadata（675；
 * 上游经 FakeToolDaemon 构目录，此处直接按 build_tool_catalogue 的产物形状造条目）</li>
 * </ol>
 *
 * <p>
 * <b>未移植清单</b>（依赖 Dify provider 框架——{@code ToolManager}、builtin/plugin controller、plugin
 * daemon——本模块没有那套设施）：{@code TestI18nText}（434-446）、{@code TestToolDescription}（450-462）、
 * {@code TestBuildToolCatalogue}（468-620 全部）、{@code TestInstalledInventoryCatalogue} 其余两条
 * （629、640）。test 339 里依赖 {@code needs_credentials} / {@code response_contracts} /
 * {@code input_schema} 的断言上游本就没有（该测试只断言 identity 与 parameters），无缺失。
 *
 * <p>
 * 上游断言里的 {@code (provider_name, tool_name)} 二元组在本移植里按 {@code toolEntryIdentifier()}
 * 字符串比较（语义相同：provider 可能自带斜杠）。
 */
class ToolCatalogueTest {

	/** 上游 {@code _entry}（test_tool_catalogue.py:44-55）：builtin、plugin_id 空串。 */
	private static ToolCatalogueEntry entry(String provider, String tool) {
		return entry(provider, tool, "", "");
	}

	/** 上游 {@code _entry} 带 label / description 的形式。 */
	private static ToolCatalogueEntry entry(String provider, String tool, String label, String description) {
		return new ToolCatalogueEntry(provider, "builtin", tool, label, description, null, null, null);
	}

	/** 上游断言二元组列表在本移植的等价形式：按 {@code provider/tool}（含 mcp: 前缀规则）比较。 */
	private static List<String> identifiers(List<ToolCatalogueEntry> entries) {
		return entries.stream().map(ToolCatalogueEntry::toolEntryIdentifier).toList();
	}

	@Nested
	class InstalledToolKeys {

		/** 上游 68-69。 */
		@Test
		void test_empty_input_returns_empty_set() {
			assertEquals(java.util.Set.of(), ToolCatalogue.installedToolKeys(List.of()));
		}

		/** 上游 71-78：键是 (provider_name, tool_name)，不带 provider_type。 */
		@Test
		void test_returns_provider_tool_tuples() {
			var keys = ToolCatalogue.installedToolKeys(List.of(entry("google", "search"), entry("github", "list_issues")));
			assertEquals(java.util.Set.of("google/search", "github/list_issues"), keys);
		}

		/** 上游 80-85：重复条目收敛，不破坏集合契约。 */
		@Test
		void test_dedupes_duplicate_entries() {
			var keys = ToolCatalogue.installedToolKeys(List.of(entry("x", "y"), entry("x", "y")));
			assertEquals(java.util.Set.of("x/y"), keys);
		}

	}

	@Nested
	class FormatToolCatalogue {

		/** 上游 89-90。 */
		@Test
		void test_empty_input_returns_empty_string() {
			assertEquals("", ToolCatalogue.formatToolCatalogue(List.of(), ToolCatalogue.MAX_PROMPT_TOOLS));
		}

		/** 上游 92-103。 */
		@Test
		void test_renders_provider_slash_tool_per_line() {
			var out = ToolCatalogue.formatToolCatalogue(
					List.of(entry("google", "search", "", "Search the web with Google."),
							entry("time", "current_time", "", "Return the current time.")),
					ToolCatalogue.MAX_PROMPT_TOOLS);
			assertEquals(List.of("- google/search [provider_id=\"google\"; tool_name=\"search\"] — Search the web with Google.",
					"- time/current_time [provider_id=\"time\"; tool_name=\"current_time\"] — Return the current time."),
					List.of(out.split("\n", -1)));
		}

		/** 上游 105-111。 */
		@Test
		void test_includes_label_when_different_from_tool_name() {
			var out = ToolCatalogue.formatToolCatalogue(List.of(entry("google", "search", "Google Search", "Search.")),
					ToolCatalogue.MAX_PROMPT_TOOLS);
			assertEquals("- google/search (Google Search) [provider_id=\"google\"; tool_name=\"search\"] — Search.", out);
		}

		/** 上游 113-119。 */
		@Test
		void test_omits_label_when_identical_to_tool_name() {
			var out = ToolCatalogue.formatToolCatalogue(List.of(entry("time", "current_time", "current_time", "Now.")),
					ToolCatalogue.MAX_PROMPT_TOOLS);
			assertEquals("- time/current_time [provider_id=\"time\"; tool_name=\"current_time\"] — Now.", out);
		}

		/** 上游 121-129：默认只截提示词文本，完整清单仍可校验。 */
		@Test
		void test_caps_only_prompt_text_while_full_inventory_remains_available() {
			var entries = new java.util.ArrayList<ToolCatalogueEntry>();
			for (int index = 0; index < 100; index++) {
				entries.add(entry("provider", String.format("tool_%03d", index)));
			}

			var out = ToolCatalogue.formatToolCatalogue(entries, ToolCatalogue.MAX_PROMPT_TOOLS);

			assertEquals(80, out.split("\n", -1).length);
			assertTrue(out.contains("tool_079"));
			assertFalse(out.contains("tool_080"));
			assertTrue(ToolCatalogue.installedToolKeys(entries).contains("provider/tool_099"));
		}

		/** 上游 131-137：已选目录可以关掉上限（max_tools=null）。 */
		@Test
		void test_can_disable_prompt_cap_for_an_already_selected_catalogue() {
			var entries = new java.util.ArrayList<ToolCatalogueEntry>();
			for (int index = 0; index < 100; index++) {
				entries.add(entry("provider", String.format("tool_%03d", index)));
			}

			var out = ToolCatalogue.formatToolCatalogue(entries, null);

			assertEquals(100, out.split("\n", -1).length);
			assertTrue(out.contains("tool_099"));
		}

		/** 上游 139-144：超长描述截到 117 字符 + "..."。 */
		@Test
		void test_truncates_long_descriptions() {
			String longDesc = "x".repeat(200);
			var out = ToolCatalogue.formatToolCatalogue(List.of(entry("p", "t", "", longDesc)),
					ToolCatalogue.MAX_PROMPT_TOOLS);
			assertTrue(out.endsWith("..."));
			assertEquals(120, out.substring(out.indexOf(" — ") + " — ".length()).length());
		}

		/** 上游 146-149。 */
		@Test
		void test_strips_newlines_from_descriptions() {
			var out = ToolCatalogue.formatToolCatalogue(List.of(entry("p", "t", "", "line1\nline2\nline3")),
					ToolCatalogue.MAX_PROMPT_TOOLS);
			assertFalse(out.substring(out.indexOf(" — ") + " — ".length()).contains("\n"));
			assertTrue(out.contains("line1 line2 line3"));
		}

	}

	@Nested
	class SelectToolCandidates {

		/** 上游 153-172。 */
		@Test
		void test_routes_english_capability_query_to_relevant_tool_description() {
			var entries = new java.util.ArrayList<ToolCatalogueEntry>();
			for (int index = 0; index < 30; index++) {
				entries.add(entry("provider_" + index, "generic", "", "Manage generic records."));
			}
			entries.add(entry("langgenius/google/google", "search", "Google Search",
					"Search the current web and return internet results."));

			var selection = ToolCatalogue.selectToolCandidates(entries,
					List.of(new ToolCapabilityQuery("web search", List.of("internet", "current", "results"))), "", null);

			assertEquals(List.of("langgenius/google/google/search"), identifiers(selection.entries()));
			assertEquals(List.of(), selection.unmatchedQueries());
		}

		/**
		 * 上游 174-204。控制者补充 F：{@code current_graph} 路径本身要移植；夹具按 admin 节点形状写
		 * （{@code data.provider_id} / {@code data.tool_name} / {@code data.provider_type}——与上游键相同，
		 * 上游夹具缺 {@code provider_type} 时按 {@code "builtin"} 兜底，本夹具省略该键走同一分支）。
		 */
		@Test
		void test_pins_explicit_identifier_and_existing_refine_tool_without_queries() {
			var entries = List.of(entry("langgenius/google/google", "search"),
					entry("langgenius/time/time", "current_time"), entry("other", "tool"));
			Map<String, Object> data = new LinkedHashMap<>();
			data.put("type", "tool");
			data.put("provider_id", "langgenius/time/time");
			data.put("tool_name", "current_time");
			Map<String, Object> node = new LinkedHashMap<>();
			node.put("id", "time-node");
			node.put("data", data);
			Map<String, Object> currentGraph = new LinkedHashMap<>();
			currentGraph.put("nodes", List.of(node));

			var selection = ToolCatalogue.selectToolCandidates(entries, List.of(),
					"Use langgenius/google/google/search for this step.", currentGraph);

			assertEquals(List.of("langgenius/google/google/search", "langgenius/time/time/current_time"),
					identifiers(selection.entries()));
			assertEquals(2, selection.pinnedCount());
		}

		/** 上游 206-219：显式标识符不得连带钉住带连字符前缀的另一个工具（右边界正则钉住）。 */
		@Test
		void test_explicit_identifier_does_not_also_pin_a_hyphenated_prefix() {
			var entries = List.of(entry("provider", "search"), entry("provider", "search-web"));

			var selection = ToolCatalogue.selectToolCandidates(entries, List.of(), "Use provider/search-web exactly.",
					null);

			assertEquals(List.of(entries.get(1)), selection.entries());
			assertEquals(1, selection.pinnedCount());
		}

		/** 上游 221-228。 */
		@Test
		void test_reports_unmatched_capability_for_legacy_fallback() {
			var selection = ToolCatalogue.selectToolCandidates(
					List.of(entry("records", "list", "", "List stored database records.")),
					List.of(new ToolCapabilityQuery("synthesize quantum music", List.of("qubits", "melody"))), "", null);

			assertEquals(List.of(), selection.entries());
			assertEquals(List.of("synthesize quantum music"), selection.unmatchedQueries());
		}

		/** 上游 230-246。 */
		@Test
		void test_deduplicates_one_tool_selected_by_multiple_queries() {
			var entries = List.of(entry("langgenius/google/google", "search", "Google Search",
					"Search the current web and return internet results."));
			var queries = List.of(new ToolCapabilityQuery("web search", List.of("internet")),
					new ToolCapabilityQuery("internet lookup", List.of("web")));

			var selection = ToolCatalogue.selectToolCandidates(entries, queries, "", null);

			assertEquals(entries, selection.entries());
		}

		/** 上游 248-260：同一 provider 的条目数受 MAX_ROUTED_TOOLS_PER_PROVIDER 限制，且结果确定。 */
		@Test
		void test_enforces_provider_diversity() {
			var words = List.of("alpha", "bravo", "charlie", "delta", "echo");
			var entries = new java.util.ArrayList<ToolCatalogueEntry>();
			for (String word : words) {
				entries.add(entry("large_provider", word + "_action", "", "Perform the " + word + " capability."));
			}
			var queries = words.stream().map(word -> new ToolCapabilityQuery(word, List.of(word))).toList();

			var selection = ToolCatalogue.selectToolCandidates(entries, queries, "", null);

			assertEquals(ToolCatalogue.MAX_ROUTED_TOOLS_PER_PROVIDER,
					selection.entries().stream().filter(e -> "large_provider".equals(e.providerName())).count());
			assertEquals(ToolCatalogue.selectToolCandidates(entries, queries, "", null), selection);
		}

		/** 上游 262-277：500 条目录也绝不越过全局候选上限。 */
		@Test
		void test_500_tool_catalogue_never_exceeds_global_candidate_limit() {
			var words = List.of("alpha", "bravo", "charlie", "delta", "echo");
			var entries = new java.util.ArrayList<ToolCatalogueEntry>();
			for (int index = 0; index < 500; index++) {
				entries.add(entry(String.format("provider_%03d", index), String.format("tool_%03d", index), "",
						"Handle " + words.get(index % words.size()) + " operations."));
			}
			var queries = words.stream().map(word -> new ToolCapabilityQuery(word, List.of(word))).toList();

			var selection = ToolCatalogue.selectToolCandidates(entries, queries, "", null);

			assertEquals(15, selection.entries().size());
			assertTrue(selection.entries().size() <= ToolCatalogue.MAX_ROUTED_TOOL_CANDIDATES);
		}

		/** 上游 279-290：显式工具越过前 80 保留（legacy fallback 的 pin 语义）。 */
		@Test
		void test_legacy_fallback_keeps_explicit_tool_beyond_first_80() {
			var entries = new java.util.ArrayList<ToolCatalogueEntry>();
			for (int index = 0; index < 100; index++) {
				entries.add(entry("provider", String.format("tool_%03d", index)));
			}

			var selected = ToolCatalogue.selectLegacyFallbackTools(entries, "Use provider/tool_099 exactly.", null);

			assertEquals(80, selected.size());
			assertEquals("tool_099", selected.get(0).toolName());
			assertTrue(selected.stream().anyMatch(e -> "tool_078".equals(e.toolName())));
			assertTrue(selected.stream().noneMatch(e -> "tool_079".equals(e.toolName())));
		}

	}

	@Nested
	class LegacyFallbackSelection {

		/** 上游 294-303。 */
		@Test
		void test_returns_selected_and_omitted_tools() {
			var entries = new java.util.ArrayList<ToolCatalogueEntry>();
			for (int index = 0; index < 100; index++) {
				entries.add(entry("provider", String.format("tool_%03d", index)));
			}

			var selection = ToolCatalogue.selectLegacyFallbackSelection(entries, "", null);

			assertEquals(entries.subList(0, 80), selection.entries());
			assertEquals(entries.subList(80, 100), selection.omittedEntries());
			assertEquals(0, selection.pinnedCount());
			assertEquals(80, selection.limit());
			assertEquals(0, selection.overflowCount());
		}

		/** 上游 305-308。 */
		@Test
		void test_keeps_legacy_fallback_tools_compatible() {
			var entries = new java.util.ArrayList<ToolCatalogueEntry>();
			for (int index = 0; index < 100; index++) {
				entries.add(entry("provider", String.format("tool_%03d", index)));
			}

			assertEquals(ToolCatalogue.selectLegacyFallbackSelection(entries, "", null).entries(),
					ToolCatalogue.selectLegacyFallbackTools(entries, "", null));
		}

		/** 上游 310-320：pin 溢出如实上报，不伪造 omitted。 */
		@Test
		void test_reports_pinned_overflow_without_fabricated_omissions() {
			var entries = new java.util.ArrayList<ToolCatalogueEntry>();
			for (int index = 0; index < 85; index++) {
				entries.add(entry("provider", String.format("tool_%03d", index)));
			}
			String explicitText = "Use "
					+ String.join(", ", entries.stream().map(e -> "provider/" + e.toolName()).toList()) + " exactly.";

			var selection = ToolCatalogue.selectLegacyFallbackSelection(entries, explicitText, null);

			assertEquals(entries, selection.entries());
			assertEquals(List.of(), selection.omittedEntries());
			assertEquals(85, selection.pinnedCount());
			assertEquals(80, selection.limit());
			assertEquals(5, selection.overflowCount());
		}

		/** 上游 322-329。 */
		@Test
		void test_empty_catalogue_has_no_omissions_or_overflow() {
			var selection = ToolCatalogue.selectLegacyFallbackSelection(List.of(), "", null);

			assertEquals(List.of(), selection.entries());
			assertEquals(List.of(), selection.omittedEntries());
			assertEquals(0, selection.pinnedCount());
			assertEquals(80, selection.limit());
			assertEquals(0, selection.overflowCount());
		}

	}

	@Nested
	class ToolBuilderContext {

		/** 上游 333-337。 */
		@Test
		void test_finds_exact_provider_and_tool_pair() {
			var entries = List.of(entry("google", "search"), entry("google", "maps"));

			assertEquals(entries.get(0), ToolCatalogue.findToolEntry(entries, "google", "search", null).orElse(null));
			assertTrue(ToolCatalogue.findToolEntry(entries, "google", "missing", null).isEmpty());
		}

		/** 上游 339-376：身份与参数契约按 extra / parameters 里给定的字段照搬。 */
		@Test
		void test_renders_trusted_identity_and_parameter_contract() {
			Map<String, Object> extra = new LinkedHashMap<>();
			extra.put("plugin_id", "langgenius/google");
			extra.put("plugin_unique_identifier", "langgenius/google:1.0@checksum");
			List<Map<String, Object>> parameters = new java.util.ArrayList<>();
			parameters.add(param(new Object[][] { { "name", "" }, { "type", "string" }, { "form", "llm" },
					{ "required", false } }));
			parameters.add(param(new Object[][] { { "name", "query" }, { "type", "string" }, { "form", "llm" },
					{ "required", true }, { "default", null }, { "options", List.of() },
					{ "llm_description", "The search query." } }));
			parameters.add(param(new Object[][] { { "name", "safe_search" }, { "type", "select" }, { "form", "form" },
					{ "required", false }, { "default", "moderate" },
					{ "options", List.of(Map.of("value", "moderate"), Map.of("value", "off")) } }));
			var entry = new ToolCatalogueEntry("langgenius/google/google", "builtin", "search", "Google Search",
					"Search the web.", parameters, null, extra);

			var out = ToolCatalogue.formatToolBuilderContext(entry);

			assertTrue(out.contains("Selected installed tool"));
			assertTrue(out.contains("\"provider_type\":\"builtin\""));
			assertTrue(out.contains("\"plugin_id\":\"langgenius/google\""));
			assertTrue(out.contains("query: string, form=llm, required"));
			assertTrue(out.contains("safe_search: select, form=form, optional — options=[\"moderate\",\"off\"]; default=\"moderate\""));
			assertFalse(out.contains("- : string"));
		}

		/** 上游参数字典的小构造器（保持插入顺序）。 */
		private static Map<String, Object> param(Object[][] pairs) {
			Map<String, Object> map = new LinkedHashMap<>();
			for (Object[] pair : pairs) {
				map.put((String) pair[0], pair[1]);
			}
			return map;
		}

	}

	@Nested
	class InstalledInventoryCatalogue {

		/**
		 * 上游 675-707：按 provider 能力元数据路由命中。上游经 FakeToolDaemon 走 build_tool_catalogue
		 * 构目录；build_tool_catalogue 不在移植范围（依赖 plugin daemon），此处直接按其产物形状造同一条目。
		 */
		@Test
		void test_routing_matches_a_tool_by_its_provider_capability_metadata() {
			Map<String, Object> extra = new LinkedHashMap<>();
			extra.put("provider_label", "Huddle");
			extra.put("provider_description", "Notify teammates in shared chat channels.");
			extra.put("provider_tags", List.of("social"));
			var entries = List.of(new ToolCatalogueEntry("acme/huddle/huddle", "builtin", "post", "Post", "Send text.",
					null, null, extra));

			var selection = ToolCatalogue.selectToolCandidates(entries,
					List.of(new ToolCapabilityQuery("notify teammates", List.of("chat channel"))), "", null);

			assertTrue(ToolCatalogue.installedToolKeys(selection.entries()).contains("acme/huddle/huddle/post"));
			assertEquals(List.of(), selection.unmatchedQueries());
		}

	}

}
