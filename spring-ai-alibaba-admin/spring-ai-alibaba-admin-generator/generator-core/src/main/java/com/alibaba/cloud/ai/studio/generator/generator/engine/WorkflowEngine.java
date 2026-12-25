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
package com.alibaba.cloud.ai.studio.generator.generator.engine;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.alibaba.cloud.ai.studio.generator.generator.GenerateError;
import com.alibaba.cloud.ai.studio.generator.generator.graph.ValidationContext;

/**
 * 引擎事实的唯一入口：{@code generator.graph} 下的算法只含 Dify 的通用控制流，
 * 一切与引擎相关的词表、id 方案、引用语法、分支 handle、形状与布局常量都经这个接口注入。
 *
 * <p>
 * 本接口<b>不得</b>承载任何具体引擎的事实：不出现节点类型名、handle 格式、id 格式或引用语法；
 * 每个方法只陈述它要回答的问题，由实现者给出答案（本接口不认识任何实现类的名字）。
 *
 * <p>
 * 除注明"原地修改"的方法外，所有方法一律只读（不改入参）。
 *
 * <p>
 * 具体的实现差异：不同实现（Dify 的测试引擎、admin 引擎）对同一个问题给出的答案不同，但方法名与语义
 * 一一对应；Dify 侧的行号见各方法的 {@code @see}。
 */
public interface WorkflowEngine {

	/**
	 * 一条变量引用 {@code (节点, 变量)} 二元组。
	 *
	 * <p>
	 * 顺序先按 {@code nodeId}、再按 {@code variable}，都是 {@link String#compareTo}；引用列表与错误列表的确定性
	 * 都靠它（对应 Dify 对 {@code (node_id, var)} 元组的 {@code sorted}）。
	 *
	 * @param nodeId 引用的根
	 * @param variable 根之后的变量名（带点的路径原样保留）
	 * @see runner.py:2325-2343 _ordered_refs
	 */
	record Ref(String nodeId, String variable) implements Comparable<Ref> {

		@Override
		public int compareTo(Ref other) {
			int byNode = nodeId.compareTo(other.nodeId);
			return byNode != 0 ? byNode : variable.compareTo(other.variable);
		}

	}

	// —— 词表

	/**
	 * 由生成器合成、Planner 不得产出的标记类型。
	 * @return 标记类型码集合
	 * @see runner.py:1718-1859 _assemble_parallel_graph（容器的标记由生成器合成，不在计划里）
	 */
	Set<String> generatorOwnedMarkerTypes();

	/**
	 * 容器类型码（逐项处理与并发处理两种容器）。
	 * @return 容器类型码集合
	 * @see runner.py:3273 _CONTAINER_TYPES
	 */
	Set<String> containerTypes();

	/**
	 * 某个容器类型的起始 / 结束标记类型码。
	 *
	 * <p>
	 * 没有结束标记的引擎对 {@code start=false} 返回 {@code null}；不是容器（或未知类型）时两个方向都返回
	 * {@code null}——调用方据此判断"要不要合成结束标记"。
	 * @param containerType 容器类型码
	 * @param start 取起始标记还是结束标记
	 * @return 标记类型码；不是容器或该引擎没有这种标记时为 {@code null}
	 * @see runner.py:1803-1828（Dify 只有起始标记，没有结束标记）
	 */
	String containerMarkerType(String containerType, boolean start);

	/**
	 * 错误文案里指代容器类型的那句话（如 "an iteration or loop" 的等价说法）。
	 * @return 小写起首的短语
	 * @see runner.py:3502-3572 _collect_container_errors（"is not an iteration or loop node"）
	 */
	String containerKindPhrase();

	/**
	 * 工作流入口节点（用户输入由它声明）的类型码。
	 * @return 入口类型码
	 * @see runner.py:3275-3415 _validate_structure（"must have exactly one 'start' node"）
	 */
	String startNodeType();

	/**
	 * 工作流的终止节点类型码（工作流模式下至少有它一个）。
	 *
	 * <p>
	 * 注意：这是"工作流终止"，不是"所有终止类节点"——容器标记之类的终止节点不在其中。
	 * @return 终止类型码
	 * @see runner.py:3275-3415 _validate_structure（mode 相关的 terminal）
	 */
	String workflowTerminalType();

