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
package com.alibaba.cloud.ai.studio.generator.generator.graph;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;

/**
 * 分支 handle 修复：把 Planner 写在边上的 handle 修到节点声明键空间里去，修不了的作为门目返回，交给校验器
 * 失败关闭（Dify {@code repair_branch_edge_handles} 的逐语句移植，键空间版）。
 *
 * <p>
 * 每个声明了分支键的节点上跑三遍，每遍只在"被逼出来"时才动手：
 * <ol>
 * <li>精确 / 别名 / 名字 / 词干匹配（{@code else} → 兜底臂、分类名 → 分类 id、失败分支节点上的成功 / 失败臂
 * 别名词 → 各自的键）；</li>
 * <li>还没匹配的边共用<b>同一个</b>未知名字、恰好剩一个未用键，且不是普通失败分支节点、失败臂也不是尚未
 * 接线 → 归到那个键（一条臂在自己 fan-out）；</li>
 * <li>默认 handle 上的未知边、未用键够分 → 按声明顺序分配（先有行为）。</li>
 * </ol>
 * "未用"从不含 {@link WorkflowEngine#uncountedUnusedKeys()}（出错策略带来的臂是配置出来的、经常不接线，
 * 既不许抢走留给真分支臂的边，也不许挡住那条臂的消元）。其余原样保留并作为门目返回——猜错会悄悄把两个臂
 * 对调，可见的拒绝更好。
 *
 * <p>
 * 对源的替换（行号是 Python 按 {@code ast} 的 def → end_lineno）：
 * <ul>
 * <li>{@code _effective_handle}（:545-552，只把 {@code null} 兜成默认 handle）由
 * {@link WorkflowEngine#edgeKey(String, String)} 承担：admin 的键空间还把空串、默认 handle 本身、节点 id 与
 * 带节点 id 前缀的写法都折回裸键；DifyTestEngine 下两者恒等。传给 {@link #matchHandle} 的是折后的键
 * （计划 644 的键空间推广；Dify 的 :752 传的是原始值，对 Dify 语义无差别——{@code null} 在前一步就被兜成
 * 默认 handle 了）。</li>
 * <li>{@code _DEFAULT_HANDLES}（:462，{@code {"", "source"}}）两个引擎共用同一对写法，原样保留：成员资格在
 * 折后的键上测（:749），门目的"具名"划分在<b>原始值</b>上测（:768，照 Dify）。</li>
 * <li>第一遍：Dify 的 :747-748 在键已声明时只 {@code continue} 不写；计划 644 加了"原值非 {@code null} 时
 * 把它写成声明键"的键空间归一（缺键 stays absent，上游 1180-1199 钉住）。</li>
 * <li>:774 的失败臂键名是引擎事实，经 {@link WorkflowEngine#failBranchHandle()} 取，泛型代码不写死任何拼写。</li>
 * </ul>
 *
 * @see dify/api/services/workflow_generation/graph_normalizers.py:690-799 repair_branch_edge_handles
 * @see dify/api/services/workflow_generation/graph_normalizers.py:802-828 undeclared_branch_handles
 * @see dify/api/services/workflow_generation/runner.py:2996-3042 _repair_branch_edge_handles（调用方包装，
 *     只快照与记日志）
 */
public final class BranchHandleRepair {

	/**
	 * 视作"默认 handle"的写法（graph_normalizers.py:462 {@code _DEFAULT_HANDLES}）：空串与默认键本身。
	 * 两个引擎的默认键同拼写，泛型代码里的这一对不是任何单一引擎的私有事实。
	 */
	private static final Set<String> DEFAULT_HANDLES = Set.of("", "source");

	/** 词干前缀匹配的最短长度（graph_normalizers.py:463-465 {@code _MIN_STEM}）："no" 不得吞掉 "nothing"。 */
	private static final int MIN_STEM = 3;

	private BranchHandleRepair() {
	}

