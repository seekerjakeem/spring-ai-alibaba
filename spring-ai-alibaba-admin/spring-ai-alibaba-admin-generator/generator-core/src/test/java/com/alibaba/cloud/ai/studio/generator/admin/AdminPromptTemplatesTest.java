package com.alibaba.cloud.ai.studio.generator.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * {@link AdminPromptTemplates}：admin 版 planner / node-builder 提示词。
 *
 * <p>
 * 五条钉子（计划 4b·任务 3 Step 1 逐字）：planner 提示词覆盖 18 个可选类型与完整输出 schema；Dify 词表
 * （带引号的小写类型码、{@code {{#}} 占位、{@code advanced-chat} / {@code sys_query} /
 * {@code value_selector}）一个都不漏进 admin 提示词，同时引用写法必须是 admin 的 {@code ${…}}；
 * planner 规则写全硬契约（恰好一个入口/出口、不产出容器标记、已安装工具优先、default 分支、3–6 节点）；
 * builder 提示词只含目标类型且短；各段的事实（目录段、模型段、知识库段、模式段）按 admin 形状给出。
 */
class AdminPromptTemplatesTest {

	private final AdminPromptTemplates templates = new AdminPromptTemplates();

	@Test
	void plannerSystemPromptCoversEverySelectableTypeAndTheOutputSchema() {
		String s = templates.plannerSystemPrompt();
		for (String type : AdminNodeTypes.plannerVocabulary()) {
			assertTrue(s.contains("\"" + type + "\""), type);
		}
		for (String key : List.of("\"title\"", "\"description\"", "\"app_name\"", "\"icon\"", "\"start_inputs\"",
				"\"nodes\"", "\"edges\"", "\"node_outputs\"", "\"node_output_contracts\"", "\"label\"", "\"node_type\"",
				"\"purpose\"", "\"source_handle\"", "\"conversation_variables\"")) {
			assertTrue(s.contains(key), key);
		}
		assertTrue(s.contains("conversation"));
	}

	@Test
	void noDifyVocabularyLeaksIntoTheAdminPrompts() {
		String all = templates.plannerSystemPrompt() + templates.modeSection() + String.join("\n",
				AdminNodeTypes.plannerVocabulary().stream().map(templates::nodeBuilderSystemPrompt).toList());
		assertFalse(all.contains("{{#"), "placeholder syntax");
		for (String dify : List.of("\"llm\"", "\"if-else\"", "\"knowledge-retrieval\"", "\"http-request\"",
				"\"iteration\"", "\"question-classifier\"", "\"template-transform\"", "\"variable-aggregator\"",
				"\"code\"", "\"answer\"", "advanced-chat", "sys_query", "value_selector")) {
			assertFalse(all.contains(dify), dify);
		}
		assertTrue(all.contains("${"));
	}

	@Test
	void plannerRulesStateTheHardContracts() {
		String s = templates.plannerSystemPrompt();
		assertTrue(s.contains("exactly one"));
		assertTrue(s.contains("IteratorStart") || s.contains("marker"));
		assertTrue(s.contains("MCP") && s.contains("Plugin"));
		assertTrue(s.contains("default"));
		assertTrue(s.contains("3") && s.contains("6"));
	}

	@Test
	void nodeBuilderPromptsAreSmallAndScoped() {
		String llm = templates.nodeBuilderSystemPrompt("LLM");
		assertTrue(llm.contains("{\"config\""));
		assertFalse(llm.contains("- Judge:"));
		assertTrue(templates.nodeBuilderSystemPrompt("Judge").contains("- Judge:"));
		assertEquals("- LLM: emit the minimum valid config fields.", templates.nodeBuilderSystemPrompt("AppCustom"));
		for (String type : AdminNodeTypes.plannerVocabulary()) {
			assertTrue(templates.nodeBuilderSystemPrompt(type).length() < 6000, type);
		}
	}

	@Test
	void sectionsComeFromTheAdminFacts() {
		assertEquals("", templates.plannerToolCatalogueSection(""));
		assertTrue(templates.plannerToolCatalogueSection("- a/b").contains("- a/b"));
		assertFalse(templates.modelSection("9ec8c04a", "GLM-5.3-Flash", "chat").isEmpty());
		assertEquals("", templates.knowledgeBasesSection(List.of()));
		String kb = templates.knowledgeBasesSection(
				List.of(Map.of("kb_id", "2133384050470051841", "name", "Regulations", "description", "公司规章制度")));
		assertTrue(kb.contains("2133384050470051841") && kb.contains("Regulations"));
		assertTrue(templates.modeSection().contains("sys.query"));
	}

}
