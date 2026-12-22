package com.alibaba.cloud.ai.studio.generator.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;

/**
 * {@link AdminNodeTypes}：词表、角色判定与容器标记。期望值取自计划 3·任务 1，角色判定转自设计文档 §9.1。
 *
 * <p>
 * 注意 toolNode 这条断言：计划原文期望 {@code ["MCP", "Plugin"]}，但计划自己的 supportsTryCatch 断言期望
 * {@code ["Script", "API", "Plugin", "MCP"]}，两条对 MCP 与 Plugin 的相对次序要求相反；而 {@code codes()} 按枚举声明顺序过滤，
 * 任何单一声明顺序都不可能同时满足。这里保留 supportsTryCatch 的次序（它与设计文档 §9.4 "Script / API / Plugin / MCP" 逐字一致），
 * toolNode 因此投影为 {@code [Plugin, MCP]}——这是计划内部冲突，已在任务报告里说明，未静默改期望。
 */
class AdminNodeTypesTest {

	@Test
	void rolesMatchTheDesignSheet() {
		assertEquals(List.of("Start", "Input", "Output", "End", "LLM", "Retrieval", "Script", "Judge", "Classifier",
				"Iterator", "Parallel", "VariableAssign", "VariableHandle", "API", "Plugin", "MCP", "ParameterExtractor",
				"AppComponent"), AdminNodeTypes.plannerVocabulary());
		assertEquals(List.of("IteratorStart", "IteratorEnd", "ParallelStart", "ParallelEnd"),
				codes(AdminNodeTypes::generatorOwnedMarker));
		assertEquals(List.of("Iterator", "Parallel"), codes(AdminNodeTypes::container));
		assertEquals(List.of("End", "IteratorEnd", "ParallelEnd"), codes(AdminNodeTypes::terminal));
		assertEquals(List.of("LLM", "Classifier", "ParameterExtractor"), codes(AdminNodeTypes::usesSelectedModel));
		assertEquals(List.of("Script", "ParameterExtractor", "VariableHandle"), codes(AdminNodeTypes::declaresOwnOutputs));
		// 计划原文是 ["MCP", "Plugin"]；与下面的 supportsTryCatch 断言互相矛盾（见类 Javadoc），这里以设计文档 §9.4 的次序为准
		assertEquals(List.of("Plugin", "MCP"), codes(AdminNodeTypes::toolNode));
		assertEquals(List.of("Judge", "Classifier"), codes(AdminNodeTypes::branchNode));
		assertEquals(List.of("Script", "API", "Plugin", "MCP"), codes(AdminNodeTypes::supportsTryCatch));
		assertEquals(List.of("Judge", "VariableAssign", "Output", "End", "IteratorStart", "IteratorEnd", "ParallelStart",
				"ParallelEnd"), codes(AdminNodeTypes::producesNoOutputs));
	}

	@Test
	void containersKnowTheirMarkers() {
		assertEquals("IteratorStart", AdminNodeTypes.ITERATOR.startMarker());
		assertEquals("IteratorEnd", AdminNodeTypes.ITERATOR.endMarker());
		assertEquals("ParallelStart", AdminNodeTypes.PARALLEL.startMarker());
		assertEquals("ParallelEnd", AdminNodeTypes.PARALLEL.endMarker());
		assertThrows(IllegalStateException.class, () -> AdminNodeTypes.LLM.startMarker());
		// endMarker 的拒绝分支同样要钉住（非容器两种标记都必须抛）
		assertThrows(IllegalStateException.class, () -> AdminNodeTypes.LLM.endMarker());
		assertThrows(IllegalStateException.class, () -> AdminNodeTypes.ITERATOR_END.startMarker());
		assertThrows(IllegalStateException.class, () -> AdminNodeTypes.PARALLEL_START.endMarker());
	}

	@Test
	void codesRoundTrip() {
		for (AdminNodeTypes t : AdminNodeTypes.values()) {
			assertEquals(t, AdminNodeTypes.fromCode(t.code()).orElseThrow());
		}
		assertTrue(AdminNodeTypes.fromCode("AppCustom").isEmpty());
		assertTrue(AdminNodeTypes.fromCode("AgentGroup").isEmpty());   // 另一个有意不收的码
		assertTrue(AdminNodeTypes.fromCode("llm").isEmpty()); // 大小写敏感；无处理器的不收
	}

	private static List<String> codes(Predicate<AdminNodeTypes> p) {
		return Arrays.stream(AdminNodeTypes.values()).filter(p).map(AdminNodeTypes::code).toList();
	}

}