	/**
	 * 在键空间里修复：能确定的边 {@code sourceHandle} 改成声明键；修不了的作为门目返回（键序
	 * {@code node_id, target, handle, declared}，对应 Dify 的 {@code unresolved}）。门目的 {@code handle}
	 * 存<b>原始值</b>（:795 存 {@code edge.get("sourceHandle")}，缺键即 {@code null}；键空间报告只属于
	 * {@link #undeclared}）。
	 * @param nodes 内部形状的节点列表（只读）
	 * @param edges 内部形状的边列表（原地修复）
	 * @param engine 引擎事实
	 * @return 修不了的门目列表
	 * @see graph_normalizers.py:690-799
	 */
	public static List<Map<String, Object>> repair(List<Map<String, Object>> nodes, List<Map<String, Object>> edges,
			WorkflowEngine engine) {
		List<Map<String, Object>> unresolved = new ArrayList<>();
		for (Map<String, Object> node : nodes) {
			if (node == null) {
				continue;
			}
			List<String> handles = engine.declaredBranchKeys(node);
			if (handles.isEmpty()) {
				continue;
			}
			String nodeId = stringOrEmpty(node.get("id"));
			List<Map<String, Object>> outgoing = outgoingOf(edges, nodeId);
			if (outgoing.isEmpty()) {
				continue;
			}
			Map<String, String> names = engine.nameAliases(node, handles);
			List<Map<String, Object>> unknown = new ArrayList<>();
			// —— 第一遍：精确 / 别名 / 名字 / 词干匹配 ——
			for (Map<String, Object> edge : outgoing) {
				String raw = handleOf(edge);
				String effective = engine.edgeKey(raw, nodeId);
				if (handles.contains(effective)) {
					// 键空间归一（计划 644）：原值非 null 时写成声明键；缺键 / None stays absent（上游 1180-1199）
					if (edge.get("sourceHandle") != null) {
						edge.put("sourceHandle", effective);
					}
					continue;
				}
				if (DEFAULT_HANDLES.contains(effective)) {
					unknown.add(edge);
					continue;
				}
				String matched = matchHandle(effective, handles, names);
				if (matched == null) {
					unknown.add(edge);
				}
				else {
					edge.put("sourceHandle", matched);
				}
			}
			if (unknown.isEmpty()) {
				continue;
			}
			// —— 三遍规则共用的"已占用 / 未用" ——
			Set<String> taken = new LinkedHashSet<>();
			for (Map<String, Object> edge : outgoing) {
				String effective = engine.edgeKey(handleOf(edge), nodeId);
				if (handles.contains(effective)) {
					taken.add(effective);
				}
			}
			List<String> unused = new ArrayList<>();
			for (String handle : handles) {
				if (!taken.contains(handle) && !engine.uncountedUnusedKeys().contains(handle)) {
					unused.add(handle);
				}
			}
			// "具名"在原始值上划分（:768）：非 null、非空串、也不是默认 handle 的写法
			List<Map<String, Object>> named = new ArrayList<>();
			for (Map<String, Object> edge : unknown) {
				Object raw = edge.get("sourceHandle");
				if (raw != null && !"".equals(raw) && !DEFAULT_HANDLES.contains(raw)) {
					named.add(edge);
				}
			}
			List<Map<String, Object>> defaulted = new ArrayList<>(unknown);
			defaulted.removeAll(named);
			Set<String> distinctNames = new LinkedHashSet<>();
			for (Map<String, Object> edge : named) {
				distinctNames.add(String.valueOf(edge.get("sourceHandle")));
			}
			// "失败臂 never counts as unused，但它尚未接线时未知名字可能正指它"（:772-774）；
			// 键名是引擎事实（控制者补充 A），泛型代码不写死拼写
			String failKey = engine.failBranchHandle();
			boolean failBranchUnwired = handles.contains(failKey) && !taken.contains(failKey);
			// —— 第二遍：同一个未知名字 + 恰好剩一个未用键 → 归到那个键 ——
			if (!named.isEmpty() && defaulted.isEmpty() && distinctNames.size() == 1 && unused.size() == 1
					&& !engine.isPlainFailBranch(node) && !failBranchUnwired) {
				for (Map<String, Object> edge : named) {
					edge.put("sourceHandle", unused.get(0));
				}
				continue;
			}
			// —— 第三遍：默认 handle 上的未知边，未用键够分 → 按声明顺序分配 ——
			if (!defaulted.isEmpty() && named.isEmpty() && defaulted.size() <= unused.size()) {
				for (int i = 0; i < defaulted.size(); i++) {
					defaulted.get(i).put("sourceHandle", unused.get(i));
				}
				continue;
			}
			// —— 其余原样保留，交给校验器失败关闭 ——
			for (Map<String, Object> edge : unknown) {
				Map<String, Object> entry = new LinkedHashMap<>();
				entry.put("node_id", nodeId);
				entry.put("target", stringOrEmpty(edge.get("target")));
				entry.put("handle", edge.get("sourceHandle"));
				entry.put("declared", List.copyOf(handles));
				unresolved.add(entry);
			}
		}
		return unresolved;
	}

