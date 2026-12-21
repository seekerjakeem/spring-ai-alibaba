package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * {@link ObjectComparer}：结构比较（只比类型与形状）与"严格为空"判断的测试。
 */
class ObjectComparerTest {

	@Test
	void sameObjectMeansSameTypeShapeNotSameValues() {
		assertTrue(ObjectComparer.isSameObject(Map.of("a", 1), Map.of("a", 2)));
		assertFalse(ObjectComparer.isSameObject(Map.of("a", 1), Map.of("b", 1)));
		assertFalse(ObjectComparer.isSameObject(Map.of("a", 1), Map.of("a", 1, "b", 2)));
		assertFalse(ObjectComparer.isSameObject(List.of(1), List.of(1, 2)));
		assertFalse(ObjectComparer.isSameObject(List.of(1), List.of("1")));
		assertTrue(ObjectComparer.isSameObject(1, 2));
		assertFalse(ObjectComparer.isSameObject(1, 1.0));
		assertFalse(ObjectComparer.isSameObject(Boolean.TRUE, 1));
		assertTrue(ObjectComparer.isSameObject(null, null));
		assertFalse(ObjectComparer.isSameObject(null, ""));
	}

	@Test
	void strictlyEmptyCoversStringListDictOnly() {
		assertTrue(ObjectComparer.isStrictlyEmpty(""));
		assertTrue(ObjectComparer.isStrictlyEmpty(new ArrayList<>()));
		assertTrue(ObjectComparer.isStrictlyEmpty(new LinkedHashMap<>()));
		assertFalse(ObjectComparer.isStrictlyEmpty(null));
		assertFalse(ObjectComparer.isStrictlyEmpty(Integer.valueOf(0)));
		assertFalse(ObjectComparer.isStrictlyEmpty(Boolean.FALSE));
	}

}
