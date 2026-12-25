/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.alibaba.cloud.ai.studio.generator.generator.prompts;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.alibaba.cloud.ai.studio.generator.generator.graph.PyRepr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 上游 {@code test_runner.py:1509 / 1526} 里<b>关于提示词内容</b>的断言移植（fixture 取自同文件的
 * {@code _DECLARED} / {@code _NODE_TYPES} / {@code _planner}），外加格式化函数自己的边界钉子
 * （控制者补充 E：上游 22 条 + 自选钉子）。
 *
 * <p>
 * 两条上游测试的<b>运行时半</b>不移植：result == baseline、提示词集合相等、并行 builder 计数
 * （{@code builder_calls == max_active_builders == 4}）与事件流（{@code ["plan", "result"]}）都需要整个
 * runner 的调度与模型打桩，属于运行时时序/事件面；这里只保提示词装配面的等价断言。
 */
class PromptFormattingTest {

	private static final PromptTemplates TEMPLATES = DifyPromptTemplates.INSTANCE;

	/** test_runner.py:1367 {@code _DECLARED}：node2 是 code 生产者（平铺名单），node3 是 llm 生产者（schema 字段）。 */
	private static final Map<String, List<String>> NODE_OUTPUTS = buildNodeOutputs();

	/** test_runner.py:1368 {@code _NODE_TYPES}。 */
	private static final Map<String, String> NODE_TYPES = buildNodeTypes();

	/** test_runner.py:1370 {@code _planner} 的节点（补上 runner 规范化后的 id）。 */
	private static final List<Map<String, Object>> PLAN_NODES = List.of(
			Map.of("id", "node1", "label", "Start", "node_type", "start", "purpose", "Take the topic."),
			Map.of("id", "node2", "label", "Build Slides", "node_type", "code", "purpose", "Shape the deck JSON."),
			Map.of("id", "node3", "label", "Write Headline", "node_type", "llm", "purpose", "Title the deck."),
			Map.of("id", "node4", "label", "End", "node_type", "end", "purpose", "Return the deck."));

	private static Map<String, List<String>> buildNodeOutputs() {
		Map<String, List<String>> out = new LinkedHashMap<>();
		out.put("node2", List.of("slides_json"));
		out.put("node3", List.of("headline"));
		return out;
	}

	private static Map<String, String> buildNodeTypes() {
		Map<String, String> out = new LinkedHashMap<>();
		out.put("node1", "start");
		out.put("node2", "code");
		out.put("node3", "llm");
		out.put("node4", "end");
		return out;
	}