	// —— id

	/**
	 * 节点 id 是否已是该引擎认得的形状（前缀必须与该节点自己的类型一致）。
	 * @param node 内部形状的节点；{@code null} 或其 {@code data} 为 {@code null} 时返回 {@code false}
	 * @return 合法返回 {@code true}
	 * @see runner.py:2156-2158 _VAR_REF_RE（运行时的占位符只认受限字符集）
	 */
	boolean isValidNodeId(Map<String, Object> node);

	/**
	 * 把不合法的节点 id 消毒成该引擎认得的形状，并把占用信息写入 {@code used}。
	 *
	 * <p>
	 * 只对不合法的节点调用；结果保证不在 {@code used} 中。
	 * @param node 内部形状的节点（id 与类型必须存在）
	 * @param used 已占用的 id 集合：既是输入也是输出
	 * @return 消毒后的 id
	 * @see runner.py:2751-2864 _sanitize_node_ids
	 */
	String sanitizeNodeId(Map<String, Object> node, Set<String> used);

	/**
	 * 由容器 id 与标记类型拼出标记节点的 id。
	 *
	 * <p>
	 * 后缀取自容器 id 自身（最后一个分隔符之后的那一段），所以标记与容器始终同名同尾；容器 id 对它的类型不合法时
	 * 结果也不合法，由调用方退回 {@link #sanitizeNodeId}。
	 * @param containerId 容器节点的 id
	 * @param markerType 标记类型码
	 * @return 标记节点的 id
	 * @see runner.py:1804（Dify 的 {@code start_id = f"{node_id}start"}）
	 */
	String markerNodeId(String containerId, String markerType);

	/**
	 * {@code data} 里存放"另一个节点 id"的字段名。
	 *
	 * <p>
	 * 这些字段的值在 id 消毒时要跟着改写；空列表表示该引擎的 {@code data} 里没有这种字段。
	 * @return 字段名列表
	 * @see runner.py:2173 _ID_FIELDS
	 */
	List<String> dataIdFields();

	// —— 引用

	/**
	 * 递归收割 {@code value} 里出现的全部引用，逐条追加进 {@code out}。
	 * @param value 任意的 JSON 子树
	 * @param out 收割结果的去向；只追加，不清空，去重由 {@code out} 自己决定
	 * @see runner.py:2421-2474 _collect_refs_in_data
	 */
	void collectRefs(Object value, Set<Ref> out);

	/**
	 * 把对 {@code nodeId.oldVariable} 的引用改写为 {@code nodeId.newVariable}，返回<b>新的</b> JSON 树。
	 * @param value 任意的 JSON 子树
	 * @param nodeId 引用的根
	 * @param oldVariable 要被替换的变量
	 * @param newVariable 替换成的新变量
	 * @return 改写后的新树；入参不动
	 * @see runner.py:2346-2418 _rewrite_variable_reference_in_data
	 */
	Object rewriteVariable(Object value, String nodeId, String oldVariable, String newVariable);

	/**
	 * 把引用的根从 {@code oldId} 换成 {@code newId}，根之后的内容原样保留，返回<b>新的</b> JSON 树。
	 * @param value 任意的 JSON 子树
	 * @param oldId 旧的根
	 * @param newId 新的根
	 * @return 改写后的新树；入参不动
	 * @see runner.py:2832-2864 _rewrite_refs_in_data / _rewrite_var_ref
	 */
	Object rewriteId(Object value, String oldId, String newId);

	/**
	 * 以 {@code nodeId} 为根的引用是否不依赖任何节点的声明、恒定可解析。
	 * @param nodeId 引用的根
	 * @return 恒定可解析返回 {@code true}
	 * @see runner.py:3612-3660 _collect_unresolved_refs（命名空间引用跳过声明检查）
	 */
	boolean alwaysResolved(String nodeId);

	/**
	 * 命名空间引用是否已声明：{@code empty} 表示该根不是命名空间。
	 * @param graph 整张图（命名空间的声明可能在 {@code global_config} 里）
	 * @param nodeId 引用的根
	 * @param variable 变量名
	 * @return 已声明为 {@code true}、未声明为 {@code false}、不是命名空间为 {@code empty}
	 * @see runner.py:3635（Dify 只特殊处理 {@code sys} 一个命名空间）
	 */
	Optional<Boolean> namespaceStatus(Map<String, Object> graph, String nodeId, String variable);

