package com.alibaba.cloud.ai.studio.generator.generator.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.alibaba.cloud.ai.studio.generator.generator.Json;
import com.alibaba.cloud.ai.studio.generator.generator.Graphs;
import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogueEntry;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.StageSchemaException;

/**
 * {@link ToolHydrator} 的测试。
 *
 * <p>
 * {@code @Nested Admin} 是计划 Step 1 给出的三条用例（第一条与第二条的断言照计划原文、第三条计划只留了注释，
 * 这里补成真断言）加几条形状钉子；{@code @Nested Upstream} 说明上游水合用例为何不能直调移植。
 *
 * <p>
 * <b>未移植清单</b>（都是 {@code node_type == "tool"} 的 Dify 概念与 Dify 键，admin 没有对应物）：
 * <ul>
 * <li>{@code test_structured_tool_selection_hydrates_trusted_installed_metadata}（test_runner.py:2524-2610）——
 * 直调 {@code _hydrate_tool_nodes}，但夹具是 {@code node_type: "tool"} 的 Dify 节点、断言 {@code provider_id} /
 * {@code paramSchemas} / {@code tool_parameters} / {@code tool_configurations} / {@code params} /
 * {@code output_schema} 六个 admin 没有的键（补充说明 F 的跳过清单）。本任务把它的<b>行为</b>（结构化选择命中目录、
 * 供应方身份被覆盖、模型编造的参数被滤掉）在 {@code Admin} 里用 admin 形状重述。</li>
 * <li>{@code test_tool_hydration_skips_unrelated_nodes_and_can_resolve_from_graph_data}（test_runner.py:2646-2709）
 * ——同上（{@code node_type == "tool"} 与 {@code output_schema}）；其两个行为（无关节点跳过、目录条目解析不到时
 * 跳过）由 {@code Admin} 的用例重述。</li>
 * <li>{@code test_tool_selection_falls_back_to_exact_identifier_in_purpose}（test_runner.py:2612-2633）与
 * {@code test_purpose_fallback_does_not_select_a_prefix_tool}（test_runner.py:2635-2645）——这两条只测
 * {@code _find_planned_tool_entry}（{@code ToolCatalogue.resolveToolEntry} 的薄包装），解析器本身已由任务 1 的
 * {@code ToolCatalogueTest} 覆盖，这里不重复。</li>
 * <li>上游 12 条 {@code TestDynamicToolRouting}（test_runner.py:154-463）经 {@code generate_workflow_graph}
 * 端到端——路由选择部分已由任务 5 的端到端夹具覆盖（补充说明 B）。</li>
 * </ul>
 *
 * @see runner.py:1613-1716 _hydrate_tool_nodes
 */
class ToolHydratorTest {

	// —— 计划 Step 1 的 Admin 用例 ——

	@Nested
	class Admin {

		/**
		 * 计划 Step 1 的 {@code mcpIdentityAndParametersComeFromTheCatalogue}：MCP 身份与参数都取自目录，
		 * 图里原有的是模型猜测的 {@code wrong}；不在目录参数表里的 {@code bogus} 被丢掉。
		 */
		@Test
		void mcpIdentityAndParametersComeFromTheCatalogue() {
			ToolCatalogueEntry entry = new ToolCatalogueEntry("2133383258358964226", "mcp", "bing_search", "Search",
					"web search", List.of(Map.of("key", "query", "type", "String", "required", true, "desc", "")),
					List.of(Map.of("key", "output", "type", "String")), Map.of("server_name", "Search"));
			Map<String, Object> planNode = Json.readMap(
					"{\"id\":\"node4\",\"node_type\":\"MCP\",\"tool\":{\"provider_id\":\"2133383258358964226\",\"tool_name\":\"bing_search\"},\"purpose\":\"p\"}");
			Map<String, Object> graph = Graphs.graph(List.of(Graphs.node("node4", "MCP",
					"{\"input_params\":[{\"key\":\"query\",\"value_from\":\"refer\",\"value\":\"${sys.query}\",\"type\":\"String\"},"
							+ "{\"key\":\"bogus\",\"value_from\":\"input\",\"value\":\"x\",\"type\":\"String\"}],"
							+ "\"node_param\":{\"server_code\":\"wrong\",\"tool_name\":\"wrong\"}}")),
					List.of());
			ToolHydrator.hydrate(graph, List.of(planNode), List.of(entry));
			Map<?, ?> data = Graphs.data(Graphs.nodes(graph).get(0));
			assertEquals(Json.readMap(
					"{\"server_code\":\"2133383258358964226\",\"server_name\":\"Search\",\"tool_name\":\"bing_search\"}"),
					data.get("node_param"));
			assertEquals(Json.read("[{\"key\":\"query\",\"value_from\":\"refer\",\"value\":\"${sys.query}\",\"type\":\"String\"}]"),
					data.get("input_params"));
			assertEquals(Json.read("[{\"key\":\"output\",\"type\":\"String\"}]"), data.get("output_params"));
		}

