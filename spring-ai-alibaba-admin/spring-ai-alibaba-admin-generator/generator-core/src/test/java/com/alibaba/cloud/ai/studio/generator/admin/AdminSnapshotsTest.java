package com.alibaba.cloud.ai.studio.generator.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * {@link AdminSnapshots}：13 份完整样例都要能转成流水线内部形状，容器的子节点平铺且带 {@code parentId}，
 * 边保留 admin 的 handle。
 */
class AdminSnapshotsTest {

	@Test
	void completeSnapshotsLoadIntoThePipelineShape() {
		for (long id : AdminSnapshots.COMPLETE) {
			Map<String, Object> g = AdminSnapshots.load(id);
			List<Map<String, Object>> nodes = AdminSnapshots.nodes(g);
			assertFalse(nodes.isEmpty(), "snapshot " + id);
			for (Map<String, Object> n : nodes) {
				assertNotNull(n.get("id"), "snapshot " + id);
				assertEquals("custom", n.get("type"));
				assertNotNull(n.get("position"), "snapshot " + id);
				@SuppressWarnings("unchecked")
				Map<String, Object> data = (Map<String, Object>) n.get("data");
				assertTrue(AdminNodeTypes.fromCode((String) data.get("type")).isPresent(),
						"snapshot " + id + " node " + n.get("id"));
				assertTrue(data.containsKey("input_params") && data.containsKey("output_params")
						&& data.containsKey("node_param"), "snapshot " + id);
				assertFalse(((Map<?, ?>) data.get("node_param")).containsKey("block"),
						"snapshot " + id + " node " + n.get("id"));
			}
		}
	}

	@Test
	void containerChildrenAreFlattenedWithParentId() {
		Map<String, Object> g = AdminSnapshots.load(10021L);
		Map<String, Object> iterator = AdminSnapshots.node(g, "Iterator_NTHb");
		Map<String, Object> child = AdminSnapshots.node(g, "VariableHandle_crKi");
		assertEquals("Iterator_NTHb", child.get("parentId"));
		assertNull(iterator.get("parentId"));
		// 平铺后共 6 个节点 = 顶层 3 个（Start_oPKe、End_Ud3D、Iterator_NTHb）
		// + 容器 Iterator_NTHb 的 block.nodes 3 个（IteratorStart_wR9g、IteratorEnd_mk0g、VariableHandle_crKi）
		assertEquals(6, AdminSnapshots.nodes(g).size());
		// 4 条边 = 顶层 2 条（Start→Iterator、Iterator→End）+ 容器内 2 条（IteratorStart→VariableHandle、VariableHandle→IteratorEnd）
		assertEquals(4, AdminSnapshots.edges(g).size());
	}

	@Test
	void edgesKeepAdminHandles() {
		Map<String, Object> g = AdminSnapshots.load(10018L);
		assertEquals(List.of("Start_Nt8l|Start_Nt8l|Judge_zMrH", "Judge_zMrH|Judge_zMrH_default|VariableAssign_9JK8",
				"Judge_zMrH|Judge_zMrH_qZWF|VariableAssign_jpmH", "VariableAssign_jpmH|VariableAssign_jpmH|End_OF58",
				"VariableAssign_9JK8|VariableAssign_9JK8|End_OF58"),
				AdminSnapshots.edges(g).stream()
						.map(e -> e.get("source") + "|" + e.get("sourceHandle") + "|" + e.get("target"))
						.toList());
	}

}
