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

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogue.ToolCapabilityQuery;

/**
 * Dify {@code api/core/workflow/generator/tool_catalogue.py} 的逐函数移植（函数级行号见各方法 Javadoc，
 * 用控制者补充 A 实测的行号）。逐函数对应关系与<b>未移植清单</b>：
 *
 * <ul>
 * <li>已移植：{@code installed_tool_keys}(236-248)、{@code format_tool_catalogue}(251-283)、
 * {@code tool_entry_identifier}(286-289，落在 {@link ToolCatalogueEntry#toolEntryIdentifier()})、
 * {@code _tool_entry_key}(292-294，私有 {@code EntryKey})、{@code find_tool_entry}(297-312)、
 * {@code resolve_tool_entry}(315-339)、{@code find_tool_entry_in_text}(342-345)、
 * {@code _text_mentions_entry}(348-354)、{@code text_mentions_tool_identifier}(357-373)、
 * {@code select_tool_candidates}(376-430)、{@code select_legacy_fallback_selection}(433-454)、
 * {@code select_legacy_fallback_tools}(457-468)、{@code _find_explicit_tool_keys}(471-481)、
 * {@code _find_current_graph_tool_keys}(484-505)、{@code tool_capability_text}(508-516)、
 * {@code score_tool_relevance}(519-572)、{@code _rank_tools_for_query}(575-595)、
 * {@code _normalize_search_text}(598-600)、{@code _search_tokens}(603-606)、
 * {@code _fuzzy_ratio}(609-617)、{@code format_tool_builder_context}(620-688)；常量与停用词(42-71)逐字。</li>
 * <li><b>未移植</b>：{@code build_tool_catalogue}(126-233)、{@code _provider_capability}(691-699)、
 * {@code _i18n_text}(702-706)、{@code _tool_description}(709-714)——依赖 Dify 的 provider 框架
 * （{@code ToolManager}、builtin/plugin controller、plugin daemon），本模块没有那套设施；条目由宿主
 * （admin 的工具目录）直接以 {@link ToolCatalogueEntry} 提供。</li>
 * </ul>
 *
 * <p>
 * <b>移植差异（控制者补充 C，逐条记档）</b>：
 * <ol>
 * <li>Python {@code str.casefold()} → {@code toLowerCase(Locale.ROOT)}：绝大多数输入等价，但 casefold 对
 * ß→ss、İ/i 等有额外折叠，本移植不做那层。</li>
 * <li>{@code unicodedata.normalize("NFKC")} → {@code Normalizer.normalize(Form.NFKC)}（等价）。正则
 * {@code [^\W_]}（Unicode 字母数字但排除下划线）在 Java 里用 {@code [\p{IsAlphabetic}\p{Nd}]} 近似：
 * Python 的 {@code \w} 覆盖全部 Unicode 字母/数字/下划线（含 Nl、No 等数字形式），Java 近似略窄；标识符
 * 左右边界的 {@code \w} 同样按 {@code [\p{IsAlphabetic}\p{Nd}_]} 近似。</li>
 * <li>驼峰边界 {@code (?<=[a-z0-9])(?=[A-Z])} Java 正则原生支持，逐字照抄。</li>
 * <li>{@code difflib.SequenceMatcher} 的移植见 {@link SequenceMatcher}——Python 不是最优匹配（先最长块
 * 再两侧递归），不能用 LCS。</li>
 * </ol>
 *
 * <p>
 * 其他如实记录的小差异：字符串长度/下标一律按 UTF-16 code unit（Python 按 Unicode 码点），仅在截断处
 * （描述 120 / 详情 160 / 模糊文本 160）按码点修正；字符串排序按 UTF-16；{@code str.strip()} 用 Java
 * {@code strip()}（Unicode 空白，NBSP 细节略异）；{@code re.escape} 用 {@link Pattern#quote}；
 * {@code re.IGNORECASE} 对应 {@code CASE_INSENSITIVE | UNICODE_CASE}；Python truthiness 由
 * {@link #truthy} 仿制；非字符串参数值的字符串化按 {@code String.valueOf}（Python {@code str(None)}
 * 为 {@code "None"}）；JSON 输出为对齐上游 {@code json.dumps(..., ensure_ascii=False)} 的两种分隔符
 * 风格自写了 {@link #pyJson}（紧凑与默认空格两式），非 ASCII 原样输出（admin 身份里有中文）。
 */
public final class ToolCatalogue {

	/** 上游 {@code _MAX_PROMPT_TOOLS = 80}（tool_catalogue.py:42）。 */
	public static final int MAX_PROMPT_TOOLS = 80;

	/** 上游 {@code DIRECT_TOOL_INJECTION_LIMIT = 24}（tool_catalogue.py:43）。 */
	public static final int DIRECT_TOOL_INJECTION_LIMIT = 24;

