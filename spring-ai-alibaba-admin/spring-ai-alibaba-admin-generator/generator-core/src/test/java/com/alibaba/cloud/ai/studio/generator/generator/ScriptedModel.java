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
package com.alibaba.cloud.ai.studio.generator.generator;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import com.alibaba.cloud.ai.studio.generator.llm.LlmClient;

/**
 * 脚本化假模型：Planner 提示词回计划 JSON，Builder 提示词按目标节点回 {@code {"config": …}}——上游
 * {@code _ParallelBuilderModel}（test_runner.py:466-529）的移植，任务 5–7 的上游移植测试共用。
 *
 * <p>
 * 识别规则与上游一致：system 提示词含小写 {@code workflow planner} 即 Planner 调用；否则把全部消息正文按
 * {@code "\n"} 连起来，按 {@code id=<节点 id>, type=} 找到目标节点（上游夹具找的是 {@code id=<id>}，这里按计划
 * "测试辅助"一节取更精确的 {@code id=<id>, type=}，对上游夹具的节点 id 两种写法同样命中）。响应都是零用量的
 * 假结果（上游的 {@code _llm_result} 只带正文）。
 *
 * <p>
 * 暴露给测试的能力：{@link #plannerCalls}、{@link #builderCalls}、{@link #calls}（Planner + Builder 总调用数）、
 * {@link #plannerMessages}（最近一次 Planner 的消息）、{@link #messagesByNode}（逐节点逐次的消息列表）、
 * {@link #maxActiveBuilders}（并发度峰值）、{@link #callsFor(String)}（单节点调用数）、可改写的
 * {@link #plannerResponses}（按下标取、越界重复最后一条）、{@link #invalidNodeId}（该节点恒回非 JSON）、
 * {@link #responsesByNode}（某节点逐次响应，测试可直接改写）。并发暴露靠 {@code barrierParties}：前 N 个
 * Builder 卡在 {@link CyclicBarrier} 上（2 秒超时，与上游一致），并发度不足即超时失败——构造时省略则默认
 * {@code configs ≥ 2 ? 2 : 0}（上游同款）。
 */
public class ScriptedModel implements LlmClient {

	/** 最近一次 Planner 调用的消息列表（上游 {@code planner_prompt_messages} 只记最后一次）。 */
	public List<LlmClient.Message> plannerMessages = List.of();

	/** 逐节点、逐次记录的完整消息列表（上游 {@code messages_by_node}）。 */
	public final Map<String, List<List<LlmClient.Message>>> messagesByNode = new HashMap<>();

	/** 并发度峰值（上游 {@code max_active_builders}）。 */
	public int maxActiveBuilders;

	/** Planner 的逐次响应文本，按下标取、越界重复最后一条；对测试可改写（上游的 Planner 响应固定）。 */
	public List<String> plannerResponses;

	/** 命中这个 id 的 Builder 调用恒回非 JSON 文本（上游 {@code invalid_node_id}）。 */
	public String invalidNodeId;

	/** 某节点 id 的逐次响应文本，缺省或次数用尽回常规 {@code {"config": …}}（上游 {@code responses_by_node}）。 */
	public final Map<String, List<String>> responsesByNode = new HashMap<>();

	/** Planner 调用次数（上游 {@code planner_calls}）。 */
	public int plannerCalls;

	/** Builder 调用次数（上游 {@code builder_calls}）。 */
	public int builderCalls;

	/** 全部模型调用次数：Planner + Builder（任务 7 的端到端断言用）。 */
	public int calls;

	private final String plannerJson;

	private final Map<String, String> configsByNode;

	private final int barrierParties;

	private final CyclicBarrier barrier;

	private final Map<String, Integer> callsByNode = new HashMap<>();

	private final Object lock = new Object();

	private int activeBuilders;

	/** 常规构造：无失效节点、按配置数默认栅栏、无逐节点响应。 */
	public ScriptedModel(String plannerJson, Map<String, String> configsByNode) {
		this(plannerJson, configsByNode, null, null);
	}