		/**
		 * 计划 Step 1 的 {@code unknownParametersAreNotFiltered}（断言照计划原文）。
		 *
		 * <p>
		 * 注意：计划原文里图的节点 id 是 {@code MCP_a1b2}、计划节点 id 是 {@code node4}，两者对不上——所以这条
		 * 用例实际断言的是"没找到对应计划节点的普通节点原样不动"。目录参数未知（{@code parameters} 为 {@code null}）
		 * 时 {@code input_params} 不动的语义由 {@link #unknownParametersKeepTheInputBindings} 真跑。
		 */
		@Test
		void unknownParametersAreNotFiltered() {
			ToolCatalogueEntry entry = new ToolCatalogueEntry("2133380047921242114", "mcp", "risk_search", "", "",
					null, null, Map.of());
			Map<String, Object> graph = Graphs.graph(List.of(Graphs.node("MCP_a1b2", "MCP",
					"{\"input_params\":[{\"key\":\"anything\",\"value_from\":\"refer\",\"value\":\"${sys.query}\",\"type\":\"String\"}],"
							+ "\"node_param\":{}}")),
					List.of());
			ToolHydrator.hydrate(graph, List.of(Json.readMap(
					"{\"id\":\"node4\",\"node_type\":\"MCP\",\"tool\":{\"provider_id\":\"2133380047921242114\",\"tool_name\":\"risk_search\"}}")),
					List.of(entry));
			assertEquals(1,
					((List<?>) Graphs.data(Graphs.nodes(graph).get(0)).get("input_params")).size());
		}

		/** 计划 Step 1 的 {@code nonToolNodesAreUntouched}（计划只留了注释）：普通节点经水合后逐字不变。 */
		@Test
		void nonToolNodesAreUntouched() {
			Map<String, Object> graph = Graphs.graph(
					List.of(Graphs.node("LLM_c3d4", "LLM", "{\"input_params\":[],\"output_params\":[],"
							+ "\"node_param\":{\"sys_prompt_content\":\"s\",\"prompt_content\":\"p\"}}")),
					List.of());
			Map<String, Object> before = Json.copy(Graphs.nodes(graph).get(0));
			ToolHydrator.hydrate(graph, List.of(Json.readMap(
					"{\"id\":\"LLM_c3d4\",\"node_type\":\"LLM\",\"purpose\":\"p\"}")),
					List.of(new ToolCatalogueEntry("provider", "mcp", "tool", "Label", "", null, null, Map.of())));
			assertEquals(before, Graphs.nodes(graph).get(0));
		}

