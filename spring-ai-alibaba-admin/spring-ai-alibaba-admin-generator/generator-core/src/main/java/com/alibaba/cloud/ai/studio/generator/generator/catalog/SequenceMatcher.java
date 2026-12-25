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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Python {@code difflib.SequenceMatcher(None, a, b, autojunk=False).ratio()} 的逐行移植
 * （CPython Lib/difflib.py），供 {@link ToolCatalogue} 的 {@code _fuzzy_ratio} 使用。
 *
 * <p>
 * <b>语义要点</b>（控制者补充 C.4 / I）：{@code ratio = 2 × 匹配总长 ÷ (len(a) + len(b))}，两个空串
 * 特判返回 {@code 1.0}，任一为空返回 {@code 0.0}。Python 的匹配<b>不是最优匹配</b>：
 * {@code find_longest_match} 先取最长匹配块（并列时按迭代顺序——先比 a 起点、再比 b 起点），再对块的
 * 左右两段递归（LIFO 队列），最后相邻块合并。因此<b>不能用 LCS 直接算</b>。{@code autojunk} 恒关，
 * 不实现高频元素剔除（b2j 收录 b 的全部字符）；junk 恒为空集，junk 相关分支以纯相等扩展保留。
 *
 * <p>
 * <b>移植差异</b>：Python 字符串按 Unicode 码点比较，本移植按 UTF-16 code unit（{@code char}）——
 * 仅影响非 BMP 字符（增补平面）的匹配粒度，目录工具名不涉及；期望向量见
 * {@code SequenceMatcherTest}（真实 {@code python3 -I} 实跑）。
 */
public final class SequenceMatcher {

	private SequenceMatcher() {
	}

	/** Python {@code difflib.SequenceMatcher(None, a, b, autojunk=False).ratio()}。 */
	public static double ratio(String a, String b) {
		// difflib._calculate_ratio(matches, len(a) + len(b))
		long length = (long) a.length() + b.length();
		if (length == 0) {
			return 1.0;
		}
		return 2.0 * matchingBlockTotal(a, b) / length;
	}

	/** {@code get_matching_blocks()} 里非相邻块的 {@code sum(triple[-1])}（末尾哨兵块长度为 0）。 */
	private static long matchingBlockTotal(String a, String b) {
		// b2j：b 中每个字符 -> 出现位置升序列表（autojunk=False，不剔除高频字符）
		Map<Character, List<Integer>> b2j = new HashMap<>();
		for (int j = 0; j < b.length(); j++) {
			b2j.computeIfAbsent(b.charAt(j), c -> new ArrayList<>()).add(j);
		}
		List<int[]> blocks = new ArrayList<>();
		Deque<int[]> queue = new ArrayDeque<>();
		queue.push(new int[] { 0, a.length(), 0, b.length() });
		while (!queue.isEmpty()) {
			int[] span = queue.pop();
			int alo = span[0], ahi = span[1], blo = span[2], bhi = span[3];
			int[] block = findLongestMatch(a, b, b2j, alo, ahi, blo, bhi);
			int i = block[0], j = block[1], k = block[2];
			if (k > 0) {
				blocks.add(block);
				if (alo < i && blo < j) {
					queue.push(new int[] { alo, i, blo, j });
				}
				if (i + k < ahi && j + k < bhi) {
					queue.push(new int[] { i + k, ahi, j + k, bhi });
				}
			}
		}
		// blocks.sort()：按 (i, j, k) 字典序
		blocks.sort((x, y) -> {
			for (int d = 0; d < 3; d++) {
				if (x[d] != y[d]) {
					return Integer.compare(x[d], y[d]);
				}
			}
			return 0;
		});
		// 相邻块合并（difflib.get_matching_blocks 的 non_adjacent 收尾）
		long total = 0;
		int i1 = 0, j1 = 0, k1 = 0;
		for (int[] block : blocks) {
			int i2 = block[0], j2 = block[1], k2 = block[2];
			if (i1 + k1 == i2 && j1 + k1 == j2) {
				k1 += k2;
			}
			else {
				total += k1;
				i1 = i2;
				j1 = j2;
				k1 = k2;
			}
		}
		return total + k1;
	}

	/**
	 * {@code find_longest_match(alo, ahi, blo, bhi)}：j2len 链式扩展（{@code newj2len[j] = j2len[j-1]+1}），
	 * 严格 {@code k > bestsize} 保并列首见（i 升序、同 i 内 j 升序）；随后两条 junk 扩展循环在
	 * junk 为空时退化为纯相等扩展，按源保留。
	 */
	private static int[] findLongestMatch(String a, String b, Map<Character, List<Integer>> b2j, int alo, int ahi,
			int blo, int bhi) {
		int besti = alo, bestj = blo, bestsize = 0;
		Map<Integer, Integer> j2len = new HashMap<>();
		for (int i = alo; i < ahi; i++) {
			Map<Integer, Integer> newj2len = new HashMap<>();
			List<Integer> positions = b2j.get(a.charAt(i));
			if (positions != null) {
				for (int j : positions) {
					if (j < blo) {
						continue;
					}
					if (j >= bhi) {
						break;
					}
					int k = j2len.getOrDefault(j - 1, 0) + 1;
					newj2len.put(j, k);
					if (k > bestsize) {
						besti = i - k + 1;
						bestj = j - k + 1;
						bestsize = k;
					}
				}
			}
			j2len = newj2len;
		}
		// junk 扩展（isbjunk 恒 False → 纯相等扩展）
		while (besti > alo && bestj > blo && a.charAt(besti - 1) == b.charAt(bestj - 1)) {
			besti--;
			bestj--;
			bestsize++;
		}
		while (besti + bestsize < ahi && bestj + bestsize < bhi
				&& a.charAt(besti + bestsize) == b.charAt(bestj + bestsize)) {
			bestsize++;
		}
		return new int[] { besti, bestj, bestsize };
	}

}