	private static Map<String, Object> contract(String meaning, String representation) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("meaning", meaning);
		out.put("representation", representation);
		return out;
	}

	/** test_runner.py:1509 的提示词半：表示意图同时到达生产者与消费者，且原始键不漏进提示词。 */
	@Test
	void outputRepresentationsReachBothBuildersWithoutChangingRuntimeData() {
		Map<String, Object> raw = new LinkedHashMap<>();
		Map<String, Object> node2Outputs = new LinkedHashMap<>();
		node2Outputs.put("slides_json", contract("Slides", "JSON text containing an array"));
		Map<String, Object> node3Outputs = new LinkedHashMap<>();
		node3Outputs.put("headline", contract("Heading", "Plain text"));
		raw.put("node2", node2Outputs);
		raw.put("node3", node3Outputs);
		var contracts = OutputContracts.normalizeOutputContracts(raw, NODE_OUTPUTS, PLAN_NODES);

		String node2Section = PromptFormatting.formatNodeOutputsSection(NODE_OUTPUTS, "node2", NODE_TYPES, TEMPLATES)
				+ PromptFormatting.formatOutputContractsSection(contracts, NODE_TYPES);
		assertTrue(node2Section.contains("JSON text containing an array"));

		String node4Section = PromptFormatting.formatNodeOutputsSection(NODE_OUTPUTS, "node4", NODE_TYPES, TEMPLATES)
				+ PromptFormatting.formatOutputContractsSection(contracts, NODE_TYPES);
		assertTrue(node4Section.contains("JSON text containing an array"));
		assertTrue(node4Section.contains("node3.structured_output.headline"));
		assertFalse(node4Section.contains("node3.headline"));
		assertFalse(node4Section.contains("node_output_contracts"));
	}

	/** test_runner.py:1526 的提示词半：只有 node2 的契约时，表示文本仍到达消费者 node4。 */
	@Test
	void representationContractsReachTheConsumerPrompt() {
		Map<String, Object> raw = new LinkedHashMap<>();
		Map<String, Object> node2Outputs = new LinkedHashMap<>();
		node2Outputs.put("slides_json", contract("Slides", "JSON text containing an array"));
		raw.put("node2", node2Outputs);
		var contracts = OutputContracts.normalizeOutputContracts(raw, NODE_OUTPUTS, PLAN_NODES);

		String node4Section = PromptFormatting.formatNodeOutputsSection(NODE_OUTPUTS, "node4", NODE_TYPES, TEMPLATES)
				+ PromptFormatting.formatOutputContractsSection(contracts, NODE_TYPES);
		assertTrue(node4Section.contains("JSON text containing an array"));
		assertTrue(node4Section.contains("node2: 'slides_json'"));
		assertFalse(node4Section.contains("node_output_contracts"));
	}

	/**
	 * 控制者补充 A 节的字节钉子：{@code _reply_language_instruction} 的值以 {@code \n\n} 起，
	 * {@code Keep JSON keys} 前是<b>一个空格</b>（补充 A 预期的换行与现行源码不符，以 Dify 源码为准——
	 * {@code python3 -I} + {@code ast} 实测 {@code "(BCP-47: …). Keep"}）。
	 */
	@Test
	void replyLanguageInstructionIsByteFaithful() {
		assertEquals("", ReplyLanguage.instruction(null));
		assertEquals("", ReplyLanguage.instruction(""));
		String instruction = ReplyLanguage.instruction("zh-Hans");
		assertTrue(instruction.startsWith("\n\nWrite human-facing plan title"));
		assertTrue(instruction.contains("(BCP-47: zh-Hans). Keep JSON keys"));
		assertTrue(instruction.endsWith("This presentation language does not override a requested language for workflow output."));
	}

	/** {@code ensure_ascii=False} 的等价物：非 ASCII 原样进紧凑 JSON，不转义成反斜杠 u 加四位十六进制的转义。 */
	@Test
	void parallelPlanKeepsNonAsciiRaw() {
		String rendered = PromptFormatting.formatParallelPlan(
				List.of(Map.of("id", "node1", "node_type", "start", "label", "摘要")),
				List.of(),
				null,
				TEMPLATES);
		assertTrue(rendered.contains("摘要"));
		assertEquals(-1, rendered.indexOf('\\'));
	}

	/** {@code _quoted_names} 的 repr 风格：引号选择与短转义跟 Python {@code repr} 逐字节一致（PyRepr）。 */
	@Test
	void quotedNamesRendersPythonRepr() {
		assertEquals(List.of("\"a'b\"", "'say \"hi\"'", "'line\\nbreak'", "'节点'"),
				PromptFormatting.quotedNames(List.of("a'b", "say \"hi\"", "line\nbreak", "节点")));
		assertEquals(PyRepr.repr("plain"), PromptFormatting.quotedNames(List.of("plain")).get(0));
	}

	/** {@code format_node_outputs_section} 的空档：无声明、空名单、只有目标节点自己的空名单 → 全部空串。 */
	@Test
	void nodeOutputsSectionBoundaries() {
		assertEquals("", PromptFormatting.formatNodeOutputsSection(null, "node2", NODE_TYPES, TEMPLATES));
		assertEquals("", PromptFormatting.formatNodeOutputsSection(Map.of(), "node2", NODE_TYPES, TEMPLATES));
		Map<String, List<String>> onlyTargetEmpty = new LinkedHashMap<>();
		onlyTargetEmpty.put("node2", List.of());
		assertEquals("", PromptFormatting.formatNodeOutputsSection(onlyTargetEmpty, "node2", NODE_TYPES, TEMPLATES));
		Map<String, List<String>> otherOnly = new LinkedHashMap<>();
		otherOnly.put("node2", List.of("x"));
		String section = PromptFormatting.formatNodeOutputsSection(otherOnly, "node3", NODE_TYPES, TEMPLATES);
		assertTrue(section.startsWith("# Declared outputs (the plan's contract — binding)\n"));
		assertTrue(section.contains("These nodes expose exactly the names below — reference no other name on them:"));
		assertTrue(section.contains("- node2: 'x'"));
	}

	/** 模板替换单遍：instruction 里的 {@code {ideal_output_section}} 不被再扫描（与 Python str.format 一致）。 */
	@Test
	void toolRouterUserPromptSubstitutesSinglePass() {
		String out = TEMPLATES.toolRouterUserPrompt("{ideal_output_section} injected", "# Ideal output\n\nx\n\n");
		assertEquals("# User instruction\n\n{ideal_output_section} injected\n\n# Ideal output\n\nx\n\n"
				+ "Return the tool-routing JSON now.\n", out);
	}

}
