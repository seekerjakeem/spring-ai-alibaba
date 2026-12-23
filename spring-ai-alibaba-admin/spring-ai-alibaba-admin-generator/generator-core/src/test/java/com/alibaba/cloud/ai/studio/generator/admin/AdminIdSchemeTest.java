package com.alibaba.cloud.ai.studio.generator.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

	/** 合法但已被占用的 id 同样要重哈希——这条路径与"非法裸 id"走的是不同分支。 */
	@Test
	void takenValidIdIsRehashedToo() {
		Set<String> used = new HashSet<>(Set.of("LLM_9V8G"));
		assertEquals("LLM_12kw", AdminIdScheme.sanitize("LLM_9V8G", "LLM", used));   // 第一个候选是 suffixFor(oldId) 本身，撞了才退到 oldId#1
		assertEquals(Set.of("LLM_9V8G", "LLM_12kw"), used, "原 id 与新 id 都要在 used 里");
	}

	/** 原样保留的分支也要把 id 写进 used（否则同一份图里会复用同一个 id）。 */
	@Test
	void passthroughAlsoRecordsTheIdAsUsed() {
		Set<String> used = new HashSet<>();
		assertEquals("Start_Rzdf", AdminIdScheme.sanitize("Start_Rzdf", "Start", used));
		assertEquals(Set.of("Start_Rzdf"), used);
	}

	/** used 为 null 时按空集合处理，且不抛出、不修改任何调用方可见的状态。 */
	@Test
	void nullUsedIsTreatedAsEmpty() {
		assertEquals("LLM_080o", AdminIdScheme.sanitize("node2", "LLM", null));
	}

	/** 直接调用 suffixFor（公开 API），并检查 n=2 的重哈希（只用 n=1 的用例盖不到）。 */
	@Test
	void suffixForIsPublicAndRehashGoesBeyondN1() {
		assertEquals("080o", AdminIdScheme.suffixFor("node2"));
		assertEquals("16oc", AdminIdScheme.suffixFor("node17#1"));
		assertEquals("0110", AdminIdScheme.suffixFor("LLM_9V8G#1"));   // 第一位候选 12kw 也被占用后，才轮到 oldId#1 这一位
		Set<String> used = new HashSet<>(Set.of("LLM_080o", "LLM_16oc"));
		assertEquals("LLM_007s", AdminIdScheme.sanitize("node17", "LLM", used));      // 候选 080o 与 16oc 都被占 -> node17#2
	}

	/** null 入参必须抛，而不是返回一个悄悄错误的结果。 */
	@Test
	void nullArgumentsAreRejected() {
		assertThrows(NullPointerException.class, () -> AdminIdScheme.suffixFor(null));
		assertThrows(NullPointerException.class, () -> AdminIdScheme.sanitize(null, "LLM", new HashSet<>()));
		assertThrows(NullPointerException.class, () -> AdminIdScheme.sanitize("node2", null, new HashSet<>()));
	}
}