	/** 指定栅栏方数的构造（{@code null} 按默认规则）。 */
	public ScriptedModel(String plannerJson, Map<String, String> configsByNode, Integer barrierParties) {
		this(plannerJson, configsByNode, null, barrierParties);
	}

	/**
	 * 全参构造（对应上游的关键字参数）。
	 * @param plannerJson Planner 阶段回的计划 JSON
	 * @param configsByNode 节点 id → 该节点 config 的 JSON 文本
	 * @param invalidNodeId 恒回非 JSON 的节点 id；{@code null} 表示没有
	 * @param barrierParties 栅栏方数；{@code null} 按 {@code configs ≥ 2 ? 2 : 0} 取默认
	 */
	public ScriptedModel(String plannerJson, Map<String, String> configsByNode, String invalidNodeId,
			Integer barrierParties) {
		this.plannerJson = plannerJson;
		this.configsByNode = configsByNode;
		this.invalidNodeId = invalidNodeId;
		int parties = barrierParties != null ? barrierParties : (configsByNode.size() >= 2 ? 2 : 0);
		this.barrierParties = parties;
		this.barrier = parties >= 2 ? new CyclicBarrier(parties) : null;
		this.plannerResponses = List.of(plannerJson);
	}

	@Override
	public String model() {
		return "scripted";
	}

	/** 单节点的累计调用次数（上游 {@code calls_for}）。 */
	public int callsFor(String nodeId) {
		synchronized (lock) {
			return callsByNode.getOrDefault(nodeId, 0);
		}
	}

	@Override
	public LlmResponse chat(List<Message> messages, Map<String, Object> params) {
		// 计数自增全部在 lock 内：Builder 是并发调用的，锁外的 `calls++` 会丢计数（实测 300 次里丢 2 次）
		String systemPrompt = messages.get(0).content();
		if (systemPrompt.toLowerCase(Locale.ROOT).contains("workflow planner")) {
			synchronized (lock) {
				calls++;
				plannerCalls++;
				plannerMessages = List.copyOf(messages);
				int index = plannerResponses.isEmpty() ? -1 : Math.min(plannerCalls - 1, plannerResponses.size() - 1);
				return new LlmResponse(index < 0 ? plannerJson : plannerResponses.get(index), 0, 0);
			}
		}
		String userPrompt = messages.stream().map(Message::content).collect(Collectors.joining("\n"));
		String nodeId = configsByNode.keySet().stream()
			.filter(id -> userPrompt.contains("id=" + id + ", type="))
			.findFirst()
			.orElseThrow(() -> new AssertionError("no scripted config matches any id=<id>, type= in the builder prompt"));
		int callIndex;
		int nodeCallIndex;
		synchronized (lock) {
			calls++;
			callIndex = builderCalls++;
			callsByNode.merge(nodeId, 1, Integer::sum);
			nodeCallIndex = callsByNode.get(nodeId) - 1;
			messagesByNode.computeIfAbsent(nodeId, key -> new ArrayList<>()).add(List.copyOf(messages));
			activeBuilders++;
			maxActiveBuilders = Math.max(maxActiveBuilders, activeBuilders);
		}
		try {
			if (barrier != null && callIndex < barrierParties) {
				barrier.await(2, TimeUnit.SECONDS);
			}
			if (nodeId.equals(invalidNodeId)) {
				return new LlmResponse("not a json object", 0, 0);
			}
			List<String> responses = responsesByNode.get(nodeId);
			if (responses != null) {
				return new LlmResponse(responses.get(Math.min(nodeCallIndex, responses.size() - 1)), 0, 0);
			}
			return new LlmResponse("{\"config\":" + configsByNode.get(nodeId) + "}", 0, 0);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("barrier await interrupted", e);
		}
		catch (BrokenBarrierException | java.util.concurrent.TimeoutException e) {
			// 并发度不足：栅栏超时或被打破，测试据此失败
			throw new IllegalStateException("scripted barrier broken; builders did not run concurrently", e);
		}
		finally {
			synchronized (lock) {
				activeBuilders--;
			}
		}
	}

}
