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

	// 按编号选择：各任务用"原版实际走到了哪些解析器"来确定自己的黄金子集，把编号列出来，比用正则表达式按字符形状圈定可靠
	@Test
	void selectingByIdsReturnsExactlyThoseCasesInIdOrder() {
		List<GoldenCases.GoldenCase> all = GoldenCases.load(null);
		// 前提：这三个编号在语料里
		assertTrue(all.stream().anyMatch(c -> c.i() == 58));
		assertTrue(all.stream().anyMatch(c -> c.i() == 1075));
		assertTrue(all.stream().anyMatch(c -> c.i() == 94));

		List<Integer> picked = GoldenCases.loadByIds(new int[] { 1075, 58, 94 }).stream().map(GoldenCases.GoldenCase::i).toList();
		// 选中的恰好是这些编号，并按编号升序（与传入顺序无关）
		assertEquals(List.of(58, 94, 1075), picked);
		// 选中的用例内容与整份语料里同一编号的用例一致
		GoldenCases.GoldenCase fromAll = all.stream().filter(c -> c.i() == 58).findFirst().orElseThrow();
		GoldenCases.GoldenCase pickedCase = GoldenCases.loadByIds(new int[] { 58 }).get(0);
		assertEquals(fromAll.input(), pickedCase.input());
		assertEquals(fromAll.output(), pickedCase.output());
		// 语料里不存在的编号被忽略，不报错也不凭空造出用例
		assertTrue(GoldenCases.loadByIds(new int[] { 999999 }).isEmpty());
		assertTrue(GoldenCases.loadByIds(new int[0]).isEmpty());
	}

}
