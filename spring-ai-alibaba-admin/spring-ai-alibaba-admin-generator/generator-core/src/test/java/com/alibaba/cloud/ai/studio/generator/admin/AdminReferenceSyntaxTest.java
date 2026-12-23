package com.alibaba.cloud.ai.studio.generator.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * {@link AdminReferenceSyntax}：{@code ${表达式}} 的解析、收割、改写与排序。收割只有"字符串里的 {@code ${…}}"与
 * "{@code value_from=refer} 的裸表达式"两条来源；改写只动"根与变量都完全相等"的引用，且返回新树、不改入参。
 * 期望值取自计划 3·任务 3。
 */
class AdminReferenceSyntaxTest {

	private static Set<AdminReferenceSyntax.Ref> refs(Object value) {
		Set<AdminReferenceSyntax.Ref> out = new LinkedHashSet<>();
		AdminReferenceSyntax.collect(value, out);
		return out;
	}

	private static AdminReferenceSyntax.Ref ref(String n, String v) {
		return new AdminReferenceSyntax.Ref(n, v, false);
	}

	@Test
	void parsesRootVariableAndProjection() {
		assertEquals(Optional.of(ref("Start_Rzdf", "city")), AdminReferenceSyntax.parse("Start_Rzdf.city"));
		assertEquals(Optional.of(new AdminReferenceSyntax.Ref("LLM_9V8G", "output", true)),
				AdminReferenceSyntax.parse("LLM_9V8G.[output]"));
		// 变量 = 根之后的整段
		assertEquals(Optional.of(new AdminReferenceSyntax.Ref("API_DQrL", "content.title", false)),
				AdminReferenceSyntax.parse("API_DQrL.content.title"));
		assertEquals(Optional.empty(), AdminReferenceSyntax.parse("node"));
		assertEquals(Optional.empty(), AdminReferenceSyntax.parse(""));
		assertEquals(Optional.empty(), AdminReferenceSyntax.parse(".x"));
		assertEquals(Optional.empty(), AdminReferenceSyntax.parse("a."));
	}

	@Test
	void collectsPlaceholdersFromEveryString() {
		Map<String, Object> data = Map.of("prompt_content", "我想去 ${Start_x.city} 出玩，${sys.query}", "node_param",
				List.of(Map.of("value", "${conversation.destination}")));
		assertEquals(Set.of(ref("Start_x", "city"), ref("sys", "query"), ref("conversation", "destination")), refs(data));
	}

	@Test
	void collectsBareReferValuesOnly() {
		assertEquals(Set.of(ref("Start_x", "param1")), refs(Map.of("value_from", "refer", "value", "Start_x.param1")));
		// 字面量不是引用
		assertTrue(refs(Map.of("value_from", "input", "value", "Start_x.param1")).isEmpty());
		// 但字符串里的 ${} 一律收割
		assertEquals(Set.of(ref("Start_x", "param1")),
				refs(Map.of("value_from", "input", "value", "${Start_x.param1}")));
	}

	@Test
	void ignoresMalformedExpressions() {
		assertTrue(refs("${}").isEmpty());
		assertTrue(refs("${node}").isEmpty());
		assertTrue(refs("价格是 $100 {x}").isEmpty());
		// 部分匹配照样收
		assertEquals(Set.of(ref("a", "b")), refs("}${a.b}"));
	}

	@Test
	void rewritesOnlyExactMatches() {
		assertEquals("${LLM_x.result}", AdminReferenceSyntax.rewriteVariable("${LLM_x.output}", "LLM_x", "output", "result"));
		assertEquals("${LLM_x.[result]}",
				AdminReferenceSyntax.rewriteVariable("${LLM_x.[output]}", "LLM_x", "output", "result"));
		assertEquals("${LLM_x.output.title}",
				AdminReferenceSyntax.rewriteVariable("${LLM_x.output.title}", "LLM_x", "output", "result"));
		assertEquals("Start_x.city",
				((Map<?, ?>) AdminReferenceSyntax.rewriteVariable(Map.of("value_from", "refer", "value", "Start_x.output"),
						"Start_x", "output", "city")).get("value"));
		assertEquals("${LLM_y.output}", AdminReferenceSyntax.rewriteVariable("${LLM_y.output}", "LLM_x", "output", "result"));
	}

	@Test
	void rewritesTheRootEverywhere() {
		Object out = AdminReferenceSyntax.rewriteId(
				Map.of("prompt_content", "${node2.output} / ${node2.[output]} / ${node3.text}", "node_param",
						Map.of("value_from", "refer", "value", "node2.output")),
				"node2", "LLM_080o");
		assertEquals("${LLM_080o.output} / ${LLM_080o.[output]} / ${node3.text}", ((Map<?, ?>) out).get("prompt_content"));
		assertEquals("LLM_080o.output", ((Map<?, ?>) ((Map<?, ?>) out).get("node_param")).get("value"));
	}

	@Test
	void orderedRefsAreSortedAndUnique() {
		List<Map<String, Object>> nodes = List.of(node("n2", "text ${n1.b} ${n1.a}"),
				node("n1", "${n2.z} ${n1.a} ${sys.query}"));
		assertEquals(List.of(ref("n1", "a"), ref("n1", "b"), ref("n2", "z"), ref("sys", "query")),
				AdminReferenceSyntax.orderedRefs(nodes));
	}

	@Test
	void sysIsAlwaysResolved() {
		assertTrue(AdminReferenceSyntax.alwaysResolved("sys"));
		assertFalse(AdminReferenceSyntax.alwaysResolved("conversation"));
	}

	private static Map<String, Object> node(String id, String text) {
		return Map.of("id", id, "data", Map.of("type", "LLM", "prompt_content", text));
	}

}
