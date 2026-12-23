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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * admin 工作流的分支 handle 键方案（生成器侧的静态规则，无状态）。
 *
 * <p>
 * 每个节点都有一条默认出边 handle {@code "source"}（admin 运行时对没有写 handle 的边就是这么兜底的，
 * 对应 Dify 的 {@code _effective_handle}）。只有<b>分支节点</b>会自己声明别的 handle：admin 的分支类型是
 * {@link AdminNodeTypes#JUDGE} 与 {@link AdminNodeTypes#CLASSIFIER}，分别在自己的
 * {@code node_param.branches[]} / {@code node_param.conditions[]} 里列出分支（真实样例里两者都含一条
 * {@code id == "default"} 的兜底分支，Classifier 的非 default 分支另带 {@code subject}）。
 * {@link #declaredKeys} 陈述的正是这套键空间——普通节点为此返回<b>空列表</b>：它那条 {@code "source"} 是默认
 * handle，不是"声明的分支键"。
 *
 * <p>
 * 设了 {@code try_catch_config.strategy == "failBranch"} 的节点再添一条失败臂：admin 用驼峰 {@code failBranch}
 * （不是 Dify 的连字符 {@code fail-branch}），键名在本类里叫 {@code "fail"}（{@link #FAIL_KEY}）。分支节点把
 * {@code "fail"} 追加在原有键之后；普通节点则<b>换成</b> {@code ["source", "fail"]}——它的成功臂仍走默认的
 * {@code "source"}，绝不发明一条没人会走的 {@code "success"} handle（Dify 的注释把理由写得很清楚）。
 *
 * <p>
 * {@link #nameAliases} 是 Dify {@code _name_aliases} 的 admin 版：把 Planner 可能用来称呼某个臂的"名字"
 * 映射到声明键。三处与 Dify 的对应关系与<b>有意的差别</b>：
 * <ol>
 * <li><b>映射的键是规范化之后的名字</b>（Dify {@code _canon_name}）：转小写、只保留字母数字，连下划线也折掉。
 * 所以 {@code on_error} 折成 {@code onerror}、{@code fail_branch} 折成 {@code failbranch}，而中文的
 * {@code 售前服务}原样保留。查别名要用折后的写法：{@code aliases.get("onerror")}。</li>
 * <li><b>取名规则按 admin 的节点形状</b>：Judge 的 ELSE 别名一律指向 {@code "default"}；<b>当非 default 分支
 * 恰好只有一个时</b>，IF 别名指向那个分支（只有一个分支时"if / then"不可能指别人）；Classifier 的每个
 * {@code conditions[]} 在 {@code id} 与 {@code subject} 都有值时，把 {@code subject} 指向该分类的 {@code id}。
 * 别名集合逐字取自 Dify {@code graph_normalizers.py} 的 {@code _ELSE_ALIASES} / {@code _IF_ALIASES} /
 * {@code _FAIL_BRANCH_SUCCESS_ALIASES} / {@code _FAIL_BRANCH_FAILURE_ALIASES}。</li>
 * <li><b>human-input 的 {@code _HUMAN_INPUT_TIMEOUT_ALIASES} 不移植</b>：admin 没有 human-input 类型
 * （{@link AdminNodeTypes} 里没有这个码），设计文档也把 human-input 相关列为不移植，所以失败分支节点上
 * {@code timeout} 之类的名字解析不出 handle。</li>
 * </ol>
 * 成功臂别名只在<b>非分支类型</b>的 failBranch 节点上才有：分支类型不声明 {@code "source"}，映射过去
 * 等于发明一条没人走的 handle。一个名字同时命中多个键时<b>丢弃</b>（Dify 的 fail-closed 行为：宁可解析不出，
 * 也不替调用方猜一个赢家）。
 *
 * <p>
 * {@link #qualify} / {@link #normalizePlannerKey} 是键的两种书写形式之间的翻译：限定后的键是 admin 边上的
 * handle（{@code sourceId + "_" + key}，默认键就直接用节点 id），反过来把带节点 id 前缀的 Planner 键折回裸键。
 *
 * <p>
 * 本类只陈述事实，不含流程控制；正确性由计划 3·任务 5 的单测逐条固定。
 *
 * @see Dify api/services/workflow_generation/graph_normalizers.py：declared_branch_handles、_is_plain_fail_branch、
 *     _name_aliases、_canon_name、_effective_handle
 * @see docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md §9
 */
public final class AdminBranchHandles {

	/** 默认出边 handle：普通节点、以及分支节点的成功臂都走它（admin 运行时的兜底 handle）。 */
	public static final String DEFAULT_KEY = "source";

	/** failBranch 的失败臂键。 */
	public static final String FAIL_KEY = "fail";

	/** 视作"默认键"的写法：空串（没写 handle）与 {@link #DEFAULT_KEY}。 */
	public static final Set<String> DEFAULT_KEYS = Set.of("", "source");

	/** admin 里"兜底分支"的 id；有它才算声明了 {@code "default"} 键。 */
	private static final String DEFAULT_BRANCH_ID = "default";

	/** Judge 的分支写在这个字段（数组元素形如 {@code {id, label, conditions[]}}）。 */
	private static final String BRANCHES = "branches";

	/** Classifier 的分类写在这个字段（数组元素形如 {@code {id, subject}}）。 */
	private static final String CONDITIONS = "conditions";

	/** 节点的出错策略写在 {@code node_param.try_catch_config.strategy}，值用驼峰 {@code failBranch}。 */
	private static final String TRY_CATCH_CONFIG = "try_catch_config";

	private static final String STRATEGY = "strategy";

	private static final String FAIL_BRANCH = "failBranch";

	/** Dify {@code _ELSE_ALIASES}：Planner 用来称呼"兜底臂"的词（admin 里目标是 {@code "default"}）。 */
	private static final Set<String> ELSE_ALIASES = Set.of("else", "otherwise", "default", "no", "not", "elsebranch",
			"else_branch", "false_branch", "falsebranch");

	/** Dify {@code _IF_ALIASES}：Planner 用来称呼"唯一那个非 default 分支"的词。 */
	private static final Set<String> IF_ALIASES = Set.of("if", "then", "yes", "true_branch", "truebranch", "if_branch",
			"ifbranch", "case", "case1", "case_1");

	/** Dify {@code _FAIL_BRANCH_SUCCESS_ALIASES}：Planner 用来称呼 failBranch 节点成功臂的词（目标是 {@code source}）。 */
	private static final Set<String> FAIL_BRANCH_SUCCESS_ALIASES = Set.of("success", "ok", "next", "on_success");

	/** Dify {@code _FAIL_BRANCH_FAILURE_ALIASES}：Planner 用来称呼失败臂的词（目标是 {@code fail}）。 */
	private static final Set<String> FAIL_BRANCH_FAILURE_ALIASES = Set.of("fail", "failure", "failed", "error", "on_error",
			"on_failure", "exception", "fail_branch", "failbranch", "error_branch", "on_fail", "fallback");

	private AdminBranchHandles() {
	}

	/**
	 * 节点在分支键空间里声明的键，按声明顺序；普通节点返回空列表（它只有默认的 {@code "source"} handle）。
	 * <p>
	 * Judge：{@code node_param.branches[]} 里 {@code id} 不是 {@code "default"} 的分支，<b>按数组顺序</b>；若其中存在
	 * {@code id} 为 {@code "default"} 的分支，再<b>在末尾</b>追加 {@code "default"}（顺序与数组无关——"default"永远
	 * 排在最后）。Classifier 同理，读 {@code node_param.conditions[]}。
	 * <p>
	 * 策略为 {@code failBranch} 时再处理失败臂：分支节点把 {@code "fail"} <b>追加</b>在原有键之后；普通节点换成
	 * {@code ["source", "fail"]}（不是往空列表里追加，是把那个空列表替换掉）。
	 * @param node 内部形状的节点
	 * @return 声明键列表；{@code node} 为 {@code null} 或普通节点返回空列表
	 */
	public static List<String> declaredKeys(Map<String, Object> node) {
		if (node == null) {
			return List.of();
		}
		Map<String, Object> nodeParam = nodeParamOf(node);
		boolean isBranch = nodeType(node) != null && nodeType(node).branchNode();
		List<String> keys = new ArrayList<>();
		if (isBranch) {
			keys.addAll(nonDefaultBranchIds(node, nodeParam));
			if (declaresDefaultBranch(node, nodeParam)) {
				keys.add(DEFAULT_BRANCH_ID);
			}
		}
		if (failBranch(nodeParam)) {
			if (isBranch) {
				keys.add(FAIL_KEY);
			}
			else {
				keys.clear();
				keys.add(DEFAULT_KEY);
				keys.add(FAIL_KEY);
			}
		}
		return List.copyOf(keys);
	}

	/**
	 * 规范化名称 → 声明键，供调用方按名字解析 Planner 写的 handle。
	 * <p>
	 * <b>键是规范化之后的名字</b>（见类注释第 1 条）：{@code on_error}、{@code on-error}、{@code On Error} 都折成
	 * {@code onerror}。一个名称同时命中多个键时<b>丢弃</b>该名称（fail-closed，例如两个 Classifier 分类分别叫
	 * {@code Support} 与 {@code support}）。语义见类注释第 2、3 条。
	 * <p>
	 * {@code declaredKeys} 是调用方刚用 {@link #declaredKeys} 算出的那份（IF 别名要指向其中的第一个键，对应 Dify
	 * {@code handles[0]}）；为空时 IF 别名不落任何目标。
	 * @param node 内部形状的节点
	 * @param declaredKeys 该节点的声明键列表
	 * @return 规范化名称 → 声明键；{@code node} 为 {@code null} 或没有可命名的臂时返回空映射
	 */
	public static Map<String, String> nameAliases(Map<String, Object> node, List<String> declaredKeys) {
		if (node == null) {
			return Map.of();
		}
		Map<String, Object> nodeParam = nodeParamOf(node);
		AdminNodeTypes type = nodeType(node);
		boolean isBranch = type != null && type.branchNode();
		// 每个名字先收进"命中的目标集合"，最后只保留恰好命中一个的
		Map<String, Set<String>> candidates = new LinkedHashMap<>();

		if (type == AdminNodeTypes.JUDGE) {
			for (String alias : ELSE_ALIASES) {
				add(candidates, alias, DEFAULT_BRANCH_ID);
			}
			// 非 default 分支恰好一个时，"if / then"不可能指别人；目标取声明键里的第一个
			if (nonDefaultBranchIds(node, nodeParam).size() == 1 && declaredKeys != null && !declaredKeys.isEmpty()) {
				for (String alias : IF_ALIASES) {
					add(candidates, alias, declaredKeys.get(0));
				}
			}
		}
		else if (type == AdminNodeTypes.CLASSIFIER) {
			for (Map<String, Object> condition : listOfMaps(nodeParam.get(CONDITIONS))) {
				String id = string(condition.get("id"));
				String subject = string(condition.get("subject"));
				if (id != null && !id.isEmpty() && subject != null && !subject.isEmpty()) {
					add(candidates, subject, id);
				}
			}
		}
		if (failBranch(nodeParam)) {
			// 只有非分支类型才声明 source：分支类型映射过去等于发明一条没人走的 handle
			if (!isBranch) {
				for (String alias : FAIL_BRANCH_SUCCESS_ALIASES) {
					add(candidates, alias, DEFAULT_KEY);
				}
			}
			for (String alias : FAIL_BRANCH_FAILURE_ALIASES) {
				add(candidates, alias, FAIL_KEY);
			}
		}

		Map<String, String> aliases = new LinkedHashMap<>();
		for (Map.Entry<String, Set<String>> entry : candidates.entrySet()) {
			if (entry.getValue().size() == 1) {
				aliases.put(entry.getKey(), entry.getValue().iterator().next());
			}
		}
		return aliases;
	}

	/**
	 * 是否"普通节点 + failBranch"：非分支类型且 {@code try_catch_config.strategy == "failBranch"}。
	 * <p>
	 * 这种节点只声明 {@code ["source", "fail"]} 两键，含义正好相反；名字认不出来时，"剩下来的那个臂"这种
	 * 消元法太危险，所以只有显式别名（或键名本身）才允许落到其中任何一个（对应 Dify {@code _is_plain_fail_branch}）。
	 * @param node 内部形状的节点
	 * @return 是普通 failBranch 节点返回 {@code true}
	 */
	public static boolean isPlainFailBranch(Map<String, Object> node) {
		if (node == null) {
			return false;
		}
		AdminNodeTypes type = nodeType(node);
		return (type == null || !type.branchNode()) && failBranch(nodeParamOf(node));
	}

	/**
	 * 把裸键限定成 admin 边上的 handle：默认键（{@link #DEFAULT_KEYS}，即空串或 {@code "source"}）直接用节点 id
	 * （admin 的边就是这样写的——{@code Judge_zMrH} 的默认出边 handle 就是它自己），其余的拼 {@code sourceId + "_" + key}。
	 * <p>
	 * {@code key} 为 {@code null} 时按默认键处理（Dify {@code _effective_handle} 把没写的 handle 兜成 {@code "source"}）。
	 * @param sourceId 边起点的节点 id
	 * @param key 裸键
	 * @return 限定后的 handle
	 */
	public static String qualify(String sourceId, String key) {
		Objects.requireNonNull(sourceId, "sourceId");
		if (key == null || DEFAULT_KEYS.contains(key)) {
			return sourceId;
		}
		return sourceId + "_" + key;
	}

	/**
	 * 把 Planner 可能带上节点 id 前缀的键折回裸键：以 {@code sourceId + "_"} 开头就去掉该前缀，否则原样返回。
	 * @param key Planner 写的键（如 {@code node4_true}）
	 * @param sourceId 该边的起点节点 id（如 {@code node4}）
	 * @return 裸键；{@code key} 或 {@code sourceId} 为 {@code null} 时原样返回 {@code key}
	 */
	public static String normalizePlannerKey(String key, String sourceId) {
		if (key == null || sourceId == null) {
			return key;
		}
		String prefix = sourceId + "_";
		return key.startsWith(prefix) ? key.substring(prefix.length()) : key;
	}

	// 把一个名字累计进"候选目标集合"：键是规范化之后的名字，值是它能落到的声明键集合
	private static void add(Map<String, Set<String>> candidates, String name, String target) {
		candidates.computeIfAbsent(canonName(name), key -> new LinkedHashSet<>()).add(target);
	}

	/**
	 * 规范化名字（对应 Dify {@code _canon_name}）：转小写后只保留字母数字，下划线也折掉。
	 * <p>
	 * 与 Dify 一致，逐<b>码位</b>判定并按<b>先转小写、再过滤</b>的顺序处理（小写的折叠与过滤有先后之分，
	 * 例如带点的字母小写后会拆成基础字母加组合音符，后者不是字母数字会被滤掉）。
	 */
	private static String canonName(String name) {
		if (name == null) {
			return "";
		}
		StringBuilder out = new StringBuilder();
		name.toLowerCase(Locale.ROOT).codePoints().filter(Character::isLetterOrDigit).forEach(out::appendCodePoint);
		return out.toString();
	}

	// 是否是分支类型（Judge / Classifier）；未知或缺失的类型码按非分支处理
	private static AdminNodeTypes nodeType(Map<String, Object> node) {
		return AdminNodeTypes.fromCode(typeOf(node)).orElse(null);
	}

	@SuppressWarnings("unchecked")
	private static String typeOf(Map<String, Object> node) {
		// 没有 data 或 data 里没有 type 的节点按"未知类型"处理：返回空串而不是 null。本方法只有一个调用方
		// nodeType()，它经 fromCode 取类型，而 fromCode 对 null 本来就返回空，所以这道保护在行为上是多余的；
		// 留着只是不让这里的正确性依赖 fromCode 对 null 的处理。这个类里没有按类型分派的 switch。
		String type = string(((Map<String, Object>) mapOf(node.get("data"))).get("type"));
		return type == null ? "" : type;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> nodeParamOf(Map<String, Object> node) {
		Map<String, Object> data = (Map<String, Object>) mapOf(node.get("data"));
		return mapOf(data.get("node_param"));
	}

	/** 是否设了 failBranch 出错策略（{@code node_param.try_catch_config.strategy}）。 */
	private static boolean failBranch(Map<String, Object> nodeParam) {
		return FAIL_BRANCH.equals(string(mapOf(nodeParam.get(TRY_CATCH_CONFIG)).get(STRATEGY)));
	}

	/** 分支的兜底臂是否存在（数组里有一条 {@code id == "default"}）。 */
	private static boolean declaresDefaultBranch(Map<String, Object> node, Map<String, Object> nodeParam) {
		for (Map<String, Object> entry : branchEntries(node, nodeParam)) {
			if (DEFAULT_BRANCH_ID.equals(string(entry.get("id")))) {
				return true;
			}
		}
		return false;
	}

	/** 非 default 的分支 id，按数组顺序；空的与缺失的 id 不算分支（拼不出可用的 handle）。 */
	private static List<String> nonDefaultBranchIds(Map<String, Object> node, Map<String, Object> nodeParam) {
		List<String> ids = new ArrayList<>();
		for (Map<String, Object> entry : branchEntries(node, nodeParam)) {
			String id = string(entry.get("id"));
			if (id != null && !id.isEmpty() && !DEFAULT_BRANCH_ID.equals(id)) {
				ids.add(id);
			}
		}
		return ids;
	}

	/** Judge 的分支写在 {@code branches[]}，Classifier 的写在 {@code conditions[]}；非分支类型返回空列表。 */
	private static List<Map<String, Object>> branchEntries(Map<String, Object> node, Map<String, Object> nodeParam) {
		AdminNodeTypes type = nodeType(node);
		if (type == AdminNodeTypes.JUDGE) {
			return listOfMaps(nodeParam.get(BRANCHES));
		}
		if (type == AdminNodeTypes.CLASSIFIER) {
			return listOfMaps(nodeParam.get(CONDITIONS));
		}
		return List.of();
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> listOfMaps(Object value) {
		if (value instanceof List<?> list) {
			List<Map<String, Object>> out = new ArrayList<>();
			for (Object item : list) {
				if (item instanceof Map<?, ?>) {
					out.add((Map<String, Object>) item);
				}
			}
			return out;
		}
		return List.of();
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> mapOf(Object value) {
		return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
	}

	private static String string(Object value) {
		return value instanceof String text ? text : null;
	}

}
