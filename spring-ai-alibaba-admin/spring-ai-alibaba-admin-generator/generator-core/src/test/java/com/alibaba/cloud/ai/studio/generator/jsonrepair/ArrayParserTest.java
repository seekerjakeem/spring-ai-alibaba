package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class ArrayParserTest {

	private static Object repair(String s) {
		return JsonRepair.loads(s, true);
	}

	@Test
	void arraysOfNumbersCloseThemselves() {
		assertEquals(List.of(Integer.valueOf(1), Integer.valueOf(2), Integer.valueOf(3)), repair("[1, 2, 3"));
		assertEquals(List.of(Integer.valueOf(1), Integer.valueOf(2), Integer.valueOf(3)), repair("[1, 2, 3,]"));
		assertEquals(List.of(Integer.valueOf(1), Integer.valueOf(2)), repair("[1 2]"));
		assertEquals(new ArrayList<>(), repair("[]"));
		assertEquals(new ArrayList<>(), repair("[ ]"));
		assertEquals(new ArrayList<>(), repair("[,]"));
	}

	@Test
	void strayItemsAreSkipped() {
		assertEquals(List.of(Integer.valueOf(1), Integer.valueOf(3)), repair("[1, , 3]"));
	}

	@Test
	void boxingMatchesTheFastPath() {
		List<?> list = (List<?>) repair("[1, 2147483648, 1.5]");
		assertEquals(Integer.valueOf(1), list.get(0));
		assertEquals(Long.valueOf(2147483648L), list.get(1));
		assertEquals(Double.valueOf(1.5), list.get(2));
	}

	@Test
	void nonBmpCharactersAreSkippedAsOneCodePoint() {
		assertEquals(List.of(Integer.valueOf(123)), repair("[123𝟏]"));
		assertEquals(List.of(Integer.valueOf(123)), repair("[123😀]"));
		assertEquals(new ArrayList<>(), repair("[𝟏]"));
		assertEquals(new ArrayList<>(), repair("[😀]"));
		assertEquals(new ArrayList<>(), repair("[😀"));
	}

}