		/** 目录对这件工具没有参数信息（{@code parameters} 为 {@code null}）时入参与输出都不动，身份照盖。 */
		@Test
		void unknownParametersKeepTheInputBindings() {
			ToolCatalogueEntry entry = new ToolCatalogueEntry("2133380047921242114", "mcp", "risk_search", "", "",
					null, null, Map.of("server_name", "Risk"));
			Map<String, Object> graph = Graphs.graph(List.of(Graphs.node("MCP_a1b2", "MCP",
					"{\"input_params\":[{\"key\":\"anything\",\"value_from\":\"refer\",\"value\":\"${sys.query}\",\"type\":\"String\"}],"
							+ "\"output_params\":[{\"key\":\"kept\",\"type\":\"String\"}],\"node_param\":{}}")),
					List.of());
			ToolHydrator.hydrate(graph, List.of(Json.readMap(
					"{\"id\":\"MCP_a1b2\",\"node_type\":\"MCP\",\"tool\":{\"provider_id\":\"2133380047921242114\",\"tool_name\":\"risk_search\"}}")),
					List.of(entry));
			Map<?, ?> data = Graphs.data(Graphs.nodes(graph).get(0));
			assertEquals(1, ((List<?>) data.get("input_params")).size());
			assertEquals(Json.read("[{\"key\":\"kept\",\"type\":\"String\"}]"), data.get("output_params"));
			assertEquals(Json.readMap("{\"server_code\":\"2133380047921242114\",\"server_name\":\"Risk\",\"tool_name\":\"risk_search\"}"),
					data.get("node_param"));
		}

		/** Plugin 的键映射（{@code AdminNodeChecks.NODE_PARAM_KEYS} 的 Plugin 键集合）。 */
		@Test
		void pluginIdentityUsesThePluginNodeParamKeys() {
			ToolCatalogueEntry entry = new ToolCatalogueEntry("2100000000000000001", "plugin", "weather", "Weather",
					"Look up the weather.",
					List.of(Map.of("key", "city", "type", "String")), List.of(Map.of("key", "forecast", "type", "String")),
					Map.of("tool_id", "2100000000000000002"));
			Map<String, Object> graph = Graphs.graph(List.of(Graphs.node("Plugin_a1b2", "Plugin",
					"{\"input_params\":[{\"key\":\"city\",\"value_from\":\"refer\",\"value\":\"${sys.query}\",\"type\":\"String\"}],"
							+ "\"node_param\":{\"plugin_id\":\"wrong\",\"tool_name\":\"wrong\"}}")),
					List.of());
			ToolHydrator.hydrate(graph, List.of(Json.readMap(
					"{\"id\":\"Plugin_a1b2\",\"node_type\":\"Plugin\",\"tool\":{\"provider_id\":\"2100000000000000001\",\"tool_name\":\"weather\"},\"purpose\":\"p\"}")),
					List.of(entry));
			Map<?, ?> data = Graphs.data(Graphs.nodes(graph).get(0));
			assertEquals(Json.readMap("{\"plugin_id\":\"2100000000000000001\",\"tool_name\":\"weather\","
					+ "\"plugin_name\":\"Weather\",\"tool_id\":\"2100000000000000002\"}"), data.get("node_param"));
			assertEquals(Json.read("[{\"key\":\"forecast\",\"type\":\"String\"}]"), data.get("output_params"));
		}

		/** 计划里没有结构化选择器、图里也没有可解析身份时跳过（Dify runner.py:1647-1655）。 */
		@Test
		void unresolvedEntriesAreSkipped() {
			ToolCatalogueEntry entry = new ToolCatalogueEntry("time", "mcp", "current_time", "Current Time", "", List.of(), null,
					Map.of());
			Map<String, Object> graph = Graphs.graph(List.of(Graphs.node("MCP_a1b2", "MCP",
					"{\"input_params\":[],\"node_param\":{\"server_code\":\"Missing\",\"tool_name\":\"tool\"}}")), List.of());
			Map<String, Object> before = Json.copy(Graphs.nodes(graph).get(0));
			ToolHydrator.hydrate(graph, List.of(Json.readMap(
					"{\"id\":\"MCP_a1b2\",\"node_type\":\"MCP\",\"purpose\":\"Use Missing/tool.\"}")),
					List.of(entry));
			assertEquals(before, Graphs.nodes(graph).get(0));
		}

