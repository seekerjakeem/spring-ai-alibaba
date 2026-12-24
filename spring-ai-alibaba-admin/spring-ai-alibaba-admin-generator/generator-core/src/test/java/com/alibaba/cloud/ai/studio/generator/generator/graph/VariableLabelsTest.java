package com.alibaba.cloud.ai.studio.generator.generator.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * {@link VariableLabels}：Dify {@code _label_from_variable}（runner.py:3709-3714）的移植。期望值是把那个函数的源码
 * 原样取出来、用 CPython 3.15.2 逐个输入实跑得到的。
 */
class VariableLabelsTest {

	@Test
	void labelsMatchTheDifyFunction() {
		assertEquals("", VariableLabels.fromVariable(""));
		assertEquals("Docs Url", VariableLabels.fromVariable("docs_url"));
		assertEquals("City", VariableLabels.fromVariable("city"));
		assertEquals("Dest", VariableLabels.fromVariable("dest"));
		assertEquals("My Var Name", VariableLabels.fromVariable("my_var_name"));
		assertEquals("Docs U R L", VariableLabels.fromVariable("docsURL"));
		assertEquals("A", VariableLabels.fromVariable("a"));
		assertEquals("X", VariableLabels.fromVariable("_x"));
		assertEquals("", VariableLabels.fromVariable("__"));
	}

}