	/** 上游 {@code MAX_ROUTED_TOOL_CANDIDATES = 16}（tool_catalogue.py:44）。 */
	public static final int MAX_ROUTED_TOOL_CANDIDATES = 16;

	/** 上游 {@code MAX_ROUTED_TOOLS_PER_QUERY = 3}（tool_catalogue.py:45）。 */
	public static final int MAX_ROUTED_TOOLS_PER_QUERY = 3;

	/** 上游 {@code MAX_ROUTED_TOOLS_PER_PROVIDER = 4}（tool_catalogue.py:46）。 */
	public static final int MAX_ROUTED_TOOLS_PER_PROVIDER = 4;

	/** 上游 {@code _MAX_FUZZY_TEXT_LENGTH = 160}（tool_catalogue.py:48）。 */
	private static final int MAX_FUZZY_TEXT_LENGTH = 160;

	/** 上游 {@code _MIN_NAME_FUZZY_RATIO = 0.72}（tool_catalogue.py:49）。 */
	private static final double MIN_NAME_FUZZY_RATIO = 0.72;

	/** 上游 {@code _TOKEN_PATTERN = r"[^\W_]+"}（:50）的 Java 近似，见类 Javadoc 差异 2。 */
	private static final Pattern TOKEN_PATTERN = Pattern.compile("[\\p{IsAlphabetic}\\p{Nd}]+");

