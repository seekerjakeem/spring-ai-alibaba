package com.alibaba.cloud.ai.studio.generator.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * {@link AdminBranchHandles}：分支节点声明了哪些分支键、Planner 会用什么名字称呼它们、以及键如何限定成 admin
 * 的 handle。期望值取自计划 3·任务 5；别名集合与名称规范化规则逐字取自 Dify 的
 * {@code api/services/workflow_generation/graph_normalizers.py}，真实样例经 {@link AdminSnapshots} 读取。
 */
class AdminBranchHandlesTest {

	@Test
	void judgeAndClassifierDeclareTheirBranchesPlusDefault() {
		assertEquals(List.of("qZWF", "default"), AdminBranchHandles.declaredKeys(node(10018L, "Judge_zMrH")));
		assertEquals(List.of("HDEY", "IYQ3", "default"),
				AdminBranchHandles.declaredKeys(node(10024L, "Classifier_wDI3")));
		assertTrue(AdminBranchHandles.declaredKeys(node(10020L, "LLM_9V8G")).isEmpty());
	}

	@Test
	void aliasesFollowTheUpstreamSets() {
		Map<String, String> judge = AdminBranchHandles.nameAliases(node(10018L, "Judge_zMrH"),
				List.of("qZWF", "default"));
		assertEquals("default", judge.get("else"));
		assertEquals("default", judge.get("otherwise"));
		assertEquals("qZWF", judge.get("if"));
		assertEquals("qZWF", judge.get("then"));
		assertEquals("HDEY", AdminBranchHandles
			.nameAliases(node(10024L, "Classifier_wDI3"), List.of("HDEY", "IYQ3", "default"))
			.get("售前服务"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void failBranchAddsItsArm() {
		Map<String, Object> script = node(10005L, "Script_Ylz6");
		assertTrue(AdminBranchHandles.declaredKeys(script).isEmpty());
		data(script).put("node_param", Map.of("try_catch_config", Map.of("strategy", "failBranch")));
		assertEquals(List.of("source", "fail"), AdminBranchHandles.declaredKeys(script));
		assertTrue(AdminBranchHandles.isPlainFailBranch(script));
		Map<String, String> aliases = AdminBranchHandles.nameAliases(script, List.of("source", "fail"));
		assertEquals("source", aliases.get("success"));
		assertEquals("fail", aliases.get("error"));
		// 键是**规范化之后**的名字：Dify 的 _canon_name 去掉下划线，on_error -> onerror
		assertEquals("fail", aliases.get("onerror"));
		// 不在上游的失败分支别名集里（那是 human-input 的 __timeout 别名）
		assertNull(aliases.get("timeout"));
		Map<String, Object> judge = node(10018L, "Judge_zMrH");
		data(judge).put("node_param", Map.of("branches",
				((Map<String, Object>) data(judge).get("node_param")).get("branches"), "try_catch_config",
				Map.of("strategy", "failBranch")));
		assertEquals(List.of("qZWF", "default", "fail"), AdminBranchHandles.declaredKeys(judge));
		assertFalse(AdminBranchHandles.isPlainFailBranch(judge));
	}

	@Test
	void qualifyingBuildsAdminHandles() {
		assertEquals("LLM_9V8G", AdminBranchHandles.qualify("LLM_9V8G", "source"));
		assertEquals("LLM_9V8G", AdminBranchHandles.qualify("LLM_9V8G", ""));
		assertEquals("Judge_zMrH_default", AdminBranchHandles.qualify("Judge_zMrH", "default"));
		assertEquals("Judge_zMrH_qZWF", AdminBranchHandles.qualify("Judge_zMrH", "qZWF"));
		assertEquals("Script_Ylz6_fail", AdminBranchHandles.qualify("Script_Ylz6", "fail"));
	}

	@Test
	void plannerKeysMayCarryTheNodeIdPrefix() {
		assertEquals("true", AdminBranchHandles.normalizePlannerKey("node4_true", "node4"));
		assertEquals("true", AdminBranchHandles.normalizePlannerKey("true", "node4"));
	}

	private static Map<String, Object> node(long versionId, String nodeId) {
		return AdminSnapshots.node(versionId, nodeId);
	}

	/** 节点的 {@code data} 子树；测试就地改它（{@link AdminSnapshots} 每次调用都重新解析，拿到的不是共享缓存）。 */
	@SuppressWarnings("unchecked")
	private static Map<String, Object> data(Map<String, Object> node) {
		return (Map<String, Object>) node.get("data");
	}

	/** 没有 data / 没有 data.type 的节点同样按"未知类型"处理：声明键为空，不抛 NPE。 */
	@Test
	void nodesWithoutDataTypeDeclareNoKeysInsteadOfThrowing() {
		assertTrue(AdminBranchHandles.declaredKeys(Map.of("id", "x")).isEmpty());
		assertTrue(AdminBranchHandles.declaredKeys(Map.of("id", "x", "data", Map.of())).isEmpty());
		assertFalse(AdminBranchHandles.isPlainFailBranch(Map.of("id", "x")));
	}

	/** 歧义名字必须丢弃：同一个规范化名字能指向多个不同的声明键时，一个都不给（Dify 的 fail-closed 行为）。 */
	@Test
void ambiguousAliasNamesAreDroppedNotGuessed() {
		// 分类器某个条件的 subject 恰好是 "fail"，同时该节点又配了 failBranch：
		// 于是 "fail" 这个名字同时指向条件 id "X" 与失败分支键 "fail"，两个目标不同 → 必须丢弃。
		Map<String, Object> clf = node(10024L, "Classifier_wDI3");
		data(clf).put("node_param", new java.util.LinkedHashMap<>(Map.of(
				"conditions", List.of(new java.util.LinkedHashMap<>(Map.of("id", "X", "subject", "fail"))),
				"try_catch_config", new java.util.LinkedHashMap<>(Map.of("strategy", "failBranch")))));
		// 声明的键用 declaredKeys 算出来，不手写：这样"真实流水线里这两个键确实同时存在"也被钉住
		List<String> declared = AdminBranchHandles.declaredKeys(clf);
		assertEquals(List.of("X", "fail"), declared);
		Map<String, String> aliases = AdminBranchHandles.nameAliases(clf, declared);
		assertNull(aliases.get("fail"), "fail 同时指向条件 id 与失败分支键，必须丢弃");
	}

	/** 分类器的两个条件名规范化后相同 → 该名字的所有别名都要丢弃。 */
	@Test
	void collidingClassifierSubjectsAreDropped() {
		Map<String, Object> clf = node(10024L, "Classifier_wDI3");
		data(clf).put("node_param", new java.util.LinkedHashMap<>(Map.of("conditions", List.of(
				new java.util.LinkedHashMap<>(Map.of("id", "A", "subject", "Support")),
				new java.util.LinkedHashMap<>(Map.of("id", "B", "subject", "support"))))));
		assertTrue(AdminBranchHandles.nameAliases(clf, List.of("A", "B")).isEmpty());
	}
}
