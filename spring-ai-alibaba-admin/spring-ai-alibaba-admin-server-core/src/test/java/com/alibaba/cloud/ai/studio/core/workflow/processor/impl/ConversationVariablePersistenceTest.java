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
import com.alibaba.cloud.ai.studio.core.utils.common.VariableUtils;
import com.alibaba.cloud.ai.studio.core.workflow.WorkflowConfig;
import com.alibaba.cloud.ai.studio.core.workflow.WorkflowContext;
import com.alibaba.cloud.ai.studio.core.workflow.WorkflowInnerService;
import com.alibaba.cloud.ai.studio.runtime.domain.workflow.CommonParam;
import com.alibaba.cloud.ai.studio.runtime.domain.workflow.Edge;
import com.alibaba.cloud.ai.studio.runtime.domain.workflow.Node;
import com.alibaba.cloud.ai.studio.runtime.domain.workflow.NodeResult;
import com.alibaba.cloud.ai.studio.runtime.domain.workflow.NodeStatusEnum;
import com.alibaba.cloud.ai.studio.runtime.domain.workflow.NodeTypeEnum;
import org.jgrapht.graph.DirectedAcyclicGraph;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

/**
 * Regression test for conversation variable persistence. A successful End node writes the
 * conversation namespace back to Redis; reading it from a stale {@code session} key made
 * that write a silent no-op, so a value assigned during a run was lost by the next round.
 */
class ConversationVariablePersistenceTest {

	private static final String APP_ID = "app-1";

	private final DirectedAcyclicGraph<String, Edge> graph = new DirectedAcyclicGraph<>(Edge.class);

	private final InMemoryRedisManager redisManager = new InMemoryRedisManager();

	private final WorkflowInnerService workflowInnerService = mock(WorkflowInnerService.class);

	@Test
	void assignedValueCarriesOverToNextRoundWithinItsConversation() {
		runRoundAssigningCity("conv-1", "北京");

		assertEquals("北京", conversationVariables(start("conv-1")).get("city"));
		assertEquals("杭州", conversationVariables(start("conv-2")).get("city"));
	}

	private WorkflowContext start(String conversationId) {
		WorkflowContext context = new WorkflowContext();
		context.setAppId(APP_ID);
		context.setConversationId(conversationId);
		context.setWorkflowConfig(workflowConfigWithCityVariable());
		new StartExecuteProcessor(redisManager, workflowInnerService, null, null).innerExecute(graph, startNode(),
				context);
		return context;
	}

	private void runRoundAssigningCity(String conversationId, Object city) {
		WorkflowContext context = start(conversationId);
		// Same write-back path the Variable Assign node uses
		VariableUtils.setValueForPayload(VariableUtils.getExpressionFromBracket("${conversation.city}"),
				context.getVariablesMap(), city);
		NodeResult endResult = new NodeResult();
		endResult.setNodeId("End_output");
		endResult.setNodeType(NodeTypeEnum.END.getCode());
		endResult.setNodeStatus(NodeStatusEnum.SUCCESS.getCode());
		endResult.setOutput("{\"answer\":\"done\"}");
		new EndExecuteProcessor(redisManager, workflowInnerService, null, null, null).handleNodeResult(graph,
				endNode(), context, endResult, System.currentTimeMillis());
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> conversationVariables(WorkflowContext context) {
		return (Map<String, Object>) context.getVariablesMap().get("conversation");
	}

	private static WorkflowConfig workflowConfigWithCityVariable() {
		CommonParam city = new CommonParam();
		city.setKey("city");
		city.setType("String");
		city.setDesc("会话变量");
		city.setDefaultValue("杭州");

		WorkflowConfig.VariableConfig variableConfig = new WorkflowConfig.VariableConfig();
		variableConfig.setConversationParams(List.of(city));
		WorkflowConfig.GlobalConfig globalConfig = new WorkflowConfig.GlobalConfig();
		globalConfig.setVariableConfig(variableConfig);
		WorkflowConfig workflowConfig = new WorkflowConfig();
		workflowConfig.setGlobalConfig(globalConfig);
		return workflowConfig;
	}

	private static Node startNode() {
		Node node = new Node();
		node.setId("Start_input");
		node.setName("开始");
		node.setType(NodeTypeEnum.START.getCode());
		node.setConfig(new Node.NodeCustomConfig());
		return node;
	}

	private static Node endNode() {
		Node node = new Node();
		node.setId("End_output");
		node.setName("结束");
		node.setType(NodeTypeEnum.END.getCode());
		node.setConfig(new Node.NodeCustomConfig());
		return node;
	}

	private static class InMemoryRedisManager extends RedisManager {

		private final Map<String, Object> store = new HashMap<>();

		InMemoryRedisManager() {
			super(null);
		}

		@Override
		@SuppressWarnings("unchecked")
		public <V> V get(String key) {
			return (V) store.get(key);
		}

		@Override
		public <V> void put(String key, V value, Duration duration) {
			store.put(key, value);
		}

	}

}
