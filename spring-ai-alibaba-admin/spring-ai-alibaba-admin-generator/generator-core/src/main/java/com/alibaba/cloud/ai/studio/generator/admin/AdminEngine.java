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

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.alibaba.cloud.ai.studio.generator.generator.ErrorCode;
import com.alibaba.cloud.ai.studio.generator.generator.GenerateError;
import com.alibaba.cloud.ai.studio.generator.generator.ModelSelection;
import com.alibaba.cloud.ai.studio.generator.generator.engine.WorkflowEngine;
import com.alibaba.cloud.ai.studio.generator.generator.graph.PyRepr;
import com.alibaba.cloud.ai.studio.generator.generator.graph.ValidationContext;
import com.alibaba.cloud.ai.studio.generator.generator.graph.VariableLabels;

/**
 * {@link WorkflowEngine} 的 admin 实现：把 admin 的引擎事实（节点类型词表、id 方案、{@code ${…}} 引用语法、
 * 分支 handle、画布形状）注入通用算法。
 *
 * <p>
 * 全部事实都委托给计划 3 建立的无状态规则类（{@link AdminNodeTypes}、{@link AdminIdScheme}、
 * {@link AdminReferenceSyntax}、{@link AdminOutputDeclarations}、{@link AdminBranchHandles}、
 * {@link AdminNormalizers}）与画布形状助手 {@link AdminNodeShape}；本类只做"接口语义 → 具体规则"的适配，
 * 不含任何算法。
 *
 * <p>
 * 两个有意的适配决定：
 * <ol>
 * <li><b>失败分支要过类型闸门</b>：admin 运行时只对 {@link AdminNodeTypes#supportsTryCatch()} 那四个类型
 * （{@code Script} / {@code API} / {@code Plugin} / {@code MCP}）认 {@code failBranch}，而
 * {@link AdminBranchHandles} 与 Dify 一样只看策略、不看类型。所以 {@link #declaredBranchKeys} /
 * {@link #nameAliases} / {@link #isPlainFailBranch} 统一先过这道闸：非支持类型上不声明 {@code fail} 键、
 * 别名不落到 {@code fail}、也不算"普通失败分支节点"（设计稿 §9.4）。带 {@code failBranch} 的非支持类型
 * 因此得到 {@code ["source"]}——它的普通出边仍算已声明，而 {@code fail} 出边会被校验器报出来。</li>
 * <li><b>引用的"投影"标志在接缝处丢掉</b>：{@link AdminReferenceSyntax.Ref} 有第三段
 * （{@code 变量是不是 [方括号] 投影写法}），而 {@link WorkflowEngine.Ref} 只有两段——同一
 * {@code (节点, 变量)} 的两种写法在这里合成一条引用。</li>
 * </ol>
 *
 * @see docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md §9.2–§9.5
 */
public final class AdminEngine implements WorkflowEngine {

	/** 容器类型的错误短语（"是 Iterator 或 Parallel"）。 */
	private static final String CONTAINER_PHRASE = "an Iterator or Parallel";

	/** admin 里"兜底分支"的分支 id（{@code AdminBranchHandles.DEFAULT_BRANCH_ID}，Java:88）。 */
	private static final String DEFAULT_BRANCH_ID = "default";

	/** 分配键位时不计入"未用"的键：失败臂不在"剩余键"的消元里算数。 */
	private static final Set<String> UNCOUNTED_KEYS = Set.of(AdminBranchHandles.FAIL_KEY);

	/** 会话命名空间（{@code conversation.dest} 之类的根；名字由 admin 的变量语义固定）。 */
	private static final String CONVERSATION_NAMESPACE = "conversation";

	/** 会话变量声明所在的路径：{@code global_config.variable_config.conversation_params[].key}。 */
	private static final String GLOBAL_CONFIG = "global_config";

	private static final String VARIABLE_CONFIG = "variable_config";

	private static final String CONVERSATION_PARAMS = "conversation_params";

	private static final String KEY = "key";

