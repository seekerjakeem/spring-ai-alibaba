package com.alibaba.cloud.ai.studio.generator.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.alibaba.cloud.ai.studio.generator.generator.Graphs;
import com.alibaba.cloud.ai.studio.generator.generator.Json;
import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;

/**
 * {@link AdminEngine}：{@link WorkflowEngine} 的 admin 实现，引擎事实全部来自计划 3 的规则类与设计稿 §9.2–§9.5。
 * 期望值取自计划 4a·任务 1；id 后缀、引用语法、分支键的规则分别由计划 3 的对应单测逐条固定。
 */
class AdminEngineTest {
	private final AdminEngine engine = new AdminEngine();

	@Test void vocabularyComesFromTheAdminFacts() {
		assertEquals(Set.of("IteratorStart", "IteratorEnd", "ParallelStart", "ParallelEnd"),
				engine.generatorOwnedMarkerTypes());
		assertEquals(Set.of("Iterator", "Parallel"), engine.containerTypes());
		assertEquals("IteratorStart", engine.containerMarkerType("Iterator", true));
		assertEquals("IteratorEnd", engine.containerMarkerType("Iterator", false));
		assertEquals("ParallelStart", engine.containerMarkerType("Parallel", true));
		assertNull(engine.containerMarkerType("LLM", true));
		assertEquals("Start", engine.startNodeType());
		assertEquals("End", engine.workflowTerminalType());
		assertEquals(Set.of("fail"), engine.uncountedUnusedKeys());
		assertTrue(engine.dataIdFields().isEmpty());
	}

	@Test void idsFollowTheTypePrefixedScheme() {
		assertTrue(engine.isValidNodeId(Graphs.node("LLM_9V8G", "LLM", "{}")));
		assertFalse(engine.isValidNodeId(Graphs.node("node1", "LLM", "{}")));
		assertFalse(engine.isValidNodeId(Graphs.node("End_OJNP", "LLM", "{}"))); // 前缀必须是自己类型
		assertEquals("Start_115t", engine.sanitizeNodeId(Graphs.node("node1", "Start", "{}"), new HashSet<>()));
		assertEquals("IteratorStart_107n", engine.markerNodeId("Iterator_107n", "IteratorStart"));
		assertEquals("IteratorEnd_107n", engine.markerNodeId("Iterator_107n", "IteratorEnd"));
	}

	@Test void referencesAreDollarBraceExpressions() {
		Set<WorkflowEngine.Ref> refs = new LinkedHashSet<>();
		engine.collectRefs(Json.readMap("{\"prompt_content\":\"${Start_x.city} ${sys.query}\","
				+ "\"node_param\":{\"value_from\":\"refer\",\"value\":\"Start_x.day\"}}"), refs);
		assertEquals(Set.of(new WorkflowEngine.Ref("Start_x", "city"), new WorkflowEngine.Ref("sys", "query"),
				new WorkflowEngine.Ref("Start_x", "day")), refs);
		assertEquals("${LLM_x.result}", engine.rewriteVariable("${LLM_x.text}", "LLM_x", "text", "result"));
		assertEquals("${LLM_080o.output}", engine.rewriteId("${node2.output}", "node2", "LLM_080o"));
		assertTrue(engine.alwaysResolved("sys"));
		assertFalse(engine.alwaysResolved("conversation"));
		assertEquals("${Start_x.city}", engine.referenceDisplay("Start_x", "city"));
		assertEquals("", engine.unresolvedReferenceHint(Json.readMap("{\"type\":\"LLM\"}")));
	}

	@Test void conversationNamespaceMustBeDeclared() {
		Map<String, Object> graph = Json.readMap("{\"nodes\":[],\"edges\":[],"
				+ "\"global_config\":{\"variable_config\":{\"conversation_params\":[{\"key\":\"dest\"}]}}}");
		assertEquals(Optional.of(true), engine.namespaceStatus(graph, "conversation", "dest"));
		assertEquals(Optional.of(false), engine.namespaceStatus(graph, "conversation", "missing"));
		assertEquals(Optional.of(true), engine.namespaceStatus(graph, "sys", "query"));
		assertEquals(Optional.empty(), engine.namespaceStatus(graph, "Start_x", "city"));
	}

	@Test void handlesLiveInAKeySpaceAndAreQualifiedWithTheNodeId() {
		assertEquals("source", engine.edgeKey(null, "Judge_x"));
		assertEquals("source", engine.edgeKey("", "Judge_x"));
		assertEquals("source", engine.edgeKey("source", "Judge_x"));
		assertEquals("source", engine.edgeKey("Judge_x", "Judge_x"));
		assertEquals("true", engine.edgeKey("Judge_x_true", "Judge_x"));
		assertEquals("true", engine.edgeKey("true", "Judge_x"));
		assertEquals("Judge_x", engine.qualifyHandle("Judge_x", "source"));
		assertEquals("Judge_x_default", engine.qualifyHandle("Judge_x", "default"));
		assertEquals("Judge_x_true", engine.qualifyHandle("Judge_x", "true"));
		assertEquals("Script_x_fail", engine.qualifyHandle("Script_x", "fail"));
		Map<String, Object> judge = Graphs.node("Judge_x", "Judge",
				"{\"node_param\":{\"branches\":[{\"id\":\"default\"},{\"id\":\"true\"}]}}");
		assertEquals(List.of("true", "default"), engine.declaredBranchKeys(judge));
		assertEquals("default", engine.nameAliases(judge, List.of("true", "default")).get("else"));
		assertFalse(engine.isPlainFailBranch(judge));
	}

