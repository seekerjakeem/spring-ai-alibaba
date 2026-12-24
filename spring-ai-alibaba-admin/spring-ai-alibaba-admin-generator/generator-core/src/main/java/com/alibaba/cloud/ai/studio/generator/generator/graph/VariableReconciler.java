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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;

/**
 * 变量引用调和：把生成器自己造得出的引用问题就地修掉，修不掉的留给校验器失败关闭
 * （Dify {@code _reconcile_variable_references} + {@code _ordered_refs} 的逐语句移植）。
 *
 * <p>
 * 两遍走同一份"确定顺序"的引用列表（{@link #orderedRefs}）：
 * <ol>
 * <li><b>PASS 1</b>：入口节点上没声明、也不带点的引用，补成一条输入声明。必须先走完这一遍，PASS 2 才能读到
 * 完整的声明——否则同一张图上 {@code #{start.docs#}} 与 {@code #{start.docs.url#}} 的结果取决于循环先碰到
 * 哪一个（Dify 的收割是集合，顺序就是 {@code PYTHONHASHSEED}，这正是要根除的抛硬币）。</li>
 * <li><b>PASS 2</b>：逐条引用看目标：目标节点不存在就留给校验器；已声明就跳过；目标是入口节点时，带点的引用
 * 永不注入——根声明了才修回根，根不存在的（编造出来的引用）继续报出来；其它节点先取别名解析，再退回"唯一
 * 输出"兜底，两者都没有就跳过（不猜）。</li>
 * </ol>
 *
 * <p>
 * 对源的替换（行号是 Python 按 {@code ast} 的 def → end_lineno）：
 * <ul>
 * <li>Dify 的 {@code mode == "advanced-chat" and node_id == "sys"}（:2250、:2263）由
 * {@link WorkflowEngine#alwaysResolved(String)} 承担：接口不传模式，恒定可解析的命名空间由引擎回答
 * （admin 恰是 advanced-chat 语义；上游 28 条测试全部 {@code mode="workflow"}、无一提到 {@code sys}，替换对它们
 * 零影响）。</li>
 * <li>{@code _collect_refs_in_data}（:2420-2475）/ {@code _rewrite_variable_reference_in_data}（:2345-2418）
 * 是引擎事实：引用语法、{@code allow_selector} 与 {@code _NON_SELECTOR_LIST_KEYS} 那道"子树不出选择器"的闸门
 * 都由 {@link WorkflowEngine#collectRefs} / {@link WorkflowEngine#rewriteVariable} 承担，泛型代码不认识任何
 * 引用写法。</li>
 * <li><b>改写的返回值必须写回</b>：{@code node.put("data", engine.rewriteVariable(...))}。Dify 的改写是原地
 * 改（runner.py:2310 才敢忽略返回值），而接口约定 {@code rewriteVariable} 返回<b>新的</b>树、入参不动
 * （{@code AdminReferenceSyntax.rewriteVariable} 逐层复制）；不写回等于这一步什么都没做。前一次的返回值就是
 * 下一次的输入。</li>
 * <li>{@code http_producer_ids}（:2227，HTTP 生产者是否唯一）属于 Dify 的 HTTP 别名逻辑，由
 * {@link WorkflowEngine#aliasedOutput} 内部处理（接口不暴露生产者集合，DifyTestEngine 恒按唯一处理；上游夹具里
 * HTTP 生产者都是唯一的）。</li>
 * <li>{@code replacement = aliased_output(...) or _sole_declared_variable(...)}（:2301-2303）是 Python 的
 * {@code or}，不是"仅当为 None"：别名解析为空串时同样要落到兜底。</li>
 * <li>PASS 1 的 {@code nodes_by_id.get(node_id) is not start_node}（:2252）是<b>同一对象</b>的身份比较，Java 里
 * 就是 {@code !=}（两侧都是 {@code nodes} 里的同一个实例）。</li>
 * </ul>
 *
 * <p>
 * 两道闸门的落点（控制者补充 B，实测裁定）：
 * <ul>
 * <li>{@code allow_selector=false} 的行为在引擎手里（{@code _NON_SELECTOR_LIST_KEYS} 的 9 个成员下只收割、不
 * 改写），本类只负责把整棵 {@code data} 交给引擎；测试里用一条钉子固定"非选择器键下的列表永远不是引用"。</li>
 * <li>3 段选择器（中段 {@code structured_output}）的<b>改写</b>闸门 {@code target_is_llm} 契约里传不了——接口只
 * 拿得到 {@code (nodeId, variable)} 与整棵子树，拿不到目标节点的类型。上游 6164 / 6636 断言的是 Dify 选择器列表
 * 形态的改写，admin 的引用语法里没有这个形态（admin 把 {@code ["a","b","c"]} 写成 {@code ${a.b.c}}，
 * {@code rewriteVariable} 匹配整段变量、保留投影写法），所以那两条进"未移植清单"（归任务 7 的
 * {@code _collect_unresolved_refs} + Dify 选择器形态），不为它扩接口；admin 侧的 3 段改写能力本来就在，由 Admin
 * 那条 {@code ${node2.structured_output.answer}} 的钉子固定。</li>
 * </ul>
 *
 * @see dify/api/services/workflow_generation/runner.py:2207-2323 _reconcile_variable_references
 * @see dify/api/services/workflow_generation/runner.py:2325-2343 _ordered_refs
 */