	/** 上游 {@code _CAMEL_BOUNDARY_PATTERN}（:51）逐字。 */
	private static final Pattern CAMEL_BOUNDARY_PATTERN = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])");

	/**
	 * 上游 {@code _TOOL_IDENTIFIER_LEFT_BOUNDARY = r"(?<![\w/.:@-])"}（:52）——{@code \w} 按
	 * {@code [\p{IsAlphabetic}\p{Nd}_]} 近似（类 Javadoc 差异 2）。
	 */
	private static final String TOOL_IDENTIFIER_LEFT_BOUNDARY = "(?<![\\p{IsAlphabetic}\\p{Nd}_/.:@-])";

	/**
	 * 上游 {@code _TOOL_IDENTIFIER_RIGHT_BOUNDARY = r"(?![\w/@-]|[.:][\w])"}（:53）。注意
	 * {@code [.:][\w]} 有义：{@code provider/tool} 后面跟 {@code .x} / {@code :x} 不算命中，上游有测试
	 * 钉住，勿简化成 {@code (?![\w/@-])}（控制者补充 B.1）。
	 */
	private static final String TOOL_IDENTIFIER_RIGHT_BOUNDARY = "(?![\\p{IsAlphabetic}\\p{Nd}_/@-]|[.:][\\p{IsAlphabetic}\\p{Nd}_])";

	/** 上游 {@code _QUERY_STOP_WORDS}（:54-71）逐字（上游 14 个，控制者补充 A 写"13 个"以源为准）。 */
	private static final Set<String> QUERY_STOP_WORDS = Set.of("a", "an", "and", "for", "from", "in", "of", "on", "or",
			"the", "to", "tool", "using", "with");

	private ToolCatalogue() {
	}

	/** 上游 {@code ToolCapabilityQuery}（tool_catalogue.py:101-103）。 */
	public record ToolCapabilityQuery(String capability, List<String> keywords) {
	}

	/** 上游 {@code _tool_entry_key}（:292-294）：provider type 是原生身份的一部分。 */
	private record EntryKey(String providerName, String toolName, String providerType) {
	}

	private static EntryKey entryKey(ToolCatalogueEntry entry) {
		return new EntryKey(entry.providerName(), entry.toolName(), entry.providerType());
	}

	// ── 已安装键（tool_catalogue.py:236-248） ────────────────────────────────

	/**
	 * 上游 {@code installed_tool_keys}：校验器用的已安装键集合。键只用 {@code provider/tool} 显示身份
	 * （上游是 {@code (provider_name, tool_name)} 二元组，<b>不带 provider_type</b>，控制者补充 B.2——与
	 * {@code _tool_entry_key} 三元组是两套键，勿混）；{@code mcp:} 前缀规则与
	 * {@link ToolCatalogueEntry#toolEntryIdentifier()} 一致。
	 */
	public static Set<String> installedToolKeys(List<ToolCatalogueEntry> entries) {
		Set<String> keys = new LinkedHashSet<>();
		for (ToolCatalogueEntry entry : entries) {
			keys.add(entry.toolEntryIdentifier());
		}
		return keys;
	}

	// ── 目录渲染（tool_catalogue.py:251-283） ────────────────────────────────

	/**
	 * 上游 {@code format_tool_catalogue}：给提示词的紧凑多行目录；空目录返回空串。{@code maxTools} 传
	 * {@code null} 表示不截断（路由调用方传已选集合），传 {@link #MAX_PROMPT_TOOLS} 即上游默认值。
	 */
	public static String formatToolCatalogue(List<ToolCatalogueEntry> entries, Integer maxTools) {
		if (entries.isEmpty()) {
			return "";
		}
		List<String> lines = new ArrayList<>();
		int limit = maxTools == null ? entries.size() : Math.min(maxTools, entries.size());
		for (ToolCatalogueEntry entry : entries.subList(0, limit)) {
			String desc = orEmpty(entry.description()).replace("\n", " ").strip();
			if (desc.length() > 120) {
				desc = truncateByCodePoints(desc, 117) + "...";
			}
			String line = "- " + entry.toolEntryIdentifier();
			if (!entry.toolLabel().isEmpty() && !entry.toolLabel().equals(entry.toolName())) {
				line += " (" + entry.toolLabel() + ")";
			}
			// provider 名里常含斜杠（如 langgenius/google/google）；身份字段显式 JSON 引号化，
			// 消除"按最后一个斜杠切"的歧义（ensure_ascii=False，中文原样）。
			String identityFields = " [provider_id=" + pyJson(entry.providerName(), false)
					+ "; tool_name=" + pyJson(entry.toolName(), false);
			if ("api".equals(entry.providerType()) || "mcp".equals(entry.providerType())) {
				identityFields += "; provider_type=" + pyJson(entry.providerType(), false);
			}
			line += identityFields + "]";
			if (!desc.isEmpty()) {
				line += " — " + desc;
			}
			lines.add(line);
		}
		return String.join("\n", lines);
	}

	// ── 身份解析（tool_catalogue.py:292-373） ────────────────────────────────

	/**
	 * 上游 {@code find_tool_entry}（:297-312）：精确原生身份；不带类型的旧式查法必须无歧义才命中。
	 * 显式 provider type 绝不回退到别的类型；未知或歧义身份返回空，绝不按目录顺序挑一个。
	 */
	public static Optional<ToolCatalogueEntry> findToolEntry(List<ToolCatalogueEntry> entries, String providerName,
			String toolName, String providerType) {
		String provider = providerName.strip();
		String name = toolName.strip();
		List<ToolCatalogueEntry> matches = new ArrayList<>();
		for (ToolCatalogueEntry entry : entries) {
			if (entry.providerName().equals(provider) && entry.toolName().equals(name)
					&& (providerType == null || entry.providerType().equals(providerType))) {
				matches.add(entry);
			}
		}
		if (matches.isEmpty()) {
			return Optional.empty();
		}
		Set<EntryKey> keys = new HashSet<>();
		for (ToolCatalogueEntry entry : matches) {
			keys.add(entryKey(entry));
		}
		return keys.size() == 1 ? Optional.of(matches.get(0)) : Optional.empty();
	}

	/**
	 * 上游 {@code resolve_tool_entry}（:315-339）：显式选择器优先；缺类型的旧式选择器允许精确文本标识符。
	 * 显式类型或已安装的歧义对即使无匹配也是权威——散文绝不替它们换一个 provider type。类型必须是
	 * 非空字符串；{@code null} 是畸形而非省略。身份串在查找与歧义判定前都归一化（strip）。
	 */
	public static Optional<ToolCatalogueEntry> resolveToolEntry(List<ToolCatalogueEntry> entries,
			Map<String, Object> selector, String purpose) {
		if (selector != null) {
			// Python: str(selector.get("provider_id") or selector.get("provider_name") or "").strip()
			String provider = pythonStr(firstTruthy(selector.get("provider_id"), selector.get("provider_name")))
					.strip();
			String name = pythonStr(firstTruthy(selector.get("tool_name"))).strip();
			boolean hasType = selector.containsKey("provider_type");
			Object rawType = selector.get("provider_type");
			if (hasType && (!(rawType instanceof String string) || string.strip().isEmpty())) {
				return Optional.empty();
			}
			String providerType = rawType instanceof String string ? string.strip() : null;
			Optional<ToolCatalogueEntry> entry = findToolEntry(entries, provider, name, providerType);
			if (entry.isPresent() || hasType) {
				return entry;
			}
			for (ToolCatalogueEntry candidate : entries) {
				if (candidate.providerName().equals(provider) && candidate.toolName().equals(name)) {
					return Optional.empty();
				}
			}
		}
		return findToolEntryInText(entries, purpose);
	}

	/** 上游 {@code find_tool_entry_in_text}（:342-345）：解析文中提到的一个原生身份，拒绝对歧义的旧式显示 ID。 */
	public static Optional<ToolCatalogueEntry> findToolEntryInText(List<ToolCatalogueEntry> entries, String text) {
		List<ToolCatalogueEntry> matches = new ArrayList<>();
		for (ToolCatalogueEntry entry : entries) {
			if (textMentionsEntry(text, entry, false)) {
				matches.add(entry);
			}
		}
		if (matches.isEmpty()) {
			return Optional.empty();
		}
		Set<EntryKey> keys = new HashSet<>();
		for (ToolCatalogueEntry entry : matches) {
			keys.add(entryKey(entry));
		}
		return keys.size() == 1 ? Optional.of(matches.get(0)) : Optional.empty();
	}

	/** 上游 {@code _text_mentions_entry}（:348-354）：接受 MCP 命名空间 ID 与旧式裸提及，不猜 provider type。 */
	private static boolean textMentionsEntry(String text, ToolCatalogueEntry entry, boolean ignoreCase) {
		String provider = "mcp".equals(entry.providerType()) ? "mcp:" + entry.providerName() : entry.providerName();
		return textMentionsToolIdentifier(text, provider, entry.toolName(), ignoreCase)
				|| ("mcp".equals(entry.providerType())
						&& textMentionsToolIdentifier(text, entry.providerName(), entry.toolName(), ignoreCase));
	}

	/**
	 * 上游 {@code text_mentions_tool_identifier}（:357-373）：文本是否包含完整 {@code provider/tool}
	 * 标识符。左右边界正则逐字照搬（右边界 {@code [.:][\w]} 的语义见常量 Javadoc）；{@code re.escape}
	 * 用 {@link Pattern#quote} 等价替代。
	 */
	public static boolean textMentionsToolIdentifier(String text, String providerName, String toolName,
			boolean ignoreCase) {
		String identifier = providerName + "/" + toolName;
		int flags = ignoreCase ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0;
		return Pattern.compile(TOOL_IDENTIFIER_LEFT_BOUNDARY + Pattern.quote(identifier)
				+ TOOL_IDENTIFIER_RIGHT_BOUNDARY, flags).matcher(text).find();
	}

	// ── 路由选择（tool_catalogue.py:376-468） ────────────────────────────────

	/**
	 * 上游 {@code select_tool_candidates}（:376-430）：从完整清单选一个小而确定的提示词目录。请求里的精确
	 * 标识符与既有 refine 图中的工具先钉住；路由候选按 capability 各自独立排序，再在全局与每 provider
	 * 多样性上限内合并。三个上限各自独立：每查询 3、每 provider 4、全局 16；<b>pin 的工具永远不被上限
	 * 丢掉</b>；{@code queries[:5]} 只取前五条（控制者补充 B.4）。
	 */
	public static ToolCandidateSelection selectToolCandidates(List<ToolCatalogueEntry> entries,
			List<ToolCapabilityQuery> queries, String explicitText, Map<String, Object> currentGraph) {
		Set<EntryKey> pinnedKeys = new HashSet<>(findExplicitToolKeys(entries, explicitText));
		pinnedKeys.addAll(findCurrentGraphToolKeys(entries, currentGraph));
		Map<EntryKey, ToolCatalogueEntry> entriesByKey = new HashMap<>();
		for (ToolCatalogueEntry entry : entries) {
			entriesByKey.put(entryKey(entry), entry);
		}
		List<ToolCatalogueEntry> pinned = new ArrayList<>();
		for (ToolCatalogueEntry entry : entries) {
			if (pinnedKeys.contains(entryKey(entry))) {
				pinned.add(entry);
			}
		}

		Map<EntryKey, Double> candidateScores = new HashMap<>();
		List<String> unmatchedQueries = new ArrayList<>();
		for (ToolCapabilityQuery query : queries.subList(0, Math.min(5, queries.size()))) {
			List<Object[]> ranked = rankToolsForQuery(entries, query);
			List<Object[]> confident = new ArrayList<>();
			for (Object[] item : ranked) {
				if ((Boolean) item[2]) {
					confident.add(new Object[] { item[0], item[1] });
				}
			}
			if (confident.isEmpty()) {
				String capability = query.capability() == null ? "" : query.capability().strip();
				if (!capability.isEmpty()) {
					unmatchedQueries.add(capability);
				}
				continue;
			}
			int perQuery = Math.min(MAX_ROUTED_TOOLS_PER_QUERY, confident.size());
			for (int i = 0; i < perQuery; i++) {
				EntryKey key = entryKey((ToolCatalogueEntry) confident.get(i)[1]);
				double score = (Double) confident.get(i)[0];
				candidateScores.merge(key, score, Math::max);
			}
		}

		List<EntryKey> rankedKeys = new ArrayList<>(candidateScores.keySet());
		rankedKeys.sort((x, y) -> {
			int c = Double.compare(candidateScores.get(y), candidateScores.get(x));
			if (c != 0) {
				return c;
			}
			c = x.providerName().compareTo(y.providerName());
			if (c != 0) {
				return c;
			}
			c = x.toolName().compareTo(y.toolName());
			if (c != 0) {
				return c;
			}
			return x.providerType().compareTo(y.providerType());
		});
		Map<String, Integer> providerCounts = new HashMap<>();
		List<ToolCatalogueEntry> routed = new ArrayList<>();
		for (EntryKey key : rankedKeys) {
			if (pinnedKeys.contains(key)) {
				continue;
			}
			String providerName = key.providerName();
			if (providerCounts.getOrDefault(providerName, 0) >= MAX_ROUTED_TOOLS_PER_PROVIDER) {
				continue;
			}
			routed.add(entriesByKey.get(key));
			providerCounts.merge(providerName, 1, Integer::sum);
			if (routed.size() >= MAX_ROUTED_TOOL_CANDIDATES) {
				break;
			}
		}

		List<ToolCatalogueEntry> selected = new ArrayList<>(pinned);
		selected.addAll(routed);
		return new ToolCandidateSelection(List.copyOf(selected), List.copyOf(unmatchedQueries), pinned.size());
	}

	/** 上游 {@code select_legacy_fallback_selection}（:433-454）：保住 pin，并暴露被 legacy 回退丢掉的工具。 */
	public static LegacyToolFallbackSelection selectLegacyFallbackSelection(List<ToolCatalogueEntry> entries,
			String explicitText, Map<String, Object> currentGraph) {
		List<ToolCatalogueEntry> pinned = selectToolCandidates(entries, List.of(), explicitText, currentGraph).entries();
		Set<EntryKey> pinnedKeys = new HashSet<>();
		for (ToolCatalogueEntry entry : pinned) {
			pinnedKeys.add(entryKey(entry));
		}
		int regularLimit = Math.max(0, MAX_PROMPT_TOOLS - pinned.size());
		List<ToolCatalogueEntry> regular = new ArrayList<>();
		for (ToolCatalogueEntry entry : entries) {
			if (!pinnedKeys.contains(entryKey(entry))) {
				regular.add(entry);
			}
		}
		int head = Math.min(regularLimit, regular.size());
		List<ToolCatalogueEntry> selected = new ArrayList<>(pinned);
		selected.addAll(regular.subList(0, head));
		return new LegacyToolFallbackSelection(List.copyOf(selected), List.copyOf(regular.subList(head, regular.size())),
				pinned.size(), MAX_PROMPT_TOOLS);
	}

	/** 上游 {@code select_legacy_fallback_tools}（:457-468）：只取 {@code select_legacy_fallback_selection} 的 entries。 */
	public static List<ToolCatalogueEntry> selectLegacyFallbackTools(List<ToolCatalogueEntry> entries,
			String explicitText, Map<String, Object> currentGraph) {
		return selectLegacyFallbackSelection(entries, explicitText, currentGraph).entries();
	}

	/** 上游 {@code _find_explicit_tool_keys}（:471-481）。 */
	private static Set<EntryKey> findExplicitToolKeys(List<ToolCatalogueEntry> entries, String text) {
		if (text.strip().isEmpty()) {
			return Set.of();
		}
		Set<EntryKey> keys = new HashSet<>();
		for (ToolCatalogueEntry entry : entries) {
			if (textMentionsEntry(text, entry, true)) {
				keys.add(entryKey(entry));
			}
		}
		return keys;
	}

	/**
	 * 上游 {@code _find_current_graph_tool_keys}（:484-505）。{@code current_graph} 节点按 admin 内部形状
	 * 读 {@code data.provider_id} / {@code data.provider_name} / {@code data.tool_name} /
	 * {@code data.provider_type}（上游键相同；{@code provider_type} 缺省兜底 {@code "builtin"}，且第三元
	 * 不 strip，与源一致）。
	 */
	private static Set<EntryKey> findCurrentGraphToolKeys(List<ToolCatalogueEntry> entries,
			Map<String, Object> currentGraph) {
		if (currentGraph == null || currentGraph.isEmpty()) {
			return Set.of();
		}
		Set<EntryKey> installed = new HashSet<>();
		for (ToolCatalogueEntry entry : entries) {
			installed.add(entryKey(entry));
		}
		Set<EntryKey> keys = new HashSet<>();
		if (currentGraph.get("nodes") instanceof List<?> nodes) {
			for (Object object : nodes) {
				if (!(object instanceof Map<?, ?> node)) {
					continue;
				}
				if (!(node.get("data") instanceof Map<?, ?> data) || !"tool".equals(data.get("type"))) {
					continue;
				}
				EntryKey key = new EntryKey(
						pythonStr(firstTruthy(data.get("provider_id"), data.get("provider_name"))).strip(),
						pythonStr(firstTruthy(data.get("tool_name"))).strip(),
						pythonStr(firstTruthy(data.get("provider_type"), "builtin")));
				if (installed.contains(key)) {
					keys.add(key);
				}
			}
		}
		return keys;
	}

	// ── 能力评分（tool_catalogue.py:508-617） ────────────────────────────────

	/** 上游 {@code tool_capability_text}（:508-516）：provider 的 label、description、tags 拼成一段检索文本。 */
	public static String toolCapabilityText(ToolCatalogueEntry entry) {
		List<String> parts = new ArrayList<>();
		parts.add(entry.providerLabel());
		parts.add(entry.providerDescription());
		for (String tag : entry.providerTags()) {
			parts.add(tag);
		}
		return String.join(" ", parts).strip();
	}

	/**
	 * 上游 {@code score_tool_relevance}（:519-572）：自由文本查询对一个工具打分，返回
	 * {@code {score, confident ? 1 : 0}}。provider 能力元数据权重最低且拿不到短语加成——它描述整个
	 * provider 而非这个工具。
	 */
	public static double[] scoreToolRelevance(String queryText, String providerName, String toolName, String label,
			String description, String capability) {
		String queryNormalized = normalizeSearchText(queryText);
		Set<String> queryTokens = searchTokens(queryText);
		String identifier = providerName + "/" + toolName;
		int nameOverlap = overlapSize(queryTokens, searchTokens(providerName + " " + toolName));
		int labelOverlap = overlapSize(queryTokens, searchTokens(label));
		int descriptionOverlap = overlapSize(queryTokens, searchTokens(description));
		int capabilityOverlap = overlapSize(queryTokens, searchTokens(capability));

		String normalizedName = normalizeSearchText(toolName);
		String normalizedLabel = normalizeSearchText(label);
		double phraseBonus = 0.0;
		if (!queryNormalized.isEmpty() && normalizeSearchText(identifier).contains(queryNormalized)) {
			phraseBonus = 8.0;
		}
		else if (!queryNormalized.isEmpty() && normalizedLabel.contains(queryNormalized)) {
			phraseBonus = 6.0;
		}
		else if (!queryNormalized.isEmpty() && normalizeSearchText(description).contains(queryNormalized)) {
			phraseBonus = 2.0;
		}

		double fuzzyRatio = Math.max(fuzzyRatio(queryNormalized, normalizedName),
				fuzzyRatio(queryNormalized, normalizedLabel));
		double score = phraseBonus + nameOverlap * 5.0 + labelOverlap * 3.0 + descriptionOverlap
				+ capabilityOverlap * 0.5 + fuzzyRatio;
		boolean confident = nameOverlap > 0 || labelOverlap > 0 || descriptionOverlap > 0 || capabilityOverlap > 0
				|| fuzzyRatio >= MIN_NAME_FUZZY_RATIO;
		return new double[] { score, confident ? 1.0 : 0.0 };
	}

	/** 上游 {@code _rank_tools_for_query}（:575-595）。 */
	private static List<Object[]> rankToolsForQuery(List<ToolCatalogueEntry> entries, ToolCapabilityQuery query) {
		String capability = query.capability() == null ? "" : query.capability().strip();
		List<String> keywords = new ArrayList<>();
		if (query.keywords() != null) {
			for (String keyword : query.keywords()) {
				String stripped = keyword == null ? "" : keyword.strip();
				if (!stripped.isEmpty()) {
					keywords.add(stripped);
				}
			}
		}
		List<String> queryParts = new ArrayList<>();
		queryParts.add(capability);
		queryParts.addAll(keywords);
		String queryText = String.join(" ", queryParts).strip();
		List<Object[]> ranked = new ArrayList<>();

		for (ToolCatalogueEntry entry : entries) {
			double[] scored = scoreToolRelevance(queryText, entry.providerName(), entry.toolName(),
					entry.toolLabel(), entry.description(), toolCapabilityText(entry));
			ranked.add(new Object[] { scored[0], entry, scored[1] == 1.0 });
		}

		ranked.sort((x, y) -> {
			int c = Double.compare((Double) y[0], (Double) x[0]);
			if (c != 0) {
				return c;
			}
			ToolCatalogueEntry ex = (ToolCatalogueEntry) x[1];
			ToolCatalogueEntry ey = (ToolCatalogueEntry) y[1];
			c = ex.providerName().compareTo(ey.providerName());
			if (c != 0) {
				return c;
			}
			return ex.toolName().compareTo(ey.toolName());
		});
		return ranked;
	}

	/**
	 * 上游 {@code _normalize_search_text}（:598-600）：NFKC（等价）→ 驼峰拆分 → {@code _}/{@code -} 转空格 →
	 * 取词 → 空格连接 → casefold（见类 Javadoc 差异 1：Java 用 {@code Locale.ROOT} 小写）。
	 */
	private static String normalizeSearchText(String text) {
		String nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC);
		String camelSpaced = CAMEL_BOUNDARY_PATTERN.matcher(nfkc).replaceAll(" ");
		String spaced = camelSpaced.replace("_", " ").replace("-", " ");
		List<String> tokens = new ArrayList<>();
		Matcher matcher = TOKEN_PATTERN.matcher(spaced);
		while (matcher.find()) {
			tokens.add(matcher.group());
		}
		return String.join(" ", tokens).toLowerCase(Locale.ROOT);
	}

	/** 上游 {@code _search_tokens}（:603-606）：长度大于 1（按码点，与源一致）且非停用词的 token 集合。 */
	private static Set<String> searchTokens(String text) {
		Set<String> tokens = new HashSet<>();
		for (String token : normalizeSearchText(text).split(" ")) {
			if (token.isEmpty()) {
				continue;
			}
			if (token.codePointCount(0, token.length()) > 1 && !QUERY_STOP_WORDS.contains(token)) {
				tokens.add(token);
			}
		}
		return tokens;
	}

	/** 上游 {@code _fuzzy_ratio}（:609-617）：任一侧为空返回 0.0；两侧各按码点截到 160 后做 SequenceMatcher。 */
	private static double fuzzyRatio(String query, String candidate) {
		if (query.isEmpty() || candidate.isEmpty()) {
			return 0.0;
		}
		return SequenceMatcher.ratio(truncateByCodePoints(query, MAX_FUZZY_TEXT_LENGTH),
				truncateByCodePoints(candidate, MAX_FUZZY_TEXT_LENGTH));
	}

	// ── 构建上下文（tool_catalogue.py:620-688） ──────────────────────────────

	/** 上游 {@code format_tool_builder_context}（:620-688）：单个工具的精确身份与参数契约。 */
	public static String formatToolBuilderContext(ToolCatalogueEntry entry) {
		Map<String, Object> identity = new LinkedHashMap<>();
		identity.put("provider_id", entry.providerName());
		identity.put("provider_name", entry.providerName());
		identity.put("provider_type", entry.providerType());
		identity.put("plugin_id", entry.pluginId());
		identity.put("plugin_unique_identifier", entry.pluginUniqueIdentifier());
		identity.put("tool_name", entry.toolName());
		identity.put("tool_label", entry.toolLabel().isEmpty() ? entry.toolName() : entry.toolLabel());
		List<String> lines = new ArrayList<>(List.of("# Selected installed tool", "",
				"Copy these identity fields EXACTLY; do not switch tools or invent identifiers:",
				pyJson(identity, true)));

		String description = orEmpty(entry.description()).replace("\n", " ").strip();
		if (!description.isEmpty()) {
			lines.add("");
			lines.add("Capability: " + description);
		}

		List<Map<String, Object>> parameters = entry.parameters() == null ? List.of() : entry.parameters();
		if (!parameters.isEmpty()) {
			lines.add("");
			lines.add("Parameters (form=llm -> tool_parameters; form=form -> tool_configurations):");
			for (Map<String, Object> parameter : parameters) {
				String name = pythonStr(firstTruthy(parameter.get("name"))).strip();
				if (name.isEmpty()) {
					continue;
				}
				String form = pythonStr(firstTruthy(parameter.get("form"), "llm"));
				String type = pythonStr(firstTruthy(parameter.get("type"), "string"));
				String requirement = truthy(parameter.get("required")) ? "required" : "optional";
				String detail = pythonStr(firstTruthy(parameter.get("llm_description"))).replace("\n", " ").strip();
				// Python: options = parameter.get("options") or []; 仅取 dict 项的 str(value)
				List<String> optionValues = new ArrayList<>();
				if (parameter.get("options") instanceof List<?> options) {
					for (Object option : options) {
						if (option instanceof Map<?, ?> optionMap) {
							optionValues.add(pythonStr(optionMap.get("value")));
						}
					}
				}
				List<String> suffixes = new ArrayList<>();
				if (!optionValues.isEmpty()) {
					suffixes.add("options=" + pyJson(optionValues, true));
				}
				if (parameter.get("default") != null) {
					suffixes.add("default=" + pyJson(parameter.get("default"), true));
				}
				if (!detail.isEmpty()) {
					suffixes.add(truncateByCodePoints(detail, 160));
				}
				String suffix = suffixes.isEmpty() ? "" : " — " + String.join("; ", suffixes);
				lines.add("- " + name + ": " + type + ", form=" + form + ", " + requirement + suffix);
			}
		}

		if (entry.hasInputSchema()) {
			lines.add("");
			lines.add("Declared MCP input schema:");
			lines.add(pyJson(entry.inputSchema(), false));
		}

		lines.add("");
		lines.add("Use upstream variables for required LLM parameters whenever possible. "
				+ "Keep declared defaults for form parameters and omit undeclared parameter names.");
		lines.add("");
		return String.join("\n", lines);
	}

	// ── 移植辅助 ─────────────────────────────────────────────────────────────

	/** Python {@code str(x)} 的等价（{@code str(None)} 为 {@code "None"} 的差异见类 Javadoc）。 */
	private static String pythonStr(Object value) {
		return value == null ? "" : value.toString();
	}

	/** Python {@code a or b or ""} 的真值链：返回首个 truthy 值，否则 {@code fallback}。 */
	private static Object firstTruthy(Object first, Object second) {
		return truthy(first) ? first : second;
	}

	/** Python {@code x or ""} 的真值链（无后续值时返回 {@code null}）。 */
	private static Object firstTruthy(Object first) {
		return truthy(first) ? first : null;
	}

	/** Python truthiness 仿制（控制者补充 C 未列，如实记录）：None/空串/false/零/空集合为假，其余为真。 */
	private static boolean truthy(Object value) {
		if (value == null) {
			return false;
		}
		if (value instanceof String string) {
			return !string.isEmpty();
		}
		if (value instanceof Boolean bool) {
			return bool;
		}
		if (value instanceof Number number) {
			return number.doubleValue() != 0.0;
		}
		if (value instanceof java.util.Collection<?> collection) {
			return !collection.isEmpty();
		}
		if (value instanceof Map<?, ?> map) {
			return !map.isEmpty();
		}
		return true;
	}

	private static String orEmpty(String value) {
		return value == null ? "" : value;
	}

	/** 按码点截断（Python {@code s[:n]}；UTF-16 长度差异见类 Javadoc）。 */
	private static String truncateByCodePoints(String text, int limit) {
		if (text.codePointCount(0, text.length()) <= limit) {
			return text;
		}
		return text.substring(0, text.offsetByCodePoints(0, limit));
	}

	private static int overlapSize(Set<String> left, Set<String> right) {
		int size = 0;
		for (String token : left) {
			if (right.contains(token)) {
				size++;
			}
		}
		return size;
	}

	/**
	 * Python {@code json.dumps(value, ensure_ascii=False)}（{@code compact=false}，分隔符 {@code ", "}/
	 * {@code ": "}）与 {@code separators=(",", ":")} 紧凑式（{@code compact=true}）的自写等价：非 ASCII
	 * 原样输出，字符串转义规则按 {@code json.encoder}（含 8 个短转义与 backslash-u00xx 小写十六进制）。
	 * 数字直接 {@code String.valueOf}（与 Python repr 在浮点记法上的细节差异见类 Javadoc）；其余类型按
	 * Python 语义拒绝（{@code TypeError} → {@link IllegalArgumentException}）。
	 */
	private static String pyJson(Object value, boolean compact) {
		StringBuilder sb = new StringBuilder();
		pyJsonTo(value, compact, sb);
		return sb.toString();
	}

	private static void pyJsonTo(Object value, boolean compact, StringBuilder sb) {
		if (value == null) {
			sb.append("null");
		}
		else if (value instanceof Boolean bool) {
			sb.append(bool ? "true" : "false");
		}
		else if (value instanceof Number) {
			sb.append(value);
		}
		else if (value instanceof String string) {
			pyJsonString(string, sb);
		}
		else if (value instanceof List<?> list) {
			sb.append('[');
			for (int i = 0; i < list.size(); i++) {
				if (i > 0) {
					sb.append(compact ? "," : ", ");
				}
				pyJsonTo(list.get(i), compact, sb);
			}
			sb.append(']');
		}
		else if (value instanceof Map<?, ?> map) {
			sb.append('{');
			boolean first = true;
			for (Map.Entry<?, ?> pair : map.entrySet()) {
				if (!first) {
					sb.append(compact ? "," : ", ");
				}
				first = false;
				pyJsonString(String.valueOf(pair.getKey()), sb);
				sb.append(compact ? ":" : ": ");
				pyJsonTo(pair.getValue(), compact, sb);
			}
			sb.append('}');
		}
		else {
			throw new IllegalArgumentException("pyJson: unsupported type " + value.getClass());
		}
	}

	private static void pyJsonString(String string, StringBuilder sb) {
		sb.append('"');
		for (int i = 0; i < string.length(); i++) {
			char c = string.charAt(i);
			switch (c) {
				case '"' -> sb.append("\\\"");
				case '\\' -> sb.append("\\\\");
				case '\b' -> sb.append("\\b");
				case '\f' -> sb.append("\\f");
				case '\n' -> sb.append("\\n");
				case '\r' -> sb.append("\\r");
				case '\t' -> sb.append("\\t");
				default -> {
					if (c < 0x20) {
						sb.append(String.format("\\u%04x", (int) c));
					}
					else {
						sb.append(c);
					}
				}
			}
		}
		sb.append('"');
	}

}
