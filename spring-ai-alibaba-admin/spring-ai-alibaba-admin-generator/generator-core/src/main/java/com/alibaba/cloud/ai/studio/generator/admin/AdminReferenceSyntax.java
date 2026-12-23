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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * admin 工作流的变量引用语法 {@code ${表达式}}：解析、收割、改写、排序（生成器侧的静态规则，无状态）。
 *
 * <p>
 * admin 用 {@code ${root.variable}} 引用别处的值：模板文本（{@code prompt_content}、{@code output} 等）里可以夹任意多条，
 * {@code value_from = "refer"} 的 {@code value} 则整条就是一条表达式——运行时先按整条表达式查变量表，查不到再当 OGNL 路径
 * 取值（admin {@code VariableUtils#getValueFromContext}）。{@link #EXPRESSION} 与 admin 在文本里找表达式的
 * {@code VAR_EXPR_PATTERN} <b>逐字一致</b>：从美元符号加左花括号起，到其后第一个右花括号止，中间什么都收。所以"认出这是一条
 * 引用"与"认出它引用的是谁"是两步：前者靠正则，后者靠 {@link #parse}；拆不出根与变量的（{@code ${}}、只有根没有键）不算引用。
 *
 * <p>
 * 本类移植自 Dify 的 {@code runner.py}：收割对应 {@code _collect_refs_in_data}，排序对应 {@code _ordered_refs}，改写变量名
 * 对应 {@code _rewrite_variable_reference_in_data}，改写节点 id 对应 {@code _rewrite_refs_in_data} /
 * {@code _rewrite_var_ref}。移植时有两处<b>有意的差别</b>：
 * <ol>
 * <li><b>改写返回新的 JSON 树，不动入参</b>：{@code Map} / {@code List} 逐层复制。Dify 那几条路径是原地改
 * （{@code value[key] = ...}）；Java 侧的调用方常常拿着不可变集合（解析产物、{@code Map.of}），原地改会抛
 * {@code UnsupportedOperationException}，而且"顺手改掉调用方手里的树"本身也不利于排查。</li>
 * <li><b>收割只有两条来源</b>（见 {@link #collect}）。Dify 还收 dict 里的选择器字段、以及"元素全是字符串的 2 / 3 元
 * 列表"——那是 Dify 双花括号占位符与值选择器并存才有的产物；admin 侧的引用一律写成 {@code ${…}}，设计文档 §9.6 把它们
 * 列为不移植。随之而来的 {@code allow_selector} / {@code target_is_llm} 两道闸门在这里也不存在。</li>
 * </ol>
 *
 * <p>
 * 数据库里这条语法的真实形态（28 份样例、34 个不同表达式）：31 个是 {@code root.variable}，3 个是
 * {@code VariableHandle_crKi.[output]} 这样的 {@code root.[key]}——容器 {@code output_params[].value} 里的 OGNL 列表投影
 * （admin 把方括号换成花括号后求值），所以 {@link Ref#projected()} 不是为边角情况留的。
 *
 * <p>
 * 本类只陈述引用语法的事实，不含流程控制；正确性由计划 3·任务 3 的单测逐条固定。
 *
 * @see admin VariableUtils#VAR_EXPR_PATTERN（spring-ai-alibaba-admin-server-core/.../utils/common/VariableUtils.java:61）
 * @see Dify api/services/workflow_generation/runner.py：_ordered_refs（2325-2343）、_collect_refs_in_data（2421 起）、
 *     _rewrite_variable_reference_in_data（2346 起）、_rewrite_refs_in_data / _rewrite_var_ref（2832-2864）
 * @see docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md §9.3
 */
public final class AdminReferenceSyntax {

	/**
	 * 一条引用拆开后的三段。
	 * @param nodeId 根：来源节点 id，或 {@code sys} / {@code conversation} 这类命名空间
	 * @param variable 根之后的整段（带点的路径原样保留）；投影形式下是<b>去掉方括号后</b>的内容
	 * @param projected 变量是否以 {@code […]} 投影形式出现（如 {@code ${Child.[output]}}）
	 */
	public record Ref(String nodeId, String variable, boolean projected) {
	}

	/**
	 * {@code ${表达式}} 的匹配式，第 1 个捕获组是花括号里的内容（不含两侧定界符）。
	 * <p>
	 * 与 admin 的 {@code VAR_EXPR_PATTERN} <b>逐字一致</b>（{@code VariableUtils.java} 第 61 行）。两处必须用同一个式子：
	 * admin 运行时就是拿它在模板里找变量、找不到的替换成空串（{@code AbstractExecuteProcessor#replaceTemplateContent}），
	 * 生成器若比它宽或窄，就会漏报或误报一条实际跑不通的引用。
	 * @see admin VariableUtils#VAR_EXPR_PATTERN（第 61 行）
	 */
	public static final Pattern EXPRESSION = Pattern.compile("\\$\\{([^}]*)\\}");

	/** {@code value_from} 的取值之一：表示 {@code value} 是一条引用表达式（admin {@code ValueFromEnum.refer}）。 */
	private static final String REFER = "refer";

	/** admin 参数对象上"引用来源"与"值"两个键的名字。 */
	private static final String KEY_VALUE_FROM = "value_from";

	private static final String KEY_VALUE = "value";

	/** 恒定可解析的命名空间：{@code sys.query}、{@code sys.history_list} 由运行时提供，不需要任何节点声明。 */
	private static final String SYSTEM_NAMESPACE = "sys";

	/**
	 * {@link #orderedRefs} 的输出顺序：先 {@code nodeId}、再 {@code variable}，都是 {@code String.compareTo}（对应 Dify 对
	 * {@code (node_id, var)} 元组的 {@code sorted}）。最后拿 {@code projected} 兜底：同一对 {@code (nodeId, variable)} 的
	 * 投影与非投影写法是两条不同的 {@link Ref}，只按前两个键排不出先后，而 {@link TreeSet} 要求全序——少了这一项，
	 * 其中一条会被当成重复而丢掉。
	 */
	private static final Comparator<Ref> REF_ORDER = Comparator.comparing(Ref::nodeId)
		.thenComparing(Ref::variable)
		.thenComparing(Ref::projected);

	private AdminReferenceSyntax() {
	}

	/**
	 * 把花括号里的内容拆成三段。入参<b>不含</b>两侧的定界符——就是 {@link #EXPRESSION} 的第 1 个捕获组，如
	 * {@code Start_Rzdf.city}。
	 * <p>
	 * 根 = 到第一个 {@code .} 或 {@code [} 之前的整段；{@code variable} = 根之后的<b>整段</b>
	 * （{@code API_DQrL.content.title} → {@code content.title}；与 Dify 一样把点号后的整段交给声明判断，由那里只校验根、
	 * 深度留给运行时）。根后紧跟 {@code […]} 时是投影：样例里的写法是点号加方括号（{@code LLM_9V8G.[output]}），去掉分隔的
	 * 点号与这一对方括号并置 {@code projected = true}（→ {@code output}）；方括号直接贴着根的写法（{@code Child[output]}）
	 * 同样按投影处理。方括号后面还接着路径的写法（{@code a.[output].title}）把路径留在变量里（→ {@code output.title}），
	 * 与不带投影时"变量 = 根之后的整段"是同一条规则——更深一层的路径永远不会被"只写了方括号里那一段"的变量名命中。
	 * <p>
	 * 以下情况返回空，因为认不出"引用的是哪个变量"：没有键（{@code node}）、根为空（{@code .x}）、变量为空
	 * （{@code a.}、{@code a.[]}），以及 {@code null} 与空串。<b>不去空白</b>：admin 运行时按整条表达式原样查表，带空格的
	 * 表达式在运行时本来就解析不了；这里若悄悄修剪，等于替调用方"修好"了一条实际跑不通的引用——原样交出去，校验器才会报出来。
	 * @param expression 花括号里的内容
	 * @return 拆开的三段；认不出返回空
	 */
	public static Optional<Ref> parse(String expression) {
		if (expression == null || expression.isEmpty()) {
			return Optional.empty();
		}
		int split = firstSeparator(expression);
		if (split <= 0) {
			// 没有分隔符（无键），或第一个字符就是分隔符（根为空）
			return Optional.empty();
		}
		String root = expression.substring(0, split);
		String tail = expression.substring(split);
		boolean projected = false;
		if (tail.charAt(0) == '.') {
			tail = tail.substring(1);
		}
		if (!tail.isEmpty() && tail.charAt(0) == '[') {
			int close = tail.indexOf(']');
			if (close >= 0) {
				tail = tail.substring(1, close) + tail.substring(close + 1);
				projected = true;
			}
			// 没有闭合的方括号不是投影：原样留给 variable，让校验器把它报出来，而不是在这里吞掉
		}
		if (tail.isEmpty()) {
			return Optional.empty();
		}
		return Optional.of(new Ref(root, tail, projected));
	}

	/**
	 * 递归收割 {@code value} 里出现的全部引用，逐条追加进 {@code out}（去重与否由 {@code out} 自己决定）。只有两条来源：
	 * <ol>
	 * <li><b>字符串里的每一个 {@code ${…}}</b>：由 {@link #EXPRESSION} 认出，再交给 {@link #parse} 拆；拆不出的跳过
	 * （{@code ${}} 没有内容、{@code ${node}} 只有根没有键）。字符串里夹着的普通文本不影响，部分匹配照样收。任何键名下的
	 * 字符串都收、不看 {@code value_from}：运行时对所有模板文本一视同仁。</li>
	 * <li><b>{@code value_from = "refer"} 且 {@code value} 是不含 {@code "${}"} 的非空字符串</b>：整条 {@code value} 当作一条
	 * 表达式收割。这是 admin 里"裸写"的引用——运行时的 {@code getExpressionFromBracket} 对没带花括号的值原样返回，照样当
	 * 表达式求值。{@code value_from} 这道门不能省：{@code value_from = "input"} 的字面量里长得像路径的字符串不是引用。</li>
	 * </ol>
	 * 两条来源走的是同一个 {@link #parse}，所以这里收得到的，{@link #rewriteVariable} / {@link #rewriteId} 就都改得到。
	 * <p>
	 * <b>不收</b> Dify 的另外两种来源（dict 里的选择器字段、元素全是字符串的 2 / 3 元列表），理由见类注释。
	 * @param value JSON 树的任意子树（{@code Map} / {@code List} / 标量）；{@code null} 什么都不收
	 * @param out 收割结果的去向；只追加，不清空
	 */
	public static void collect(Object value, Set<Ref> out) {
		Objects.requireNonNull(out, "out");
		if (value instanceof String text) {
			Matcher matcher = EXPRESSION.matcher(text);
			while (matcher.find()) {
				parse(matcher.group(1)).ifPresent(out::add);
			}
		}
		else if (value instanceof Map<?, ?> map) {
			collectBareRefer(map, out);
			for (Object item : map.values()) {
				collect(item, out);
			}
		}
		else if (value instanceof List<?> list) {
			for (Object item : list) {
				collect(item, out);
			}
		}
	}

	/**
	 * 整张图里出现过的引用，去重后按确定顺序排出：先 {@code nodeId}、再 {@code variable}（{@code String.compareTo}）。只看
	 * 各节点的 {@code data}；{@code data} 缺失按空处理。对应 Dify 的 {@code _ordered_refs}。
	 * <p>
	 * 为什么要排序：收割本身是集合，但下游不能继承集合的迭代顺序——调和引用时会一边遍历一边改写声明，收集未解析引用时要
	 * 产出给用户看的错误列表，顺序一变结果就变。Dify 那边正是因为字符串元组的集合按 {@code PYTHONHASHSEED} 排序，同一次
	 * 修复才会在"干净通过"与"报未解析引用而中止"之间抛硬币。
	 * @param nodes 流水线内部形状的节点列表
	 * @return 去重、排好序的引用列表
	 */
	public static List<Ref> orderedRefs(List<Map<String, Object>> nodes) {
		Objects.requireNonNull(nodes, "nodes");
		Set<Ref> refs = new TreeSet<>(REF_ORDER);
		for (Map<String, Object> node : nodes) {
			collect(node.get("data"), refs);
		}
		return List.copyOf(refs);
	}

	/**
	 * 把对 {@code nodeId.oldVariable} 的引用改成 {@code nodeId.newVariable}，返回<b>新的</b> JSON 树，入参不动。
	 * <p>
	 * 只改"根相等<b>且</b>变量完全相等"的引用，与 Dify 的判定一致
	 * （{@code match.group(1) == node_id and match.group(2) == old_variable}）：{@code oldVariable = "output"} 时
	 * {@code ${LLM_x.output.title}} 不改——它的变量是 {@code output.title}，不相等。投影形式改写后保留方括号：
	 * {@code ${LLM_x.[output]}} → {@code ${LLM_x.[result]}}。
	 * <p>
	 * 字符串有两种写法，都要改得到：
	 * <ul>
	 * <li>带花括号的，如 {@code "前文 ${LLM_x.output} 后文"}：逐段处理其中的每一条表达式；</li>
	 * <li>{@code value_from = "refer"} 下的裸值，如 {@code "Start_x.output"}：整条字符串就是一条表达式，按同一条规则改
	 * ——{@link #collect} 把它当引用收，这里就得把它当引用改，两边的判定必须一致。</li>
	 * </ul>
	 * 复制规则：{@code Map} → 保持键序的 {@code LinkedHashMap}，{@code List} → {@code ArrayList}，标量与没改动的字符串原样
	 * 复用。
	 * @param value JSON 树的任意子树；{@code null} 原样返回
	 * @param nodeId 引用的根
	 * @param oldVariable 要被替换的变量（根之后的整段）
	 * @param newVariable 替换成的新变量
	 * @return 改写后的新树
	 */
	public static Object rewriteVariable(Object value, String nodeId, String oldVariable, String newVariable) {
		Objects.requireNonNull(nodeId, "nodeId");
		Objects.requireNonNull(oldVariable, "oldVariable");
		Objects.requireNonNull(newVariable, "newVariable");
		return rewrite(value, expression -> parse(expression)
			.filter(ref -> ref.nodeId().equals(nodeId) && ref.variable().equals(oldVariable))
			.map(ref -> render(nodeId, newVariable, ref.projected()))
			.orElse(null));
	}

	/**
	 * 把引用的根从 {@code oldId} 换成 {@code newId}，根之后的内容原样保留：{@code ${node2.output}}、投影写法
	 * {@code ${node2.[output]}}、以及 {@code value_from = "refer"} 的裸值 {@code "node2.output"} 都换，别的根
	 * （{@code ${node3.text}}）不动。返回新的 JSON 树，复制规则同 {@link #rewriteVariable}。
	 * <p>
	 * 对应 Dify 的 {@code _rewrite_refs_in_data} / {@code _rewrite_var_ref}：那边只换 id、把点号后的整段照抄，这里一样——
	 * 用 {@link #parse} 认出根，根之后的内容逐字保留，不重新拼表达式。只处理引用表达式——直接存放节点 id 的字段（Dify 的
	 * {@code _ID_FIELDS}）、边的两端与 {@code parentId} 不在本方法职责内，由调用方按设计文档 §9.2 一并改。
	 * @param value JSON 树的任意子树；{@code null} 原样返回
	 * @param oldId 旧的根
	 * @param newId 新的根
	 * @return 改写后的新树
	 */
	public static Object rewriteId(Object value, String oldId, String newId) {
		Objects.requireNonNull(oldId, "oldId");
		Objects.requireNonNull(newId, "newId");
		return rewrite(value, expression -> parse(expression)
			.filter(ref -> ref.nodeId().equals(oldId))
			// 根之后的内容逐字照抄，不重新拼：投影后面还带路径之类的少见写法不会被改样
			.map(ref -> newId + expression.substring(ref.nodeId().length()))
			.orElse(null));
	}

	/**
	 * 以 {@code nodeId} 为根的引用是否不依赖任何节点的声明、恒定可解析：只有 {@code sys} 命名空间
	 * （{@code sys.query}、{@code sys.history_list} 由运行时提供）。{@code conversation} 不算——它的每个 key 都得在
	 * {@code global_config.variable_config.conversation_params} 里声明过。
	 * @param nodeId 引用的根
	 * @return 恒定可解析返回 {@code true}
	 */
	public static boolean alwaysResolved(String nodeId) {
		return SYSTEM_NAMESPACE.equals(nodeId);
	}

	/** 一条表达式的改写规则：入参是花括号里的内容，返回改写后的内容；不需要改时返回 {@code null}，由调用方保留原文。 */
	@FunctionalInterface
	private interface ExpressionRewriter {

		String rewrite(String expression);

	}

	/** 第一个 {@code .} 或 {@code [} 的下标；都没有返回 -1。 */
	private static int firstSeparator(String expression) {
		int dot = expression.indexOf('.');
		int bracket = expression.indexOf('[');
		if (dot < 0) {
			return bracket;
		}
		if (bracket < 0) {
			return dot;
		}
		return Math.min(dot, bracket);
	}

	/** {@code map} 是 {@code value_from = "refer"} 且 {@code value} 为不含 {@code "${}"} 的非空字符串时，把 {@code value} 整条当表达式收割。 */
	private static void collectBareRefer(Map<?, ?> map, Set<Ref> out) {
		if (!isRefer(map) || !(map.get(KEY_VALUE) instanceof String bare)) {
			return;
		}
		if (!bare.isEmpty() && !bare.contains("${")) {
			parse(bare).ifPresent(out::add);
		}
	}

	private static boolean isRefer(Map<?, ?> map) {
		return REFER.equals(map.get(KEY_VALUE_FROM));
	}

	/**
	 * 遍历整棵树，对每条字符串按 {@code rewriter} 改写，沿途复制 {@code Map} / {@code List}。走进 {@code Map} 时认一下它是不是
	 * "引用参数"（{@code value_from = "refer"}）：是的话，它的 {@code value} 这一个字符串除了花括号写法，还要按裸表达式处理。
	 */
	private static Object rewrite(Object value, ExpressionRewriter rewriter) {
		if (value instanceof String text) {
			return rewriteText(text, false, rewriter);
		}
		if (value instanceof Map<?, ?> map) {
			boolean bareRefer = isRefer(map);
			Map<Object, Object> copy = new LinkedHashMap<>();
			for (Map.Entry<?, ?> entry : map.entrySet()) {
				Object item = entry.getValue();
				boolean bare = bareRefer && KEY_VALUE.equals(entry.getKey()) && item instanceof String;
				copy.put(entry.getKey(), bare ? rewriteText((String) item, true, rewriter) : rewrite(item, rewriter));
			}
			return copy;
		}
		if (value instanceof List<?> list) {
			List<Object> copy = new ArrayList<>(list.size());
			for (Object item : list) {
				copy.add(rewrite(item, rewriter));
			}
			return copy;
		}
		return value;
	}

	/**
	 * 改写一段字符串：先处理其中每一条带花括号的表达式；然后，若这段字符串是一条裸引用值（{@code bareRefer}），再把它整条
	 * 当表达式处理一次。"整条当表达式"与 {@link #collectBareRefer} 用同一个前提——不含 {@code "${}"}——所以收割与改写的判定一致。
	 */
	private static String rewriteText(String text, boolean bareRefer, ExpressionRewriter rewriter) {
		String rewritten = EXPRESSION.matcher(text).replaceAll(match -> {
			String replacement = rewriter.rewrite(match.group(1));
			return Matcher.quoteReplacement(replacement == null ? match.group() : "${" + replacement + "}");
		});
		if (!bareRefer || text.contains("${")) {
			return rewritten;
		}
		String replacement = rewriter.rewrite(text);
		return replacement == null ? rewritten : replacement;
	}

	/** 按 admin 的写法拼出花括号里的内容：根 + 点号 + 变量，投影形式给变量加方括号。只用于替换了变量的场合。 */
	private static String render(String root, String variable, boolean projected) {
		return root + "." + (projected ? "[" + variable + "]" : variable);
	}

}
