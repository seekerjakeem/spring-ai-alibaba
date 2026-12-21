package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * {@link GoldenCases}：黄金语料的读取与选择。
 */
class GoldenCasesTest {

	// 不带过滤式（filterRegex 为 null）必须选中整份语料：任务 5 翻转闸门后，默认构建就靠这条路径回放全部 2023 条。
	// 闸门关着时 JsonRepairGoldenTest 走不到这条路径，所以在这里直接钉住。不能用 ".*" 代替"不过滤"：
	// 整体匹配语义下 "." 不匹配换行，会漏掉 163 条含换行的输入
	@Test
	void noFilterSelectsTheWholeCorpus() throws Exception {
		int records;
		try (InputStream in = GoldenCases.class.getResourceAsStream("/jsonrepair/golden.json")) {
			records = new ObjectMapper().readTree(in).size();
		}
		assertEquals(records, GoldenCases.load(null).size());
	}

	// 过滤式整体匹配 input，不是查找
	@Test
	void filterMatchesTheWholeInput() {
		List<GoldenCases.GoldenCase> all = GoldenCases.load(null);
		long exactly42 = all.stream().filter(c -> c.input().equals("42")).count();
		long contains42 = all.stream().filter(c -> c.input().contains("42")).count();
		long empty = all.stream().filter(c -> c.input().isEmpty()).count();
		long newLineOnly = all.stream().filter(c -> c.input().equals("\n")).count();
		// 前提：语料里有"包含 42 但不是 42"和"只有一个换行"的输入，否则下面的断言说明不了问题
		assertTrue(contains42 > exactly42);
		assertTrue(newLineOnly > 0);
		// 整体匹配只选中整个输入就是 "42" 的用例；查找会选中所有包含 42 的
		assertEquals(exactly42, GoldenCases.load("42").size());
		// 末尾的换行不能被 ^…$ 甩掉：查找会把 "^$" 匹配到只含一个换行的输入上，整体匹配只选中空输入
		assertEquals(empty, GoldenCases.load("^$").size());
	}

}
