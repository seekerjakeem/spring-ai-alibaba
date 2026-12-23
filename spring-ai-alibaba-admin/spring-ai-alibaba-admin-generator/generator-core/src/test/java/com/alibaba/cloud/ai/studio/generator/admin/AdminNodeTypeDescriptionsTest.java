package com.alibaba.cloud.ai.studio.generator.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

/**
 * {@link AdminNodeTypeDescriptions}：Planner 提示词"Available node types"清单的 admin 版。
 *
 * <p>
 * 清单必须按 {@link AdminNodeTypes#plannerVocabulary()} 的顺序覆盖 18 个类型，每行的排版与 Dify
 * {@code planner_prompts.py} 一致——类型码用双引号，破折号（em dash，U+2014）落在第 24 列（0 起）。本用例
 * 就是那条"列号"契约的守卫：逐个类型断言 {@code line.indexOf("—") == 24}，任何"少补一个空格"或
 * "换用连字符"的改动都会被它拦下。
 *
 * <p>
 * 期望值取自计划 3·任务 10 的 Step 1（原文逐字）：清单顺序、以及 Judge / Classifier / Iterator 三行各自点出的
 * 用途关键词；另加两条本类专属的排版与未知类型用例，都是对 §3 那句"与 Dify 一致""未知类型抛异常"的直接固定。
 */
class AdminNodeTypeDescriptionsTest {

	/** 破折号本身；Dify 每条说明都用它，列号是 24（0 起）。 */
	private static final String EM_DASH = "—";

	@Test
	void plannerTypeListCoversTheWholeVocabularyInOrder() {
		String list = AdminNodeTypeDescriptions.plannerTypeList();
		assertEquals(AdminNodeTypes.plannerVocabulary(),
				Arrays.stream(list.split("\n")).map(l -> l.replaceFirst("^- \"([A-Za-z]+)\".*$", "$1")).toList());
		assertTrue(AdminNodeTypeDescriptions.plannerLine("Judge").contains("condition")); // 说明里点出用途
		assertTrue(AdminNodeTypeDescriptions.plannerLine("Classifier").contains("intent"));
		assertTrue(AdminNodeTypeDescriptions.plannerLine("Iterator").contains("item"));
	}

	/** 每个类型的破折号都必须落在第 24 列，且前缀是 {@code - "Type"}。 */
	@Test
	void plannerLineAlignsTheDashToDifyColumn() {
		for (String nodeType : AdminNodeTypes.plannerVocabulary()) {
			String line = AdminNodeTypeDescriptions.plannerLine(nodeType);
			assertEquals(24, line.indexOf(EM_DASH), nodeType + ": " + line);
			assertTrue(line.startsWith("- \"" + nodeType + "\""), nodeType);
		}
	}

	/** 未知类型（含生成器拥有的标记类型）没有说明行。 */
	@Test
	void unknownTypesAreRejected() {
		assertThrows(IllegalArgumentException.class, () -> AdminNodeTypeDescriptions.plannerLine("AppCustom"));
		assertThrows(IllegalArgumentException.class, () -> AdminNodeTypeDescriptions.plannerLine("IteratorStart"));
	}

}
