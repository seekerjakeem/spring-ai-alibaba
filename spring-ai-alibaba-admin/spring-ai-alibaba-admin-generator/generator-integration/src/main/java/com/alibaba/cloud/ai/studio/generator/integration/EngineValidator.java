/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.alibaba.cloud.ai.studio.generator.integration;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.alibaba.cloud.ai.studio.core.workflow.WorkflowConfig;
import com.alibaba.cloud.ai.studio.core.workflow.processor.AbstractExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.ExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.APIExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.AppComponentExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.ClassifierExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.EndExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.InputExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.IteratorEndExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.IteratorExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.IteratorStartExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.JudgeExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.LLMExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.MCPExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.OutputExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.ParallelEndExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.ParallelExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.ParallelStartExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.ParameterExtractorExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.PluginExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.RetrievalExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.ScriptExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.StartExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.VariableAssignExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.processor.impl.VariableHandleExecuteProcessor;
import com.alibaba.cloud.ai.studio.core.workflow.runtime.WorkflowExecuteManager;
import com.alibaba.cloud.ai.studio.runtime.utils.JsonUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 把一份 workflow 配置 JSON 交给 admin 自己的发布校验（{@link WorkflowExecuteManager#checkWorkflowConfig}），
 * 并在交给引擎之前先做一次结构预检，避免引擎在残缺配置上崩溃。
 *
 * <p>
 * 这是一个进程内的轻量入口：处理器全部以 {@code null} 作为协作对象构造，不启动 Spring，也不访问任何外部服务。
 * 校验过程只用处理器的 {@code checkNodeParam}，不会用到协作对象。
 */
public final class EngineValidator {

	/** admin 校验时按 {@code 节点类型 + "ExecuteProcessor"} 查找处理器，所以键用类的简单名 */
	private static final List<Class<? extends AbstractExecuteProcessor>> PROCESSOR_TYPES = List.of(StartExecuteProcessor.class,
			InputExecuteProcessor.class, OutputExecuteProcessor.class, VariableAssignExecuteProcessor.class,
			VariableHandleExecuteProcessor.class, ScriptExecuteProcessor.class, ClassifierExecuteProcessor.class,
			LLMExecuteProcessor.class, AppComponentExecuteProcessor.class, JudgeExecuteProcessor.class,
			RetrievalExecuteProcessor.class, APIExecuteProcessor.class, PluginExecuteProcessor.class, MCPExecuteProcessor.class,
			ParameterExtractorExecuteProcessor.class, IteratorStartExecuteProcessor.class, IteratorExecuteProcessor.class,
			IteratorEndExecuteProcessor.class, ParallelStartExecuteProcessor.class, ParallelExecuteProcessor.class,
			ParallelEndExecuteProcessor.class, EndExecuteProcessor.class);

	/** 有对应处理器的节点类型，即处理器简单名去掉 {@code ExecuteProcessor} 后缀 */
	private static final Set<String> HANDLED_TYPES = PROCESSOR_TYPES.stream()
		.map(Class::getSimpleName)
		.map(name -> name.substring(0, name.length() - "ExecuteProcessor".length()))
		.collect(java.util.stream.Collectors.toUnmodifiableSet());

	/** 这三种节点的 node_param 即使是空对象，引擎也会崩溃，预检必须拦下 */
	private static final Set<String> TYPES_CRASHING_ON_EMPTY_NODE_PARAM = Set.of("Judge", "VariableAssign", "VariableHandle");

	private static final ObjectMapper PRE_CHECK_MAPPER = new ObjectMapper();

	private final WorkflowExecuteManager manager;

	public EngineValidator() {
		this.manager = new WorkflowExecuteManager(buildProcessors(), null, null, null);
	}

	public EngineValidationResult validate(String configJson) {
		EngineValidationResult preCheck = structuralPreCheck(configJson);
		if (!preCheck.passed()) {
			return preCheck;
		}
		WorkflowConfig config = JsonUtils.fromJson(configJson, WorkflowConfig.class);
		ExecuteProcessor.CheckFlowParamResult result;
		try {
			result = manager.checkWorkflowConfig(config);
		}
		catch (Exception e) {
			// 不捕获 Error：OutOfMemoryError 之类不该被当作"配置有问题"。错误信息不带配置内容（配置里可能有模型配置）
			return new EngineValidationResult(false, List.of("admin 引擎校验时抛出 " + e.getClass().getName()), true);
		}
		if (result.isSuccess()) {
			return new EngineValidationResult(true, List.of(), false);
		}
		List<String> errors = new ArrayList<>();
		for (ExecuteProcessor.CheckNodeParamResult node : result.getCheckNodeParamResults()) {
			errors.add("节点 " + node.getNodeId() + "（" + node.getNodeType() + "）：" + String.join("; ", node.getErrorInfos()));
		}
		return new EngineValidationResult(false, errors, false);
	}

	/**
	 * 结构预检：只用 Jackson 解析，不依赖 admin 的类。命中任何一条规则都不交给引擎（{@code engineCrashed} 为假）。
	 *
	 * <p>
	 * 规则：JSON 不合法；顶层缺少 nodes；nodes 为空；节点类型没有对应的处理器；节点缺少 node_param，
	 * 或 Judge/VariableAssign/VariableHandle 的 node_param 为空对象。
	 */
	public static EngineValidationResult structuralPreCheck(String configJson) {
		JsonNode root;
		try {
			root = PRE_CHECK_MAPPER.readTree(configJson);
		}
		catch (JsonProcessingException e) {
			return failed("不是合法的 JSON");
		}
		if (root == null || !root.isObject() || !root.has("nodes") || !root.get("nodes").isArray()) {
			return failed("缺少 nodes");
		}
		JsonNode nodes = root.get("nodes");
		if (nodes.isEmpty()) {
			return failed("nodes 为空");
		}
		List<String> errors = new ArrayList<>();
		for (JsonNode node : nodes) {
			String id = node.isObject() && node.hasNonNull("id") && node.get("id").isTextual() ? node.get("id").asText() : "<未知 id>";
			String type = node.isObject() && node.hasNonNull("type") && node.get("type").isTextual() ? node.get("type").asText() : "<缺失>";
			if (!HANDLED_TYPES.contains(type)) {
				errors.add("节点 " + id + " 的类型 " + type + " 没有对应的处理器");
				continue;
			}
			JsonNode nodeParam = node.path("config").path("node_param");
			if (!nodeParam.isObject()) {
				errors.add("节点 " + id + "（" + type + "）缺少 node_param");
			}
			else if (TYPES_CRASHING_ON_EMPTY_NODE_PARAM.contains(type) && nodeParam.size() == 0) {
				errors.add("节点 " + id + "（" + type + "）的 node_param 为空");
			}
		}
		return errors.isEmpty() ? new EngineValidationResult(true, List.of(), false) : new EngineValidationResult(false, errors, false);
	}

	private static EngineValidationResult failed(String error) {
		return new EngineValidationResult(false, List.of(error), false);
	}

	// 协作对象一律传 null：实测 22 个处理器的构造器参数全是引用类型，校验时也不会用到它们
	private static Map<String, AbstractExecuteProcessor> buildProcessors() {
		Map<String, AbstractExecuteProcessor> processors = new LinkedHashMap<>();
		for (Class<? extends AbstractExecuteProcessor> type : PROCESSOR_TYPES) {
			Constructor<?>[] constructors = type.getConstructors();
			if (constructors.length != 1) {
				throw new IllegalStateException(type.getName() + " should have exactly one public constructor, but has "
						+ constructors.length);
			}
			Constructor<?> constructor = constructors[0];
			Object[] args = new Object[constructor.getParameterCount()];
			for (int i = 0; i < args.length; i++) {
				if (constructor.getParameterTypes()[i].isPrimitive()) {
					throw new IllegalStateException("primitive constructor parameter on " + type.getName()
							+ " cannot be passed null; pass a real value instead");
				}
			}
			try {
				processors.put(type.getSimpleName(), (AbstractExecuteProcessor) constructor.newInstance(args));
			}
			catch (ReflectiveOperationException e) {
				throw new IllegalStateException("cannot construct " + type.getName(), e);
			}
		}
		return Map.copyOf(processors);
	}

}