public final class VariableReconciler {

	/** {@code node.get("data") or {}}：{@code data} 缺席时交给引擎一棵空树（空容器收不出引用）。 */
	private static final Map<String, Object> EMPTY_DATA = Map.of();

	private VariableReconciler() {
	}

	/**
	 * 整张图里出现过的引用，去重后按确定顺序排出：先 {@code nodeId}、再 {@code variable}（{@code String.compareTo}，
	 * 对应 Dify 对 {@code (node_id, var)} 元组的 {@code sorted}）。只看各节点的 {@code data}；{@code data} 缺席按空处理。
	 * <p>
	 * 收割本身是集合，但下游不能继承集合的迭代顺序——调和引用时会一边遍历一边改写声明，顺序一变结果就变。Dify
	 * 那边字符串元组的集合按 {@code PYTHONHASHSEED} 排序，同一次修复才会在"干净通过"与"报未解析引用而中止"之间
	 * 抛硬币；这里靠排序把顺序钉死（引擎的收割顺序只影响去重，不影响结果）。
	 * @param nodes 流水线内部形状的节点列表
	 * @param engine 引擎事实（引用语法由它收割）
	 * @return 去重、排好序的引用列表
	 * @see runner.py:2325-2343 _ordered_refs
	 */
	public static List<WorkflowEngine.Ref> orderedRefs(List<Map<String, Object>> nodes, WorkflowEngine engine) {
		Set<WorkflowEngine.Ref> refs = new LinkedHashSet<>();
		for (Map<String, Object> node : nodes) {
			Object data = node.get("data");
			engine.collectRefs(data == null ? EMPTY_DATA : data, refs);
		}
		List<WorkflowEngine.Ref> ordered = new ArrayList<>(refs);
		ordered.sort(Comparator.<WorkflowEngine.Ref>naturalOrder());
		return ordered;
	}

