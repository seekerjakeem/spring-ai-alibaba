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
package com.alibaba.cloud.ai.studio.generator.admin;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.zip.CRC32;

/**
 * admin 工作流的节点 id 方案（生成器侧的静态规则，无状态）。
 *
 * <p>
 * Planner 产出的是"裸 id"——形如 {@code node1}、{@code n-1}，甚至直接是手绘 id（大小写混合的
 * {@code LLM_9V8G}、{@code Start_Rzdf}）。这个类把裸 id 转成 admin 认得的形状：
 * <b>类型前缀 + 下划线 + 恰好 4 位 {@code [A-Za-z0-9]}</b>。同一份计划里两次出现相同裸 id 的概率极低，
 * 但不同裸 id 经 CRC32 折叠到同一后缀的概率不可忽略，所以后缀撞车时必须重哈希，绝不让两个节点合并成一个
 * （见 {@link #sanitize(String, String, Set)}）。
 *
 * <p>
 * 后缀算法：{@code CRC32(oldId 的 UTF-8 字节)} 当作无符号 32 位整数，转 36 进制（小写 {@code 0-9a-z}），
 * <b>左补零到 7 位</b>再取前 4 位。之所以必须"先补零、再取前 4"，是因为 base36 的位数不固定：{@code node1}
 * 恰好 7 位（{@code 115twzk} → 前 4 位 {@code 115t}），而 {@code node2} 只有 6 位
 * （{@code 80ocfu}，若不补零直接取前 4 会得到 {@code 80oc}，与期望的 {@code 080o} 不符）。
 *
 * <p>
 * 碰撞处理：后缀已被占用时，对 {@code oldId + "#" + n}（{@code n} 从 1 起）重算，直到得到未被占用的 id。
 * 真实样例：{@code node17} 直接算得 {@code 080o}，与 {@code node2} 撞车，退到 {@code node17#1} 才得到
 * {@code 16oc}。已经合法且未被占用的 id 原样保留，但仍然会写入 {@code used}——{@code used} 既是"已占用"的
 * 输入，也是本方法的输出。
 *
 * <p>
 * 本类只陈述 id 事实，不含流程控制；正确性由计划 3·任务 2 的单测逐条固定。
 *
 * @see docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md §9.2
 */
public final class AdminIdScheme {

	/** 后缀取 base36 后的长度上限：先左补零到 7 位，再取前 4 位。 */
	private static final int BASE36_WIDTH = 7;

	/** 最终后缀的位数。 */
	private static final int SUFFIX_LENGTH = 4;

	private static final String BASE36_DIGITS = "0123456789abcdefghijklmnopqrstuvwxyz";

	private AdminIdScheme() {
	}

	/**
	 * id 是否已是合法形状：{@code nodeType + "_" + 恰好 4 个 [A-Za-z0-9]}。
	 * <p>
	 * 大小写都接受（手工绘制的样例是大小写混合的：{@code LLM_9V8G}、{@code Start_Rzdf}）；前缀必须与该节点
	 * <b>自己的类型一致</b>，因此 {@code isValid("End_OJNP", "LLM")} 为 {@code false}。
	 * @param id 待判断的 id
	 * @param nodeType 该节点在 admin 里的类型码
	 * @return 形状合法返回 {@code true}；{@code id} 或 {@code nodeType} 为 {@code null} 返回 {@code false}
	 */
	public static boolean isValid(String id, String nodeType) {
		if (id == null || nodeType == null) {
			return false;
		}
		String prefix = nodeType + "_";
		if (!id.startsWith(prefix)) {
			return false;
		}
		String suffix = id.substring(prefix.length());
		if (suffix.length() != SUFFIX_LENGTH) {
			return false;
		}
		for (int i = 0; i < suffix.length(); i++) {
			if (!isAsciiLetterOrDigit(suffix.charAt(i))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * 计算裸 id 对应的 4 位后缀：{@code CRC32(UTF-8 字节)} → base36（小写）→ 左补零到 7 位 → 取前 4 位。
	 * @param oldId 裸 id（如 {@code node2}）；UTF-8 编码，非 ASCII 也能算
	 * @return 4 位小写后缀（如 {@code 080o}）
	 */
	public static String suffixFor(String oldId) {
		Objects.requireNonNull(oldId, "oldId");
		CRC32 crc32 = new CRC32();
		crc32.update(oldId.getBytes(StandardCharsets.UTF_8));
		return toBase36(crc32.getValue()).substring(0, SUFFIX_LENGTH);
	}

	/**
	 * 把裸 id 消毒成 admin 认得的 id：已合法且未被占用则原样保留，否则用 {@code nodeType + "_" + 后缀}，
	 * 后缀与 {@code used} 冲突时对 {@code oldId + "#" + n}（{@code n = 1, 2, …}）重算直到不冲突。
	 * <p>
	 * 最终结果<b>始终写入 {@code used}</b>（合法的原样 id 也写），调用方可借此在多次调用间串起"已占用"集合，
	 * 从而保证绝不复用一个已占用的 id。
	 * @param oldId 裸 id；Planner 契约已保证非空，这里不做第二遍校验，{@code null} 直接抛
	 *        {@link NullPointerException}
	 * @param nodeType 该节点在 admin 里的类型码
	 * @param used 已占用的 id 集合；{@code null} 时按空集合处理（此时写入的占用信息不会被保留）
	 * @return 消毒后的 id
	 */
	public static String sanitize(String oldId, String nodeType, Set<String> used) {
		Objects.requireNonNull(oldId, "oldId");
		Objects.requireNonNull(nodeType, "nodeType");
		Set<String> occupied = used == null ? new HashSet<>() : used;
		if (isValid(oldId, nodeType) && !occupied.contains(oldId)) {
			occupied.add(oldId);
			return oldId;
		}
		String candidate = nodeType + "_" + suffixFor(oldId);
		int n = 1;
		while (occupied.contains(candidate)) {
			candidate = nodeType + "_" + suffixFor(oldId + "#" + n);
			n++;
		}
		occupied.add(candidate);
		return candidate;
	}

	private static boolean isAsciiLetterOrDigit(char c) {
		return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
	}

	private static String toBase36(long value) {
		StringBuilder digits = new StringBuilder();
		long rest = value;
		while (rest > 0) {
			digits.append(BASE36_DIGITS.charAt((int) (rest % 36)));
			rest /= 36;
		}
		if (digits.length() == 0) {
			digits.append('0');
		}
		String base36 = digits.reverse().toString();
		return "0".repeat(BASE36_WIDTH - base36.length()) + base36;
	}

}