	/**
	 * 节点是否声明了 {@code variable} 的根。
	 * @param node 内部形状的节点
	 * @param variable 变量名（可带点）
	 * @return 根被该节点声明返回 {@code true}
	 * @see runner.py:2503-2634 _declares_variable
	 */
	boolean declaresVariable(Map<String, Object> node, String variable);

	/**
	 * 变量的别名解析（下游常写的名字其实落在另一个真实键上）。
	 * @param node 内部形状的节点
	 * @param variable 变量名
	 * @return 别名对应的真实键；不是别名返回 {@code null}
	 * @see runner.py:2677-2697 _aliased_output
	 */
	String aliasedOutput(Map<String, Object> node, String variable);

	/**
	 * 节点唯一可预知的输出名（用于调和时的兜底修复）。
	 * @param node 内部形状的节点
	 * @return 唯一输出名；没有唯一输出返回 {@code null}（不猜）
	 * @see runner.py:2699-2749 _sole_declared_variable
	 */
	String soleDeclaredVariable(Map<String, Object> node);

	/**
	 * 向入口节点追加一条输入声明（<b>原地修改</b>）；已有同名声明时什么都不做。
	 *
	 * <p>
	 * 声明里给用户看的标签由 {@link com.alibaba.cloud.ai.studio.generator.generator.graph.VariableLabels} 由变量名推出。
	 * @param startNode 入口节点
	 * @param variable 变量名
	 * @see runner.py:3100-3116 _inject_start_variable
	 */
	void injectStartVariable(Map<String, Object> startNode, String variable);

	/**
	 * 一条引用表达式在文案里的写法（用于错误详情与纠正消息）。
	 * @param nodeId 引用的根
	 * @param variable 变量名
	 * @return 引用表达式的文本
	 * @see runner.py:2156-2158 _VAR_REF_RE
	 */
	String referenceDisplay(String nodeId, String variable);

	/**
	 * 未解析引用错误里追加的线索；没有线索的引擎返回空串。
	 * @param nodeData 被引用的节点的 {@code data}
	 * @return 追加文本
	 * @see runner.py:3612-3660 _collect_unresolved_refs
	 */
	String unresolvedReferenceHint(Map<String, Object> nodeData);

	// —— 分支 handle（键空间）

	/**
	 * 节点在分支键空间里声明的键，按声明顺序；普通节点返回空列表。
	 * @param node 内部形状的节点
	 * @return 声明键列表
	 * @see graph_normalizers.py:568-601 declared_branch_handles
	 */
	List<String> declaredBranchKeys(Map<String, Object> node);

	/**
	 * 规范化名称 → 声明键，供调用方按名字解析 Planner 写的 handle。
	 * @param node 内部形状的节点
	 * @param declaredKeys 该节点的声明键列表
	 * @return 名称 → 键；没有可命名的臂时返回空映射
	 * @see graph_normalizers.py:616-658 _name_aliases
	 */
	Map<String, String> nameAliases(Map<String, Object> node, List<String> declaredKeys);

	/**
	 * 是否"普通节点 + 失败分支"：只声明成功与失败两键、含义相反，名字认不出时不许消元。
	 * @param node 内部形状的节点
	 * @return 是返回 {@code true}
	 * @see graph_normalizers.py:604-613 _is_plain_fail_branch
	 */
	boolean isPlainFailBranch(Map<String, Object> node);

	/**
	 * 分配键位时不计入"未用"的键（这些键不算"用掉了"）。
	 * @return 键集合
	 * @see graph_normalizers.py:524 _UNCOUNTED_UNUSED_HANDLES
	 */
	Set<String> uncountedUnusedKeys();

	/**
	 * 本引擎的失败分支臂在声明键空间里的键。
	 *
	 * <p>
	 * 设了失败分支策略的节点会因这个策略多声明一条失败臂，这条臂的键名属于引擎自己的词表：修复算法在判断
	 * "失败臂是否尚未接线"时要拿它与声明键、已占用键比对（与 {@link #uncountedUnusedKeys()} 一起决定具名
	 * 未知边能不能消元），键名本身不得写进泛型代码。
	 * @return 失败分支臂的声明键
	 * @see graph_normalizers.py:774（repair_branch_edge_handles 里的 fail_branch_unwired）
	 */
	String failBranchHandle();

