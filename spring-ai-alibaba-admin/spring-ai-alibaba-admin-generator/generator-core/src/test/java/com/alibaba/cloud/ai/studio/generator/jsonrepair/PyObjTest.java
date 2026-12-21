package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * {@link PyObj}：Python 真值判断与类型名的测试。
 */
class PyObjTest {

	@Test
	void truthinessMatchesPython() {
		assertFalse(PyObj.truthy(null));
		assertFalse(PyObj.truthy(Boolean.FALSE));
		assertFalse(PyObj.truthy(Integer.valueOf(0)));
		assertFalse(PyObj.truthy(""));
		assertFalse(PyObj.truthy(new LinkedHashMap<>()));
		assertFalse(PyObj.truthy(new ArrayList<>()));
		assertTrue(PyObj.truthy(Boolean.TRUE));
		assertTrue(PyObj.truthy(Integer.valueOf(1)));
		assertTrue(PyObj.truthy(Double.NaN));
		assertTrue(PyObj.truthy("0"));
		assertTrue(PyObj.truthy(Map.of("a", 1)));
		assertTrue(PyObj.truthy(List.of(0)));
	}

	@Test
	void pyTypeMirrorsPythonTypes() {
		assertEquals("none", PyObj.pyType(null));
		assertEquals("bool", PyObj.pyType(Boolean.TRUE));
		assertEquals("int", PyObj.pyType(1L));
		assertEquals("int", PyObj.pyType(new BigInteger("1")));
		assertEquals("float", PyObj.pyType(Double.valueOf(1)));
		assertEquals("str", PyObj.pyType(""));
		assertEquals("dict", PyObj.pyType(Map.of()));
		assertEquals("list", PyObj.pyType(List.of()));
	}

}
