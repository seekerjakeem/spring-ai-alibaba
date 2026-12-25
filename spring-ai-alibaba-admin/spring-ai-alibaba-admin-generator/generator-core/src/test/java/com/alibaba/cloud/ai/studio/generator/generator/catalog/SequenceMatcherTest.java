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
package com.alibaba.cloud.ai.studio.generator.generator.catalog;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * {@link SequenceMatcher#ratio(String, String)} 对齐 Python {@code difflib} 的实测向量。
 *
 * <p>
 * 全部期望值都来自本机真实 Python（控制者补充 E 的命令原样复跑核对过，输出逐位一致）：
 *
 * <pre>
 * python3 -I -c "import difflib; print(difflib.SequenceMatcher(None, a, b, autojunk=False).ratio())"
 * </pre>
 *
 * <p>
 * 前 11 组逐位断言（IEEE 754 双精度，两端都是同一除法 {@code 2.0 * matches / length}，可精确相等）；
 * 后两组零向量（控制者明确要求）不逐位相等，容差 {@code 1e-9}。
 */
class SequenceMatcherTest {

	/** 控制者补充 E 的 11 组逐位对齐向量。 */
	static Stream<Arguments> vectors() {
		return Stream.of(Arguments.of("", "", 1.0), Arguments.of("abc", "abc", 1.0), Arguments.of("abc", "xyz", 0.0),
				Arguments.of("kitten", "sitting", 0.6153846153846154), Arguments.of("ababab", "abab", 0.8),
				Arguments.of("web search", "search the web", 0.5), Arguments.of("translate", "translation", 0.8),
				Arguments.of("a".repeat(250), "a".repeat(249) + "b", 0.996),
				Arguments.of("google_search", "bing_search", 0.6666666666666666),
				Arguments.of("知识库检索", "知识库搜索", 0.8), Arguments.of("weather", "whether", 0.8571428571428571),
				// 两条"可区分"向量（审查要求）：difflib 不是最优匹配，这两组能杀掉"退化成 LCS"与
				// "并列取块换向"的变异（真实 Python 实跑：0.5333333333333333 与 0.5）。
				Arguments.of("abbaa", "bbaabbbaaa", 0.5333333333333333), Arguments.of("bba", "babab", 0.5));
	}

	/** 上游语义：任一侧为空串时 ratio 为 0.0（两端都是精确的 0.0，按控制者要求走容差断言）。 */
	@Test
	void emptyAgainstNonEmptyIsZeroWithinTolerance() {
		assertEquals(0.0, SequenceMatcher.ratio("", "abc"), 1e-9);
		assertEquals(0.0, SequenceMatcher.ratio("abc", ""), 1e-9);
	}

	/** 上游语义：两个空串 ratio 为 1.0（difflib 的 {@code _calculate_ratio} 对 T=0 特判返回 1.0）。 */
	@Test
	void bothEmptyIsOne() {
		assertEquals(1.0, SequenceMatcher.ratio("", ""));
	}

	@ParameterizedTest(name = "[{index}] ratio({0}, {1}) == {2}")
	@MethodSource("vectors")
	void matchesPythonDifflibExactly(String a, String b, double expected) {
		assertEquals(expected, SequenceMatcher.ratio(a, b));
	}

}