	/**
	 * 把边上的原始 handle 折回键空间里的裸键。
	 *
	 * <p>
	 * 缺失（{@code null} / 空串）、默认 handle、或与起点 id 相同的写法都算默认键；带起点 id 前缀的写法去掉前缀；
	 * 其余原样返回。对应 Dify 的 {@code _effective_handle} 加 admin 的"节点 id 即默认 handle"约定。
	 * @param rawSourceHandle 边上写的 handle；可为 {@code null}
	 * @param sourceId 边起点的节点 id
	 * @return 键空间里的键
	 * @see graph_normalizers.py:545-552 _effective_handle
	 */
	String edgeKey(String rawSourceHandle, String sourceId);

	/**
	 * 把裸键拼成引擎边上的最终 handle。
	 * @param sourceId 边起点的节点 id
	 * @param key 裸键
	 * @return 边上的 handle
	 * @see graph_normalizers.py:690-799 repair_branch_edge_handles
	 */
	String qualifyHandle(String sourceId, String key);

	// —— 形状

	/**
	 * 补节点上缺失的包装层默认值（<b>原地修改</b>；已有的值一律不动）。
	 * @param node 内部形状的节点
	 * @param allNodes 整张图的节点列表（容器尺寸要靠它数真实子节点）
	 * @see runner.py:3247-3262 _fill_node_defaults
	 */
	void fillNodeDefaults(Map<String, Object> node, List<Map<String, Object>> allNodes);

	/**
	 * 补边上缺失的默认值（<b>原地修改</b>；已有的值一律不动）。
	 * @param edge 内部形状的边
	 * @see runner.py:3264-3268 _fill_edge_defaults
	 */
	void fillEdgeDefaults(Map<String, Object> edge);

	/**
	 * 按整张图给边补画布用的装饰（<b>原地修改</b>）；不需要装饰的引擎是空操作。
	 * @param edge 内部形状的边
	 * @param sourceNode 起点节点
	 * @param targetNode 终点节点
	 * @see runner.py:1957-1978 _postprocess_graph（Dify 填 {@code data.sourceType} 等）
	 */
	void decorateEdge(Map<String, Object> edge, Map<String, Object> sourceNode, Map<String, Object> targetNode);

	/**
	 * 合成一个容器标记节点（{@code id} 由调用方经 {@link #markerNodeId} 补上）。
	 * @param containerId 容器节点的 id
	 * @param markerType 标记类型码
	 * @param realChildCount 容器的真实子节点数（结束标记的位置依赖它）
	 * @return 新建的标记节点
	 * @see runner.py:1803-1828
	 */
	Map<String, Object> newMarkerNode(String containerId, String markerType, int realChildCount);

	/**
	 * 逐条给出节点的形状问题（数组里的非对象元素、类型写错的容器等），空 = 没问题。
	 *
	 * <p>
	 * 文案逐条带路径（路径从 {@code data} 之下写起），由结构校验集中报出来；这是 admin 形状关的入口，
	 * Dify 对应的是按 schema 检查模型输出，不在逐函数移植范围内。
	 * @param node 内部形状的节点
	 * @return 问题文案；没有问题返回空列表
	 */
	List<String> shapeProblems(Map<String, Object> node);

	/**
	 * 给容器的子节点盖上归属与槽位（<b>原地修改</b>，覆盖已有值——子节点的位置由生成器决定）。
	 * @param child 子节点
	 * @param parentId 容器节点的 id
	 * @param parentType 容器类型码
	 * @param childIndex 子节点在容器内的序号（从 0 起）
	 * @see runner.py:1898-1914 _postprocess_graph
	 */
	void stampContainerChild(Map<String, Object> child, String parentId, String parentType, int childIndex);

	/**
	 * 顶层分层布局的 x 起点。
	 * @return x 起点
	 * @see runner.py:128-134（Dify 的布局常量；admin 的取值见设计稿 §9.5）
	 */
	double layoutXOffset();