	/**
	 * 对未解析的变量引用做确定性修复（<b>原地修改</b>节点列表里各节点的 {@code data}）。修不复的引用原样留着，
	 * 让校验器失败关闭。
	 * @param nodes 流水线内部形状的节点列表
	 * @param engine 引擎事实
	 * @see runner.py:2207-2323 _reconcile_variable_references
	 */
	public static void reconcile(List<Map<String, Object>> nodes, WorkflowEngine engine) {
		Map<String, Map<String, Object>> nodesById = new LinkedHashMap<>();
		for (Map<String, Object> node : nodes) {
			// `{n.get("id", ""): n for n in nodes if n.get("id")}`：id 缺席 / 空串不算键；重复 id 后者覆盖前者
			if (node.get("id") instanceof String id && !id.isEmpty()) {
				nodesById.put(id, node);
			}
		}
		Map<String, Object> startNode = startNodeOf(nodes, engine);
		List<WorkflowEngine.Ref> refs = orderedRefs(nodes, engine);

		// PASS 1：入口节点缺的输入先全部补上，之后才有人去读它的声明（:2235-2257）
		if (startNode != null) {
			for (WorkflowEngine.Ref ref : refs) {
				String nodeId = ref.nodeId();
				String var = ref.variable();
				if (engine.alwaysResolved(nodeId)) {
					continue;
				}
				// 同一对象的身份比较（:2252）；带点的名字永不注入——运行时语法里一段没有点
				if (nodesById.get(nodeId) != startNode || var.indexOf('.') >= 0) {
					continue;
				}
				if (engine.declaresVariable(startNode, var)) {
					continue;
				}
				engine.injectStartVariable(startNode, var);
			}
		}

		// PASS 2：拿补全后的声明去修剩下的（:2259-2323）
		for (WorkflowEngine.Ref ref : refs) {
			String nodeId = ref.nodeId();
			String var = ref.variable();
			if (engine.alwaysResolved(nodeId)) {
				continue;
			}
			Map<String, Object> target = nodesById.get(nodeId);
			if (target == null) {
				// 悬空引用，修不了；是拓扑问题的话由结构校验报出来
				continue;
			}
			if (engine.declaresVariable(target, var)) {
				continue;
			}
			String replacement;
			if (startNode != null && target == startNode) {
				// 入口节点上的带点名字：根没声明就没有可退的地方，继续报出来；根声明了则修回根（:2272-2297）
				String root = rootOf(var);
				if (root.length() == var.length()) {
					// 不带点（PASS 1 的领地）：注入被拒时这里没有可退的地方
					continue;
				}
				if (!engine.declaresVariable(startNode, root)) {
					continue;
				}
				replacement = root;
			}
			else {
				// Python 的 `or`：别名解析 falsy 时才轮到"唯一输出"兜底（:2298-2303）
				replacement = engine.aliasedOutput(target, var);
				if (!truthy(replacement)) {
					replacement = engine.soleDeclaredVariable(target);
				}
			}
			if (replacement == null) {
				continue;
			}
			for (Map<String, Object> node : nodes) {
				Object data = node.get("data");
				if (data instanceof Map) {
					// 必须写回：rewriteVariable 返回新的树（入参不动），忽略返回值这一步等于没做
					node.put("data", engine.rewriteVariable(data, nodeId, var, replacement));
				}
			}
		}
	}

	/** {@code n.get("data", {}).get("type") == engine.startNodeType()} 的 first 匹配；没有则 {@code null}（:2229-2232）。 */
	private static Map<String, Object> startNodeOf(List<Map<String, Object>> nodes, WorkflowEngine engine) {
		String startType = engine.startNodeType();
		for (Map<String, Object> node : nodes) {
			Object data = node.get("data");
			if (data instanceof Map<?, ?> dataMap && startType.equals(dataMap.get("type"))) {
				return node;
			}
		}
		return null;
	}

	/**
	 * {@code var.partition(".")} 的第一个点之前那一段；不带点时返回 {@code var} 自身（调用方靠长度判断"没有点"）。
	 */
	private static String rootOf(String var) {
		int dot = var.indexOf('.');
		return dot < 0 ? var : var.substring(0, dot);
	}

	/** Python 的 truthiness（本类处理到的形状）：{@code null}、空串都算 falsy。 */
	private static boolean truthy(String value) {
		return value != null && !value.isEmpty();
	}

}