		/** 图里的既有身份字段可用来解析（Dify runner.py:1647-1653 的 {@code find_tool_entry} 回退）。 */
		@Test
		void identityCanBeResolvedFromTheExistingGraphData() {
			ToolCatalogueEntry entry = new ToolCatalogueEntry("time", "mcp", "current_time", "Current Time", "", List.of(),
					List.of(Map.of("key", "now", "type", "String")), Map.of());
			Map<String, Object> graph = Graphs.graph(List.of(Graphs.node("MCP_a1b2", "MCP",
					"{\"input_params\":[],\"output_params\":[],\"node_param\":{\"server_code\":\"time\",\"tool_name\":\"current_time\"}}")),
					List.of());
			ToolHydrator.hydrate(graph,
					List.of(Json.readMap("{\"id\":\"MCP_a1b2\",\"node_type\":\"MCP\",\"purpose\":\"Return the time.\"}")),
					List.of(entry));
			Map<?, ?> data = Graphs.data(Graphs.nodes(graph).get(0));
			// 目录条目没有 server_name：可选身份键"有则写"，这里不写（同 Dify 对缺失值的清理意图）
			assertEquals(Json.readMap("{\"server_code\":\"time\",\"tool_name\":\"current_time\"}"),
					data.get("node_param"));
			assertEquals(Json.read("[{\"key\":\"now\",\"type\":\"String\"}]"), data.get("output_params"));
		}

		/**
		 * 未解析的权威选择在最前面就失败，且<b>图一个字节都不改</b>（Dify runner.py:1629-1631 在任何图改动之前抛
		 * {@code _StageSchemaError}）。
		 */
		@Test
		void authoritativeSelectorErrorsRaiseBeforeAnyMutation() {
			Map<String, Object> graph = Graphs.graph(List.of(Graphs.node("MCP_a1b2", "MCP",
					"{\"input_params\":[],\"node_param\":{\"server_code\":\"stale\"}}")), List.of());
			Map<String, Object> before = Json.copy(Graphs.nodes(graph).get(0));
			List<Map<String, Object>> planNodes = List.of(Json.readMap(
					"{\"id\":\"MCP_a1b2\",\"node_type\":\"MCP\",\"tool\":{\"provider_id\":\"gone\",\"provider_type\":\"mcp\",\"tool_name\":\"tool\"}}"));
			StageSchemaException raised = assertThrows(StageSchemaException.class, () -> ToolHydrator.hydrate(graph,
					planNodes, List.of(new ToolCatalogueEntry("provider", "mcp", "tool", "Label", "", null, null, Map.of()))));
			assertEquals("Tool selection", raised.stage);
			assertEquals(
					"Planned Tool identity is unavailable or ambiguous; select an exact installed provider type.",
					raised.getMessage().substring((raised.stage + " schema invalid: ").length()));
			assertEquals(before, Graphs.nodes(graph).get(0));
		}

		/** 没有目录就直接返回（Dify runner.py:1632-1633），普通节点与工具节点都不动。 */
		@Test
		void anEmptyCatalogueLeavesTheGraphUntouched() {
			Map<String, Object> graph = Graphs.graph(List.of(Graphs.node("MCP_a1b2", "MCP",
					"{\"input_params\":[{\"key\":\"query\",\"type\":\"String\"}],\"node_param\":{\"tool_name\":\"wrong\"}}")),
					List.of());
			Map<String, Object> before = Json.copy(Graphs.nodes(graph).get(0));
			ToolHydrator.hydrate(graph,
					List.of(Json.readMap("{\"id\":\"MCP_a1b2\",\"node_type\":\"MCP\",\"purpose\":\"p\"}")), new ArrayList<>());
			assertEquals(before, Graphs.nodes(graph).get(0));
		}

	}

	// —— 上游水合用例：为何不能直调移植（见类注释的未移植清单） ——

	@Nested
	class Upstream {

