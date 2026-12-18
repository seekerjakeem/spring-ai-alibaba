/*
 * Copyright 2025-2026 the original author or authors.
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

package com.alibaba.cloud.ai.studio.core.workflow.processor.impl;

import com.alibaba.cloud.ai.studio.core.base.manager.RedisManager;
import com.alibaba.cloud.ai.studio.core.workflow.WorkflowConfig;
import com.alibaba.cloud.ai.studio.core.workflow.WorkflowContext;
import com.alibaba.cloud.ai.studio.core.workflow.WorkflowInnerService;
import com.alibaba.cloud.ai.studio.runtime.domain.workflow.CommonParam;
import com.alibaba.cloud.ai.studio.runtime.domain.workflow.Edge;
import com.alibaba.cloud.ai.studio.runtime.domain.workflow.Node;
import com.alibaba.cloud.ai.studio.runtime.domain.workflow.NodeResult;
import com.alibaba.cloud.ai.studio.runtime.domain.workflow.NodeTypeEnum;
import com.alibaba.cloud.ai.studio.runtime.utils.JsonUtils;
import org.jgrapht.graph.DirectedAcyclicGraph;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

/**
 * Regression tests for conversation variables in the Start node. The variables map only
 * ever holds them under {@code conversation}; reading them back from a stale
 * {@code session} key threw an NPE as soon as a second conversation variable was declared.
 */
class StartExecuteProcessorTest {

	private final DirectedAcyclicGraph<String, Edge> graph = new DirectedAcyclicGraph<>(Edge.class);

	@Test
	void loadsEveryDeclaredConversationVariable() {
		WorkflowContext context = contextWithConversationVariables(conversationVariable("city", "杭州"),
				conversationVariable("nickname", "小明"));

		startProcessor().innerExecute(graph, startNode(), context);

		assertEquals(Map.of("city", "杭州", "nickname", "小明"), context.getVariablesMap().get("conversation"));
	}

	@Test
	void nodeResultReportsConversationVariablesUnderTheirReferenceName() {
		WorkflowContext context = contextWithConversationVariables(conversationVariable("city", "杭州"),
				conversationVariable("nickname", "小明"));

		NodeResult nodeResult = startProcessor().innerExecute(graph, startNode(), context);

		Map<String, Object> output = JsonUtils.fromJsonToMap(nodeResult.getOutput());
		assertEquals(Map.of("city", "杭州", "nickname", "小明"), output.get("conversation"));
	}

	private static StartExecuteProcessor startProcessor() {
		return new StartExecuteProcessor(mock(RedisManager.class), mock(WorkflowInnerService.class), null, null);
	}

	private static Node startNode() {
		Node node = new Node();
		node.setId("Start_input");
		node.setName("开始");
		node.setType(NodeTypeEnum.START.getCode());
		node.setConfig(new Node.NodeCustomConfig());
		return node;
	}

	private static CommonParam conversationVariable(String key, String defaultValue) {
		CommonParam param = new CommonParam();
		param.setKey(key);
		param.setType("String");
		param.setDesc("会话变量");
		param.setDefaultValue(defaultValue);
		return param;
	}

	private static WorkflowContext contextWithConversationVariables(CommonParam... conversationParams) {
		WorkflowConfig.VariableConfig variableConfig = new WorkflowConfig.VariableConfig();
		variableConfig.setConversationParams(List.of(conversationParams));
		WorkflowConfig.GlobalConfig globalConfig = new WorkflowConfig.GlobalConfig();
		globalConfig.setVariableConfig(variableConfig);
		WorkflowConfig workflowConfig = new WorkflowConfig();
		workflowConfig.setGlobalConfig(globalConfig);

		WorkflowContext context = new WorkflowContext();
		context.setAppId("app-1");
		context.setConversationId("conv-1");
		context.setWorkflowConfig(workflowConfig);
		return context;
	}

}