	/**
	 * 顶层分层布局的每层 x 步长。
	 * @return x 步长
	 * @see runner.py:128-134
	 */
	double layoutXStep();

	/**
	 * 顶层分层布局的 y 起点。
	 * @return y 起点
	 * @see runner.py:128-134
	 */
	double layoutYOffset();

	/**
	 * 顶层分层布局的每层 y 步长。
	 * @return y 步长
	 * @see runner.py:128-134
	 */
	double layoutYStep();

	// —— 修复与校验

	/**
	 * 预检前的确定性修复（<b>原地修改</b>），返回被改动的节点 id（去重、按首次出现顺序）。
	 * @param nodes 内部形状的节点列表
	 * @return 被改动的节点 id
	 * @see graph_normalizers.py:836 heal_nodes_for_preflight
	 */
	List<String> healNodes(List<Map<String, Object>> nodes);

	/**
	 * 工具节点的身份问题（缺供应方 / 工具名，或不在租户目录里），返回给用户看的详情文案。
	 * @param node 内部形状的节点；非工具节点返回空列表
	 * @param installedTools 已安装的工具身份集合；{@code null} = 不查目录
	 * @return 问题文案
	 * @see runner.py:3574-3610 _collect_unknown_tools
	 */
	List<String> toolIdentityProblems(Map<String, Object> node, Set<String> installedTools);

	/**
	 * 引擎自己的结构检查（Dify 的结构校验之外的部分），返回结构化错误。
	 * @param graph 整张图
	 * @param ctx 校验上下文；{@code null} = 不做目录类检查
	 * @return 结构化错误
	 * @see runner.py:3275-3415 _validate_structure
	 */
	List<GenerateError> extraStructuralChecks(Map<String, Object> graph, ValidationContext ctx);

	/**
	 * 把内部形状序列化成引擎认得的工作流配置（返回新的树，入参不动）。
	 * @param graph 内部形状的图
	 * @return 序列化后的图
	 */
	Map<String, Object> serialize(Map<String, Object> graph);

	// —— 装配（提示词管线的引擎事实，计划 4b·任务 2） ——

	/**
	 * 输出名由节点自身配置决定的类型码集合——计划里只有这些类型要在 {@code node_outputs} 里声明输出名，
	 * 其余类型的输出由引擎固定，声明了也不作数。
	 * @return 类型码集合
	 * @see runner.py:225-234 _DECLARABLE_OUTPUT_NODE_TYPES（Dify：code、parameter-extractor、human-input、
	 * llm、agent、loop）
	 */
	Set<String> declarableOutputNodeTypes();

	/**
	 * 节点是否使用"选定模型"——提示词要带选定模型段（{@code modelSection}）、装配要盖选定模型的类型。
	 * @param nodeType 类型码
	 * @return 使用选定模型返回 {@code true}
	 * @see runner.py:209-216 _MODEL_NODE_TYPES（Dify：llm、question-classifier、parameter-extractor）
	 */
	boolean usesSelectedModel(String nodeType);

	/**
	 * 工具消费节点的类型码集合——工具目录段与工具水合的闸门。
	 * @return 类型码集合
	 * @see runner.py:1513-1520（Dify 判 {@code node_type == BuiltinNodeTypes.TOOL}；admin 的工具节点是
	 * MCP / Plugin 两种）
	 */
	Set<String> toolNodeTypes();

	/**
	 * 装配一个节点的 {@code data}：共享三键（type / title / desc）在前，{@code config} 的键在后、
	 * <b>覆盖</b>同名的共享键（Dify 的 {@code {type, title, desc, **config}}）。
	 * @param nodeType 节点类型码
	 * @param title 节点标题（调用方先按 {@code str(label or node_id)} 折算好）
	 * @param desc 节点描述（{@code str(purpose or "")}）
	 * @param config 该节点生成的语义配置；{@code null} 按空映射处理
	 * @return 新建的 {@code data} 映射
	 * @see runner.py:1750-1762（Dify 的装配；其调用方先剥掉 config 里的 type / title / desc / selected
	 * 四个共享键再传入）
	 */
	Map<String, Object> nodeData(String nodeType, String title, String desc, Map<String, Object> config);

}
