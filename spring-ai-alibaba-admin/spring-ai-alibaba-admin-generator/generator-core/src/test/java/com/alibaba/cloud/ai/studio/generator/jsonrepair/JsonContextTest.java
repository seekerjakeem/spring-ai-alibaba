package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * {@link JsonContext}：上下文栈的 set / reset / clear 的测试，对照 json_context.py。
 */
class JsonContextTest {

	@Test
	void setResetClearMatchPython() {
		JsonContext c = new JsonContext();
		assertTrue(c.empty);
		assertNull(c.current);
		c.set(ContextValues.ARRAY);
		c.set(ContextValues.OBJECT_VALUE);
		assertEquals(List.of(ContextValues.ARRAY, ContextValues.OBJECT_VALUE), c.context);
		assertEquals(ContextValues.OBJECT_VALUE, c.current);
		assertFalse(c.empty);
		c.reset();
		assertEquals(List.of(ContextValues.ARRAY), c.context);
		assertEquals(ContextValues.ARRAY, c.current);
		c.reset();
		assertTrue(c.empty);
		assertNull(c.current);
		c.set(ContextValues.OBJECT_KEY);
		c.clear();
		assertTrue(c.empty);
		assertNull(c.current);
		assertTrue(c.context.isEmpty());
	}

}