		/**
		 * 上游直调 {@code _hydrate_tool_nodes} 的用例都以 {@code node_type == "tool"} 的 Dify 节点为夹具；admin 的
		 * 工具节点是 MCP / Plugin（{@code AdminNodeTypes.toolNode()}），所以同一份夹具在 admin 侧必然"找不到对应计划
		 * 节点"——这正是跳过而非失败的原因。这里钉住该语义：{@code node_type} 不在 admin 工具词表里时，即便图节点是
		 * 工具节点、目录里有身份匹配的条目，也不水合。
		 */
		@Test
		void aDifyToolTypedPlanNodeIsNotHydrated() {
			ToolCatalogueEntry entry = new ToolCatalogueEntry("langgenius/google/google", "builtin", "search",
					"Google Search", "Search the web.", List.of(Map.of("key", "query", "type", "string")), null,
					Map.of("plugin_id", "langgenius/google"));
			Map<String, Object> graph = Graphs.graph(List.of(Graphs.node("tool1", "MCP",
					"{\"input_params\":[],\"node_param\":{\"server_code\":\"hallucinated\",\"tool_name\":\"fake\"}}")),
					List.of());
			Map<String, Object> before = Json.copy(Graphs.nodes(graph).get(0));
			ToolHydrator.hydrate(graph, List.of(Json.readMap(
					"{\"id\":\"tool1\",\"node_type\":\"tool\",\"purpose\":\"Search using langgenius/google/google/search.\","
							+ "\"tool\":{\"provider_id\":\"langgenius/google/google\",\"tool_name\":\"search\"}}")),
					List.of(entry));
			assertEquals(before, Graphs.nodes(graph).get(0));
		}

		/** 同一个图节点换上 admin 的工具类型后就会被水合——差异只来自计划节点的 {@code node_type} 词表。 */
		@Test
		void theSameFixtureHydratesOnceThePlanUsesAnAdminToolType() {
			ToolCatalogueEntry entry = new ToolCatalogueEntry("langgenius/google/google", "mcp", "search",
					"Google Search", "Search the web.", null, null, Map.of("server_name", "Google"));
			Map<String, Object> graph = Graphs.graph(List.of(Graphs.node("tool1", "MCP",
					"{\"input_params\":[],\"node_param\":{\"server_code\":\"hallucinated\",\"tool_name\":\"fake\"}}")),
					List.of());
			ToolHydrator.hydrate(graph, List.of(Json.readMap(
					"{\"id\":\"tool1\",\"node_type\":\"MCP\",\"purpose\":\"Search using langgenius/google/google/search.\","
							+ "\"tool\":{\"provider_id\":\"langgenius/google/google\",\"tool_name\":\"search\"}}")),
					List.of(entry));
			Map<?, ?> data = Graphs.data(Graphs.nodes(graph).get(0));
			assertEquals(Json.readMap("{\"server_code\":\"langgenius/google/google\",\"server_name\":\"Google\",\"tool_name\":\"search\"}"),
					data.get("node_param"));
		}

		/** {@code data} 不是对象时跳过（Dify runner.py:1643-1645 的 {@code isinstance(data, dict)}）。 */
		@Test
		void aNonObjectDataIsSkipped() {
			Map<String, Object> graph = new LinkedHashMap<>();
			Map<String, Object> odd = new LinkedHashMap<>();
			odd.put("id", "MCP_a1b2");
			odd.put("data", "invalid");
			graph.put("nodes", new ArrayList<>(List.of(odd)));
			graph.put("edges", new ArrayList<>());
			ToolHydrator.hydrate(graph, List.of(Json.readMap(
					"{\"id\":\"MCP_a1b2\",\"node_type\":\"MCP\",\"tool\":{\"provider_id\":\"time\",\"tool_name\":\"current_time\"}}")),
					List.of(new ToolCatalogueEntry("time", "mcp", "current_time", "Current Time", "", List.of(), null, Map.of())));
			assertEquals("invalid", odd.get("data"));
		}

	}

}
