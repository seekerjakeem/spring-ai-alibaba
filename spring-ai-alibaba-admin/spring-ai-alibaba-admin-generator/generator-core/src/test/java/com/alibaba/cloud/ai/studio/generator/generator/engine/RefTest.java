package com.alibaba.cloud.ai.studio.generator.generator.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

/**
 * {@link WorkflowEngine.Ref} 的顺序：先 {@code nodeId}、再 {@code variable}，都是 {@link String#compareTo}——引用列表与错误
 * 列表的确定性都靠它（对应 Dify 对 {@code (node_id, var)} 元组的 {@code sorted}，runner.py:2325-2343）。
 */
class RefTest {

	@Test
	void refsOrderByNodeThenVariable() {
		WorkflowEngine.Ref ba = new WorkflowEngine.Ref("b", "a");
		WorkflowEngine.Ref bb = new WorkflowEngine.Ref("b", "b");
		WorkflowEngine.Ref ca = new WorkflowEngine.Ref("c", "a");
		assertTrue(ba.compareTo(bb) < 0);
		assertTrue(bb.compareTo(ca) < 0);
		assertTrue(ba.compareTo(ca) < 0);
		assertTrue(ca.compareTo(bb) > 0);
		assertTrue(bb.compareTo(ba) > 0);
		// 相等的引用比较为 0
		WorkflowEngine.Ref same = new WorkflowEngine.Ref("b", "a");
		assertEquals(0, ba.compareTo(same));
		assertEquals(0, same.compareTo(ba));
		// 与按值相等一致：放进有序集合后顺序稳定，重复的引用只剩一条
		assertEquals(ba, same);
		assertEquals(ba.hashCode(), same.hashCode());
		assertEquals(List.of(ba, bb, ca), new ArrayList<>(new TreeSet<>(List.of(ca, ba, bb, same))));
	}

}
