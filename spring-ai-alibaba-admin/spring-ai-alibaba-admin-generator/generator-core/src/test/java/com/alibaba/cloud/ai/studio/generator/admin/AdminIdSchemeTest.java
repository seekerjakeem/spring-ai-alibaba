package com.alibaba.cloud.ai.studio.generator.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * {@link AdminIdScheme}：Planner 的裸 id 转成「类型前缀 + 4 位小写后缀」，已合法的手绘 id 原样保留，
 * 后缀撞车时按 {@code oldId#n} 重哈希。期望值取自计划 3·任务 2，逐条用 Python 的 {@code zlib.crc32} 复核过。
 */
class AdminIdSchemeTest {

	@Test
	void plannerIdsBecomeTypePrefixedLowercaseIds() {
		assertEquals("Start_115t", AdminIdScheme.sanitize("node1", "Start", new HashSet<>()));
		assertEquals("LLM_080o", AdminIdScheme.sanitize("node2", "LLM", new HashSet<>()));
		assertEquals("Retrieval_0txk", AdminIdScheme.sanitize("node3", "Retrieval", new HashSet<>()));
		assertEquals("Judge_1w4g", AdminIdScheme.sanitize("node4", "Judge", new HashSet<>()));
		assertEquals("Iterator_107n", AdminIdScheme.sanitize("node5", "Iterator", new HashSet<>()));
		assertEquals("End_07n5", AdminIdScheme.sanitize("node6", "End", new HashSet<>()));
		assertEquals("Script_1kvj", AdminIdScheme.sanitize("n-1", "Script", new HashSet<>()));
		assertEquals("MCP_1qa3", AdminIdScheme.sanitize("节点", "MCP", new HashSet<>()));
	}

	@Test
	void alreadyValidIdsAreKept() {
		assertEquals("LLM_9V8G", AdminIdScheme.sanitize("LLM_9V8G", "LLM", new HashSet<>()));
		assertEquals("Start_Rzdf", AdminIdScheme.sanitize("Start_Rzdf", "Start", new HashSet<>()));
	}

	@Test
	void idMustMatchItsOwnTypePrefix() {
		assertTrue(AdminIdScheme.isValid("End_OJNP", "End"));
		assertFalse(AdminIdScheme.isValid("End_OJNP", "LLM"));
		assertFalse(AdminIdScheme.isValid("LLM_9V8", "LLM"));
		assertFalse(AdminIdScheme.isValid("LLM_9V8GG", "LLM"));
		assertFalse(AdminIdScheme.isValid("LLM_9V8_", "LLM"));
		assertFalse(AdminIdScheme.isValid("node1", "LLM"));
		assertFalse(AdminIdScheme.isValid("", "LLM"));
	}

	@Test
	void wrongTypePrefixIsRenamed() {
		assertEquals("Judge_0o9x", AdminIdScheme.sanitize("LLM_ab12", "Judge", new HashSet<>())); // = "Judge_" + suffixFor("LLM_ab12")
	}

	@Test
	void collisionIsResolvedByRehashing() {
		Set<String> used = new HashSet<>();
		String a = AdminIdScheme.sanitize("node2", "LLM", used);
		String b = AdminIdScheme.sanitize("node17", "LLM", used);
		assertEquals("LLM_080o", a);
		assertEquals("LLM_16oc", b);
		assertEquals(Set.of("LLM_080o", "LLM_16oc"), used);
	}

	@Test
	void takenValidIdIsNeverReused() {
		Set<String> used = new HashSet<>(Set.of("LLM_080o"));
		assertEquals("LLM_06jl", AdminIdScheme.sanitize("node2", "LLM", used)); // node2#1 重哈希
	}

}