	@Test void failBranchIsOnlyDeclaredWhereTheRuntimeHonoursIt() {
		String fail = "{\"node_param\":{\"try_catch_config\":{\"strategy\":\"failBranch\"}}}";
		// 支持集里的普通节点
		assertEquals(List.of("source", "fail"), engine.declaredBranchKeys(Graphs.node("Script_x1", "Script", fail)));
		// 运行时不认，不声明 fail
		assertEquals(List.of("source"), engine.declaredBranchKeys(Graphs.node("LLM_x1", "LLM", fail)));
		assertTrue(engine.isPlainFailBranch(Graphs.node("Script_x1", "Script", fail)));
		assertFalse(engine.isPlainFailBranch(Graphs.node("LLM_x1", "LLM", fail)));
		assertFalse(engine.nameAliases(Graphs.node("LLM_x1", "LLM", fail), List.of("source")).containsValue("fail"));
		assertEquals(List.of("true", "default"), engine.declaredBranchKeys(Graphs.node("Judge_x", "Judge",
				"{\"node_param\":{\"branches\":[{\"id\":\"default\"},{\"id\":\"true\"}],"
						+ "\"try_catch_config\":{\"strategy\":\"failBranch\"}}}")));
		// 闸门的另一半：未知类型（admin 有意不收的 AppCustom）一样不声明 fail
		Map<String, Object> unknownNode = Graphs.node("AppCustom_x1", "AppCustom", fail);
		assertEquals(List.of("source"), engine.declaredBranchKeys(unknownNode));
		assertFalse(engine.isPlainFailBranch(unknownNode));
		assertFalse(engine.nameAliases(unknownNode, List.of("source")).containsValue("fail"));
	}

	@Test void startVariablesAreInjectedAsDeclaredInputs() {
		Map<String, Object> start = Graphs.node("Start_x", "Start", "{\"output_params\":[]}");
		engine.injectStartVariable(start, "docs_url");
		engine.injectStartVariable(start, "docs_url");
		assertEquals(Json.read("[{\"key\":\"docs_url\",\"type\":\"String\",\"desc\":\"Docs Url\"}]"),
				Graphs.data(start).get("output_params"));
		assertTrue(engine.declaresVariable(start, "docs_url"));
		assertFalse(engine.declaresVariable(start, "docs_url.title")); // 带点的引用不声明
	}

	@Test void toolIdentityUsesServerOrPluginPlusToolName() {
		Map<String, Object> mcp = Graphs.node("MCP_a1b2", "MCP",
				"{\"node_param\":{\"server_code\":\"2133383258358964226\",\"tool_name\":\"bing_search\"}}");
		assertTrue(engine.toolIdentityProblems(mcp, Set.of("mcp:2133383258358964226/bing_search")).isEmpty());
		assertEquals(List.of("Tool mcp:2133383258358964226/bing_search is not installed for this tenant"),
				engine.toolIdentityProblems(mcp, Set.of()));
		assertEquals(List.of("Tool node 'MCP_a1b2' missing provider / tool name"),
				engine.toolIdentityProblems(Graphs.node("MCP_a1b2", "MCP", "{\"node_param\":{}}"), Set.of()));
		assertTrue(engine.toolIdentityProblems(Graphs.node("LLM_a1b2", "LLM", "{}"), Set.of()).isEmpty());
	}

	@Test void shapeProblemsAreRealNow() {
		// 任务 7 补全之后：{@code input_params} 不是形状表里的字段（那是规则类的事），所以这里仍然没有形状问题；
		// 真正的形状问题（对象数组里出现非对象元素）由 StructureValidatorTest 的 Admin 组钉住。
		Map<String, Object> graph = Graphs.graph(List.of(), List.of());
		assertTrue(engine.extraStructuralChecks(graph, null).isEmpty());
		assertTrue(engine.shapeProblems(
				Json.readMap("{\"id\":\"LLM_x\",\"data\":{\"type\":\"LLM\",\"input_params\":[\"abc\"]}}")).isEmpty());
	}

	/** 控制者补充 A 的钉子：失败臂键是引擎事实，admin 的答案是计划 3 键方案里的 {@code FAIL_KEY}。 */
	@Test void failBranchHandleIsTheAdminFailKey() {
		assertEquals("fail", engine.failBranchHandle());
	}
}