	/**
	 * 对每条边把键空间里的裸键限定成引擎边上的最终 handle：
	 * {@code sourceHandle = engine.qualifyHandle(source, engine.edgeKey(sourceHandle, source))}（计划 576；
	 * Dify 没有这一步——它的修复直接写裸声明 handle，qualifyHandle 是恒等）。跑在<b>全部</b>边上，不只分支节点。
	 * @param edges 内部形状的边列表（原地修改）
	 * @param engine 引擎事实
	 */
	public static void qualify(List<Map<String, Object>> edges, WorkflowEngine engine) {
		for (Map<String, Object> edge : edges) {
			if (edge == null) {
				continue;
			}
			String source = edge.get("source") instanceof String sourceId ? sourceId : null;
			edge.put("sourceHandle", engine.qualifyHandle(source, engine.edgeKey(handleOf(edge), source)));
		}
	}

	/**
	 * 每条离开分支节点、落在未声明 handle（含默认 handle）上的边都报出来——它挂在一条不存在的臂上，那条臂
	 * 会悄悄永远不跑。{@code handle} 报键空间里的值（计划 577：折回裸键后的 {@code effective}）。
	 * @param nodes 内部形状的节点列表（只读）
	 * @param edges 内部形状的边列表（只读）
	 * @param engine 引擎事实
	 * @return 门目列表（键序同 {@link #repair}）
	 * @see graph_normalizers.py:802-828 undeclared_branch_handles
	 */
	public static List<Map<String, Object>> undeclared(List<Map<String, Object>> nodes, List<Map<String, Object>> edges,
			WorkflowEngine engine) {
		List<Map<String, Object>> bad = new ArrayList<>();
		for (Map<String, Object> node : nodes) {
			if (node == null) {
				continue;
			}
			List<String> handles = engine.declaredBranchKeys(node);
			if (handles.isEmpty()) {
				continue;
			}
			String nodeId = stringOrEmpty(node.get("id"));
			for (Map<String, Object> edge : edges) {
				if (edge == null || !nodeId.equals(edge.get("source"))) {
					continue;
				}
				String effective = engine.edgeKey(handleOf(edge), nodeId);
				if (handles.contains(effective)) {
					continue;
				}
				Map<String, Object> entry = new LinkedHashMap<>();
				entry.put("node_id", nodeId);
				entry.put("target", stringOrEmpty(edge.get("target")));
				entry.put("handle", effective);
				entry.put("declared", List.copyOf(handles));
				bad.add(entry);
			}
		}
		return bad;
	}

	/**
	 * handle 标识符的小写规范形（graph_normalizers.py:527-532 {@code _canon}）：字母数字与下划线保留
	 * （{@code "__timeout"}、{@code "true_branch"} 里的下划线有义），连字符、空格等丢弃。
	 * @param handle 原始 handle；{@code null} 按空串
	 * @return 规范形
	 */
	static String canon(String handle) {
		String text = handle == null ? "" : handle;
		StringBuilder out = new StringBuilder(text.length());
		text.toLowerCase(Locale.ROOT).codePoints().forEach(codePoint -> {
			if (isPythonAlnum(codePoint) || codePoint == '_') {
				out.appendCodePoint(codePoint);
			}
		});
		return out.toString();
	}

