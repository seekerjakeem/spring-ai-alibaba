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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 上游 {@code test_output_contracts.py} 三条（8、34、43，控制者补充 B 节的清单）的移植，外加
 * 非映射 raw 的空档钉子。34 条的 5 组参数保持参数化（与 pytest 的 5 个实例同构，便于对数）。
 */
class OutputContractsTest {

	/** 测试输入的小映射（保序，与 Python dict 的插入序一致）。 */
	private static Map<String, Object> mapOf(Object... pairs) {
		Map<String, Object> out = new LinkedHashMap<>();
		for (int i = 0; i < pairs.length; i += 2) {
			out.put((String) pairs[i], pairs[i + 1]);
		}
		return out;
	}

	/** test_output_contracts.py:8 test_contracts_bind_to_normalized_declared_names_and_skip_kept_producers。 */
	@Test
	void contractsBindToNormalizedDeclaredNamesAndSkipKeptProducers() {
		Map<String, Object> codeOutputs = new LinkedHashMap<>();
		codeOutputs.put(" elapsed ", mapOf("meaning", " Duration ", "representation", " Numeric seconds "));
		codeOutputs.put("missing", mapOf("meaning", "Other", "representation", "Milliseconds"));
		Map<String, Object> raw = new LinkedHashMap<>();
		raw.put(" code ", codeOutputs);
		raw.put("kept", mapOf("elapsed", mapOf("meaning", "Duration", "representation", "Milliseconds")));
		raw.put("unknown", mapOf("elapsed", mapOf("meaning", "Duration", "representation", "Milliseconds")));
		Map<String, Map<String, Map<String, String>>> result = OutputContracts.normalizeOutputContracts(raw,
				Map.of("code", List.of("elapsed"), "kept", List.of("elapsed")),
				List.of(mapOf("id", " code ", "node_type", "code"),
						mapOf("id", "kept", "node_type", "code", "action", "keep")));
		Map<String, Map<String, Map<String, String>>> expected = new LinkedHashMap<>();
		Map<String, Map<String, String>> expectedOutputs = new LinkedHashMap<>();
		expectedOutputs.put("elapsed", Map.of("meaning", "Duration", "representation", "Numeric seconds"));
		expected.put("code", expectedOutputs);
		assertEquals(expected, result);
	}

	/** test_output_contracts.py:24-33 的 5 组坏条目（空、representation 空、meaning 非串、两界越界）。 */
	static Stream<Arguments> badContracts() {
		return Stream.of(Arguments.of(new LinkedHashMap<String, Object>()),
				Arguments.of(mapOf("meaning", "Duration", "representation", "")),
				Arguments.of(mapOf("meaning", 7, "representation", "Seconds")),
				Arguments.of(mapOf("meaning", "x".repeat(161), "representation", "Seconds")),
				Arguments.of(mapOf("meaning", "Duration", "representation", "x".repeat(241))));
	}

	/** test_output_contracts.py:34 test_bad_entries_do_not_discard_valid_siblings。 */
	@ParameterizedTest
	@MethodSource("badContracts")
	void badEntriesDoNotDiscardValidSiblings(Map<String, Object> contract) {
		Map<String, Object> valid = mapOf("meaning", "x".repeat(160), "representation", "y".repeat(240));
		Map<String, Object> outputs = new LinkedHashMap<>();
		outputs.put("bad", contract);
		outputs.put("good", valid);
		Map<String, Map<String, Map<String, String>>> result = OutputContracts.normalizeOutputContracts(
				Map.of("code", outputs), Map.of("code", List.of("bad", "good")), List.of(mapOf("id", "code")));
		Map<String, Map<String, Map<String, String>>> expected = new LinkedHashMap<>();
		Map<String, Map<String, String>> expectedOutputs = new LinkedHashMap<>();
		expectedOutputs.put("good", Map.of("meaning", "x".repeat(160), "representation", "y".repeat(240)));
		expected.put("code", expectedOutputs);
		assertEquals(expected, result);
	}

	/** test_output_contracts.py:43 test_contracts_are_capped_at_ten_producers_and_six_outputs。 */
	@Test
	void contractsAreCappedAtTenProducersAndSixOutputs() {
		Map<String, Object> contract = mapOf("meaning", "Duration", "representation", "Numeric seconds");
		List<String> names = List.of("out0", "out1", "out2", "out3", "out4", "out5", "out6");
		Map<String, Object> raw = new LinkedHashMap<>();
		Map<String, List<String>> nodeOutputs = new LinkedHashMap<>();
		List<Map<String, Object>> planNodes = new ArrayList<>();
		for (int i = 0; i < 11; i++) {
			String nodeId = "node" + i;
			Map<String, Object> outputs = new LinkedHashMap<>();
			for (String name : names) {
				outputs.put(name, contract);
			}
			raw.put(nodeId, outputs);
			nodeOutputs.put(nodeId, names);
			planNodes.add(mapOf("id", nodeId));
		}
		Map<String, Map<String, Map<String, String>>> result = OutputContracts.normalizeOutputContracts(raw,
				nodeOutputs, planNodes);
		assertEquals(List.of("node0", "node1", "node2", "node3", "node4", "node5", "node6", "node7", "node8", "node9"),
				new ArrayList<>(result.keySet()));
		for (Map<String, Map<String, String>> outputs : result.values()) {
			assertEquals(List.of("out0", "out1", "out2", "out3", "out4", "out5"), new ArrayList<>(outputs.keySet()));
		}
	}

	/** 钉子：raw 非映射（Python 的 {@code not isinstance(raw, dict)}）一律空映射。 */
	@Test
	void nonDictRawNormalizesToEmpty() {
		Map<String, List<String>> nodeOutputs = Map.of("code", List.of("x"));
		List<Map<String, Object>> planNodes = List.of(mapOf("id", "code"));
		assertEquals(Map.of(), OutputContracts.normalizeOutputContracts(null, nodeOutputs, planNodes));
		assertEquals(Map.of(), OutputContracts.normalizeOutputContracts(List.of(), nodeOutputs, planNodes));
		assertEquals(Map.of(), OutputContracts.normalizeOutputContracts("nope", nodeOutputs, planNodes));
	}

}