	/** 工具身份的前缀：MCP 与插件各自的目录键。 */
	private static final String MCP_PREFIX = "mcp:";

	private static final String PLUGIN_PREFIX = "plugin:";

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
	};

	private final ModelSelection selection;

	/** 不盖模型：修复集照跑，但模型节点不带选定模型。 */
	public AdminEngine() {
		this(null);
	}

	/**
	 * 带选定模型的构造器。
	 * @param selection 选定模型三元组；{@code null} 表示修复时不盖模型
	 */
	public AdminEngine(ModelSelection selection) {
		this.selection = selection;
	}

	// —— 词表

	@Override
	public Set<String> generatorOwnedMarkerTypes() {
		return codesMatching(AdminNodeTypes::generatorOwnedMarker);
	}

	@Override
	public Set<String> containerTypes() {
		return codesMatching(AdminNodeTypes::container);
	}

	@Override
	public String containerMarkerType(String containerType, boolean start) {
		AdminNodeTypes type = AdminNodeTypes.fromCode(containerType).orElse(null);
		if (type == null || !type.container()) {
			// startMarker() / endMarker() 对非容器抛 IllegalStateException，必须先判 container()
			return null;
		}
		return start ? type.startMarker() : type.endMarker();
	}

	@Override
	public String containerKindPhrase() {
		return CONTAINER_PHRASE;
	}

	@Override
	public String startNodeType() {
		return AdminNodeTypes.START.code();
	}

	@Override
	public String workflowTerminalType() {
		// 不是 terminal()——那个还覆盖两个结束标记
		return AdminNodeTypes.END.code();
	}

	// —— id

	@Override
	public boolean isValidNodeId(Map<String, Object> node) {
		if (node == null) {
			return false;
		}
		String type = nodeType(node);
		return type != null && AdminIdScheme.isValid(stringOf(node.get("id")), type);
	}

	@Override
	public String sanitizeNodeId(Map<String, Object> node, Set<String> used) {
		return AdminIdScheme.sanitize(stringOf(node.get("id")), nodeType(node), used);
	}

	@Override
	public String markerNodeId(String containerId, String markerType) {
		return markerType + "_" + suffixOf(containerId);
	}

	@Override
	public List<String> dataIdFields() {
		return List.of();
	}

	// —— 引用

	@Override
	public void collectRefs(Object value, Set<Ref> out) {
		Set<AdminReferenceSyntax.Ref> collected = new LinkedHashSet<>();
		AdminReferenceSyntax.collect(value, collected);
		for (AdminReferenceSyntax.Ref ref : collected) {
			out.add(new Ref(ref.nodeId(), ref.variable()));
		}
	}

	@Override
	public Object rewriteVariable(Object value, String nodeId, String oldVariable, String newVariable) {
		return AdminReferenceSyntax.rewriteVariable(value, nodeId, oldVariable, newVariable);
	}

	@Override
	public Object rewriteId(Object value, String oldId, String newId) {
		return AdminReferenceSyntax.rewriteId(value, oldId, newId);
	}

	@Override
	public boolean alwaysResolved(String nodeId) {
		return AdminReferenceSyntax.alwaysResolved(nodeId);
	}

	@Override
	public Optional<Boolean> namespaceStatus(Map<String, Object> graph, String nodeId, String variable) {
		if (AdminReferenceSyntax.alwaysResolved(nodeId)) {
			return Optional.of(true);
		}
		if (!CONVERSATION_NAMESPACE.equals(nodeId)) {
			return Optional.empty();
		}
		return Optional.of(conversationParamDeclared(graph, variable));
	}

	@Override
	public boolean declaresVariable(Map<String, Object> node, String variable) {
		return AdminOutputDeclarations.declares(node, variable);
	}

	@Override
	public String aliasedOutput(Map<String, Object> node, String variable) {
		return AdminOutputDeclarations.aliasedOutput(node, variable);
	}

	@Override
	public String soleDeclaredVariable(Map<String, Object> node) {
		return AdminOutputDeclarations.soleDeclaredVariable(node);
	}

	@Override
	@SuppressWarnings("unchecked")
	public void injectStartVariable(Map<String, Object> startNode, String variable) {
		Map<String, Object> data = (Map<String, Object>) startNode.computeIfAbsent("data",
				key -> new LinkedHashMap<String, Object>());
		List<Object> outputParams = (List<Object>) data.computeIfAbsent("output_params",
				key -> new ArrayList<Object>());
		for (Object item : outputParams) {
			if (item instanceof Map<?, ?> entry && variable.equals(entry.get(KEY))) {
				return;
			}
		}
		Map<String, Object> declared = new LinkedHashMap<>();
		declared.put("key", variable);
		declared.put("type", "String");
		declared.put("desc", VariableLabels.fromVariable(variable));
		outputParams.add(declared);
	}

	@Override
	public String referenceDisplay(String nodeId, String variable) {
		return "${" + nodeId + "." + variable + "}";
	}

	@Override
	public String unresolvedReferenceHint(Map<String, Object> nodeData) {
		return "";
	}

	// —— 分支 handle（键空间）

	@Override
	public List<String> declaredBranchKeys(Map<String, Object> node) {
		List<String> keys = AdminBranchHandles.declaredKeys(node);
		if (BranchGate.open(node)) {
			return keys;
		}
		return without(keys, AdminBranchHandles.FAIL_KEY);
	}

	@Override
	public Map<String, String> nameAliases(Map<String, Object> node, List<String> declaredKeys) {
		Map<String, String> aliases = AdminBranchHandles.nameAliases(node, declaredKeys);
		if (BranchGate.open(node)) {
			return aliases;
		}
		Map<String, String> filtered = new LinkedHashMap<>();
		for (Map.Entry<String, String> entry : aliases.entrySet()) {
			if (!AdminBranchHandles.FAIL_KEY.equals(entry.getValue())) {
				filtered.put(entry.getKey(), entry.getValue());
			}
		}
		return filtered;
	}

	@Override
	public boolean isPlainFailBranch(Map<String, Object> node) {
		return BranchGate.open(node) && AdminBranchHandles.isPlainFailBranch(node);
	}

	@Override
	public Set<String> uncountedUnusedKeys() {
		return UNCOUNTED_KEYS;
	}

	/** 失败臂键来自计划 3 的键方案（AdminBranchHandles.java:82 {@code FAIL_KEY}，控制者补充 A）。 */
	@Override
	public String failBranchHandle() {
		return AdminBranchHandles.FAIL_KEY;
	}

	@Override
	public String edgeKey(String rawSourceHandle, String sourceId) {
		if (rawSourceHandle == null || rawSourceHandle.isEmpty()
				|| AdminBranchHandles.DEFAULT_KEY.equals(rawSourceHandle) || rawSourceHandle.equals(sourceId)) {
			return AdminBranchHandles.DEFAULT_KEY;
		}
		String prefix = sourceId + "_";
		return rawSourceHandle.startsWith(prefix) ? rawSourceHandle.substring(prefix.length()) : rawSourceHandle;
	}

	@Override
	public String qualifyHandle(String sourceId, String key) {
		return AdminBranchHandles.qualify(sourceId, key);
	}

	// —— 形状

	@Override
	public void fillNodeDefaults(Map<String, Object> node, List<Map<String, Object>> allNodes) {
		AdminNodeShape.fillNodeDefaults(node, allNodes);
	}

	@Override
	public void fillEdgeDefaults(Map<String, Object> edge) {
		AdminNodeShape.fillEdgeDefaults(edge);
	}

	@Override
	public void decorateEdge(Map<String, Object> edge, Map<String, Object> sourceNode, Map<String, Object> targetNode) {
		// admin 的边没有画布装饰；空操作
	}

	@Override
	public Map<String, Object> newMarkerNode(String containerId, String markerType, int realChildCount) {
		return AdminNodeShape.newMarkerNode(containerId, markerType, realChildCount);
	}

	@Override
	public List<String> shapeProblems(Map<String, Object> node) {
		return AdminNodeShape.shapeProblems(node);
	}

	@Override
	public void stampContainerChild(Map<String, Object> child, String parentId, String parentType, int childIndex) {
		AdminNodeShape.stampContainerChild(child, parentId, parentType, childIndex);
	}

	@Override
	public double layoutXOffset() {
		return 12.0;
	}

	@Override
	public double layoutXStep() {
		return 470.0;
	}

	@Override
	public double layoutYOffset() {
		return 12.0;
	}

	@Override
	public double layoutYStep() {
		return 340.0;
	}

	// —— 修复与校验

	@Override
	public List<String> healNodes(List<Map<String, Object>> nodes) {
		return AdminNormalizers.healNodesForPreflight(nodes, selection);
	}

	@Override
	public List<String> toolIdentityProblems(Map<String, Object> node, Set<String> installedTools) {
		String type = nodeType(node);
		String identity;
		if (AdminNodeTypes.MCP.code().equals(type)) {
			Map<String, Object> nodeParam = nodeParam(node);
			if (blank(nodeParam.get("server_code")) || blank(nodeParam.get("tool_name"))) {
				return List.of(missingProvider(node));
			}
			identity = MCP_PREFIX + stringOf(nodeParam.get("server_code")) + "/" + stringOf(nodeParam.get("tool_name"));
		}
		else if (AdminNodeTypes.PLUGIN.code().equals(type)) {
			Map<String, Object> nodeParam = nodeParam(node);
			if (blank(nodeParam.get("plugin_id")) || blank(nodeParam.get("tool_name"))) {
				return List.of(missingProvider(node));
			}
			identity = PLUGIN_PREFIX + stringOf(nodeParam.get("plugin_id")) + "/" + stringOf(nodeParam.get("tool_name"));
		}
		else {
			return List.of();
		}
		if (installedTools == null || installedTools.contains(identity)) {
			return List.of();
		}
		return List.of("Tool " + identity + " is not installed for this tenant");
	}

	@Override
	public List<GenerateError> extraStructuralChecks(Map<String, Object> graph, ValidationContext ctx) {
		List<GenerateError> errors = new ArrayList<>();
		List<Map<String, Object>> nodes = listOfMaps(graph == null ? null : graph.get("nodes"));
		List<Map<String, Object>> edges = listOfMaps(graph == null ? null : graph.get("edges"));

		// 1. 每个非终止节点至少一条出边。
		Set<String> sources = new LinkedHashSet<>();
		for (Map<String, Object> edge : edges) {
			if (edge.get("source") instanceof String source) {
				sources.add(source);
			}
		}
		for (Map<String, Object> node : nodes) {
			String nodeId = stringOrEmpty(node.get("id"));
			if (nodeId.isEmpty() || sources.contains(nodeId)) {
				continue;
			}
			AdminNodeTypes type = AdminNodeTypes.fromCode(typeOf(node)).orElse(null);
			if (type != null && type.terminal()) {
				continue;
			}
			errors.add(GenerateError.of(ErrorCode.MISSING_SUCCESSOR, "Node '" + nodeId + "' has no successor node",
					nodeId));
		}

		// 2. 顶层的 End 必须恰好一个（容器里的 IteratorEnd / ParallelEnd 不算）。
		int topLevelEnds = 0;
		for (Map<String, Object> node : nodes) {
			boolean topLevel = !(node.get("parentId") instanceof String parent) || parent.isEmpty();
			if (topLevel && AdminNodeTypes.END.code().equals(typeOf(node))) {
				topLevelEnds++;
			}
		}
		if (topLevelEnds > 1) {
			errors.add(GenerateError.of(ErrorCode.MULTIPLE_TERMINAL,
					"Workflow must have exactly one top-level 'End' node (found " + topLevelEnds + ")"));
		}

		// 3. 节点 id 形状。
		for (Map<String, Object> node : nodes) {
			String nodeId = stringOrEmpty(node.get("id"));
			String type = typeOf(node);
			if (!AdminIdScheme.isValid(nodeId, type)) {
				errors.add(GenerateError.of(ErrorCode.INVALID_NODE_ID,
						"Node id '" + nodeId + "' of type " + type + " does not match '{Type}_[A-Za-z0-9]{4}'",
						nodeId.isEmpty() ? null : nodeId));
			}
		}

		// 4. Judge / Classifier 必须有 default 分支。
		for (Map<String, Object> node : nodes) {
			if (!AdminNodeTypes.fromCode(typeOf(node)).map(AdminNodeTypes::branchNode).orElse(false)) {
				continue;
			}
			List<String> keys = declaredBranchKeys(node);
			// 兜底分支的键是键空间里的 "default"（AdminBranchHandles 的 DEFAULT_BRANCH_ID，Java:88），
			// 不是 DEFAULT_KEY（那是"默认 handle"= "source"）——两者不是一回事。
			if (!keys.contains(DEFAULT_BRANCH_ID)) {
				errors.add(GenerateError.of(ErrorCode.MISSING_DEFAULT_BRANCH, "Node '"
						+ stringOrEmpty(node.get("id")) + "' has no default branch; add a branch with id \"default\"",
						stringOrEmpty(node.get("id"))));
			}
		}

		// 5. 每个已声明的分支键（不含 fail）至少一条出边。
		for (Map<String, Object> node : nodes) {
			String nodeId = stringOrEmpty(node.get("id"));
			List<String> keys = declaredBranchKeys(node);
			if (keys.isEmpty()) {
				continue;
			}
			Set<String> used = new LinkedHashSet<>();
			for (Map<String, Object> edge : edges) {
				if (!nodeId.equals(edge.get("source"))) {
					continue;
				}
				used.add(edgeKey(edge.get("sourceHandle") instanceof String handle ? handle : null, nodeId));
			}
			for (String key : keys) {
				if (AdminBranchHandles.FAIL_KEY.equals(key) || used.contains(key)) {
					continue;
				}
				errors.add(GenerateError.of(ErrorCode.UNWIRED_BRANCH,
						"Branch '" + key + "' of node '" + nodeId + "' has no outgoing edge", nodeId));
			}
		}

		// 6. 容器边界：一条边的两端必须同属一个容器（都非空且相同），跨容器或"一端在容器内、一端在顶层"都报。
		Map<String, String> parentOf = new LinkedHashMap<>();
		for (Map<String, Object> node : nodes) {
			String nodeId = stringOrEmpty(node.get("id"));
			Object parent = node.get("parentId");
			parentOf.put(nodeId, parent instanceof String text ? text : "");
		}
		for (Map<String, Object> edge : edges) {
			Object source = edge.get("source");
			Object target = edge.get("target");
			if (!(source instanceof String sourceId) || !(target instanceof String targetId)) {
				continue;
			}
			String sourceParent = parentOf.getOrDefault(sourceId, "");
			String targetParent = parentOf.getOrDefault(targetId, "");
			if (sourceParent.equals(targetParent) || targetParent.isEmpty()) {
				continue;
			}
			errors.add(GenerateError.of(ErrorCode.INVALID_CONTAINER,
					"Edge " + sourceId + " -> " + targetId + " crosses the boundary of container '" + targetParent
							+ "'",
					sourceId));
		}

		// 7. 目录类检查：只在调用方接了目录时做（ctx 为 null 或某一项为 null = 不查该项）。
		if (ctx != null) {
			errors.addAll(catalogueChecks(nodes, ctx));
		}

		// 8. 发布校验镜像（形状有问题的节点跳过——形状关已经报过，先修形状）。
		for (Map<String, Object> node : nodes) {
			String nodeId = stringOrEmpty(node.get("id"));
			List<String> problems = shapeProblems(node);
			if (problems != null && !problems.isEmpty()) {
				// 形状关已经报过这个节点；先修形状，别让同一节点再报一套发布校验镜像的错
				continue;
			}
			List<String> mirror = new ArrayList<>(AdminNodeChecks.check(node, edges));
			mirror.addAll(AdminNodeChecks.unknownNodeParamKeys(typeOf(node),
					mapOf(dataOf(node).get("node_param"))));
			mirror.removeIf(Objects::isNull);
			if (!mirror.isEmpty()) {
				errors.add(GenerateError.of(ErrorCode.INVALID_SCHEMA, String.join("\n", mirror),
						nodeId.isEmpty() ? null : nodeId));
			}
		}
		return errors;
	}

	/** 目录类检查：知识库 id、模型键（{@code provider/model_id}）必须在调用方给的可用集合里。 */
	private static List<GenerateError> catalogueChecks(List<Map<String, Object>> nodes, ValidationContext ctx) {
		List<GenerateError> errors = new ArrayList<>();
		for (Map<String, Object> node : nodes) {
			String nodeId = stringOrEmpty(node.get("id"));
			Map<String, Object> nodeParam = mapOf(dataOf(node).get("node_param"));
			if (ctx.knowledgeBaseIds() != null && nodeParam.get("knowledge_base_ids") instanceof List<?> ids) {
				for (Object id : ids) {
					if (id instanceof String text && !ctx.knowledgeBaseIds().contains(text)) {
						errors.add(GenerateError.of(ErrorCode.UNKNOWN_RESOURCE,
								text + " is not in the resource catalogue", nodeId));
					}
				}
			}
			if (ctx.modelKeys() != null && nodeParam.get("model_config") instanceof Map<?, ?> modelConfig) {
				Object provider = modelConfig.get("provider");
				Object modelId = modelConfig.get("model_id");
				if (provider instanceof String providerText && modelId instanceof String modelText
						&& !ctx.modelKeys().contains(providerText + "/" + modelText)) {
					errors.add(GenerateError.of(ErrorCode.UNKNOWN_RESOURCE,
							providerText + "/" + modelText + " is not in the resource catalogue", nodeId));
				}
			}
		}
		return errors;
	}

	private static String typeOf(Map<String, Object> node) {
		Object type = dataOf(node).get("type");
		return type instanceof String text ? text : "";
	}

	private static Map<String, Object> dataOf(Map<String, Object> node) {
		return mapOf(node.get("data"));
	}

	private static String stringOrEmpty(Object value) {
		return value instanceof String text ? text : "";
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> mapOf(Object value) {
		return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> listOfMaps(Object value) {
		List<Map<String, Object>> out = new ArrayList<>();
		if (value instanceof List<?> list) {
			for (Object item : list) {
				if (item instanceof Map<?, ?> map) {
					out.add((Map<String, Object>) map);
				}
			}
		}
		return out;
	}

	@Override
	public Map<String, Object> serialize(Map<String, Object> graph) {
		return AdminNodeShape.serialize(graph);
	}

	// —— 装配（提示词管线的引擎事实，计划 4b·任务 2） ——

	/**
	 * admin 里输出名由自身配置决定的类型：{@link AdminNodeTypes#declaresOwnOutputs()} 的码集
	 * （Script / ParameterExtractor / VariableHandle，与计划 3 的词表对齐）。
	 */
	@Override
	public Set<String> declarableOutputNodeTypes() {
		return codesMatching(AdminNodeTypes::declaresOwnOutputs);
	}

	/** admin 里使用选定模型的类型：{@link AdminNodeTypes#usesSelectedModel()}（LLM / Classifier / ParameterExtractor）。 */
	@Override
	public boolean usesSelectedModel(String nodeType) {
		return AdminNodeTypes.fromCode(nodeType).map(AdminNodeTypes::usesSelectedModel).orElse(false);
	}

	/** admin 里消费工具的节点类型：{@link AdminNodeTypes#toolNode()}（MCP / Plugin）。 */
	@Override
	public Set<String> toolNodeTypes() {
		return codesMatching(AdminNodeTypes::toolNode);
	}

	/**
	 * admin 的装配 {@code data}：共享三键在前、config 键在后覆盖（与 Dify 同式），再保证画布与运行时需要的
	 * 四个键存在——{@code selected: false}、{@code input_params: []}、{@code output_params: []}、
	 * {@code node_param: {}}；已有值（含 {@code null}）一律不动，只补缺键。
	 */
	@Override
	public Map<String, Object> nodeData(String nodeType, String title, String desc, Map<String, Object> config) {
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("type", nodeType);
		data.put("title", title);
		data.put("desc", desc);
		if (config != null) {
			data.putAll(config);
		}
		if (!data.containsKey("selected")) {
			data.put("selected", false);
		}
		if (!data.containsKey("input_params")) {
			data.put("input_params", new ArrayList<>());
		}
		if (!data.containsKey("output_params")) {
			data.put("output_params", new ArrayList<>());
		}
		if (!data.containsKey("node_param")) {
			data.put("node_param", new LinkedHashMap<>());
		}
		return data;
	}

	// —— 内部小工具

	/** 失败分支的类型闸门：类型是已知的 admin 类型、且 {@code supportsTryCatch()} 为真。 */
	private static final class BranchGate {

		private BranchGate() {
		}

		static boolean open(Map<String, Object> node) {
			return AdminNodeTypes.fromCode(typeOf(node)).map(AdminNodeTypes::supportsTryCatch).orElse(false);
		}

		@SuppressWarnings("unchecked")
		private static String typeOf(Map<String, Object> node) {
			if (node == null || !(node.get("data") instanceof Map<?, ?> data)) {
				return null;
			}
			Object type = ((Map<String, Object>) data).get("type");
			return type instanceof String text ? text : null;
		}

	}

	private static Set<String> codesMatching(java.util.function.Predicate<AdminNodeTypes> predicate) {
		Set<String> codes = new LinkedHashSet<>();
		for (AdminNodeTypes type : AdminNodeTypes.values()) {
			if (predicate.test(type)) {
				codes.add(type.code());
			}
		}
		return codes;
	}

	private static List<String> without(List<String> keys, String dropped) {
		List<String> out = new ArrayList<>(keys.size());
		for (String key : keys) {
			if (!dropped.equals(key)) {
				out.add(key);
			}
		}
		return out;
	}

	/** 容器 id 的后缀：最后一个下划线之后的那一段；没有下划线时就是整个 id。 */
	private static String suffixOf(String containerId) {
		int underscore = containerId.lastIndexOf('_');
		return underscore < 0 ? containerId : containerId.substring(underscore + 1);
	}

	@SuppressWarnings("unchecked")
	private static boolean conversationParamDeclared(Map<String, Object> graph, String variable) {
		if (graph == null || variable == null || !(graph.get(GLOBAL_CONFIG) instanceof Map<?, ?> global)) {
			return false;
		}
		if (!(((Map<String, Object>) global).get(VARIABLE_CONFIG) instanceof Map<?, ?> variableConfig)) {
			return false;
		}
		if (!(((Map<String, Object>) variableConfig).get(CONVERSATION_PARAMS) instanceof List<?> params)) {
			return false;
		}
		for (Object item : params) {
			if (item instanceof Map<?, ?> param && variable.equals(param.get(KEY))) {
				return true;
			}
		}
		return false;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> nodeParam(Map<String, Object> node) {
		Map<String, Object> data = node.get("data") instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
		return data.get("node_param") instanceof Map<?, ?> param ? (Map<String, Object>) param : Map.of();
	}

	private static String missingProvider(Map<String, Object> node) {
		return "Tool node " + PyRepr.repr(stringOf(node.get("id"))) + " missing provider / tool name";
	}

	private static boolean blank(Object value) {
		return !(value instanceof String text) || text.isBlank();
	}

	@SuppressWarnings("unchecked")
	private static String nodeType(Map<String, Object> node) {
		if (node == null || !(node.get("data") instanceof Map<?, ?> data)) {
			return null;
		}
		return stringOf(((Map<String, Object>) data).get("type"));
	}

	private static String stringOf(Object value) {
		return value instanceof String text ? text : null;
	}

}