	/**
	 * 人写的名字（类名 / 别名词）的小写规范形（graph_normalizers.py:535-542 {@code _canon_name}）：下划线也
	 * 折掉，{@code "Tech Support"}、{@code "tech_support"}、{@code "tech-support"} 同键。对真实 handle id 的
	 * 精确 / 词干匹配仍走 {@link #canon}（{@code "__timeout"} 不得与字面 handle {@code "timeout"} 相撞）。
	 * @param text 原始名字；{@code null} 按空串
	 * @return 规范形
	 */
	static String canonName(String text) {
		String value = text == null ? "" : text;
		StringBuilder out = new StringBuilder(value.length());
		value.toLowerCase(Locale.ROOT).codePoints().forEach(codePoint -> {
			if (isPythonAlnum(codePoint)) {
				out.appendCodePoint(codePoint);
			}
		});
		return out.toString();
	}

	/**
	 * {@code handle} 无歧义指到的声明键，认不出返回 {@code null}（graph_normalizers.py:661-687
	 * {@code _match_handle}）。别名 / 名字匹配与词干匹配相互交叉验证：两者不一致时不解析（fail closed，
	 * 不悄悄挑赢家）；词干前缀匹配有 {@link #MIN_STEM} 的最短闸（:463-465，"no" 不得吞掉 "nothing"）。
	 * @param handle 折后的待匹配键
	 * @param handles 声明键列表
	 * @param names 规范名 → 声明键（{@link WorkflowEngine#nameAliases}）
	 * @return 命中的声明键；认不出为 {@code null}
	 */
	static String matchHandle(String handle, List<String> handles, Map<String, String> names) {
		String canon = canon(handle);
		for (String declared : handles) {
			if (canon(declared).equals(canon)) {
				return declared;
			}
		}
		String aliasMatch = names.get(canonName(handle));
		String stemMatch = null;
		if (canon.length() >= MIN_STEM) {
			List<String> stems = new ArrayList<>();
			for (String declared : handles) {
				String declaredCanon = canon(declared);
				if (declaredCanon.length() >= MIN_STEM
						&& (canon.startsWith(declaredCanon) || declaredCanon.startsWith(canon))) {
					stems.add(declared);
				}
			}
			if (stems.size() == 1) {
				stemMatch = stems.get(0);
			}
		}
		if (aliasMatch != null && stemMatch != null) {
			return aliasMatch.equals(stemMatch) ? aliasMatch : null;
		}
		return aliasMatch != null ? aliasMatch : stemMatch;
	}

	/**
	 * Python {@code str.isalnum()}：字母 ∪ Nd ∪ Nl ∪ No。Java 的 {@link Character#isLetterOrDigit} 只覆盖
	 * 字母 ∪ Nd，对 ²（No）、Ⅻ（Nl）、½（No）判 {@code false} 而 Python 判 {@code true}（实测；控制者补充 E），
	 * 所以补上两类数字（DifyTestEngine.isAlnum 用 {@link Character#isLetter} + 三类数字拼出，集合相同）。
	 * @param codePoint 码位
	 * @return Python 语义的"字母数字"
	 */
	private static boolean isPythonAlnum(int codePoint) {
		if (Character.isLetterOrDigit(codePoint)) {
			return true;
		}
		int type = Character.getType(codePoint);
		return type == Character.LETTER_NUMBER || type == Character.OTHER_NUMBER;
	}

	/** 边上写的 sourceHandle：缺键或非字符串按 {@code null}（{@code _effective_handle} 的兜底对象）。 */
	private static String handleOf(Map<String, Object> edge) {
		return edge.get("sourceHandle") instanceof String handle ? handle : null;
	}

	/** 起点是这个节点的边（:734 的列表推导；Python 的 {@code isinstance(e, MutableMapping)} 对应非 {@code null}）。 */
	private static List<Map<String, Object>> outgoingOf(List<Map<String, Object>> edges, String nodeId) {
		List<Map<String, Object>> outgoing = new ArrayList<>();
		for (Map<String, Object> edge : edges) {
			if (edge != null && nodeId.equals(edge.get("source"))) {
				outgoing.add(edge);
			}
		}
		return outgoing;
	}

	/** Python 的 {@code str(x or "")}：falsy 的值（null / 空串 / false / 数值 0）落空串，其余转字符串。 */
	private static String stringOrEmpty(Object value) {
		boolean falsy = value == null || Boolean.FALSE.equals(value) || (value instanceof String s && s.isEmpty())
				|| (value instanceof Number number && number.doubleValue() == 0.0);
		return falsy ? "" : String.valueOf(value);
	}

}
