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
 * 识别规则与上游一致：system 提示词含小写 {@code workflow planner} 即 Planner 调用；否则在全部消息里找到带
 * {@code # Target node} 段的那条 Builder 提示词，只在该段里按 {@code id=<节点 id>, type=} 找到目标节点（上游夹具找的是
 * {@code id=<id>}，这里按计划 "测试辅助"一节取更精确的 {@code id=<id>, type=}，对上游夹具的节点 id 两种写法同样命中；
 * 不在全提示词里找是避免 {@code # Declared outputs} 段列出其它节点 id 时串节点）。响应都是零用量的假结果
 * （上游的 {@code _llm_result} 只带正文）。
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

	/**
	 * 某节点 id 的逐次响应文本，缺省或次数用尽回常规 {@code {"config": …}}（上游 {@code responses_by_node}）。
	 * 可整体换新（{@code model.responsesByNode = …}）或逐条 put；条目若是不带 {@code config} 包装的
	 * 非空 JSON 对象，回给调用方前自动补上包装（见 {@link #scriptResponse}）。
	 */
	public Map<String, List<String>> responsesByNode = new HashMap<>();

	/**
	 * 第 n 次 Planner 调用抛 {@code get(n-1)} 的异常（{@code null} 或用尽即正常回计划）——
	 * 模型调用本身失败（{@code MODEL_ERROR}）走外层重试的用例用。
	 */
	public List<RuntimeException> plannerFailures;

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
		return modelName;
	}

	/** 驱动生成的模型名（{@link #model()} 的返回值）；默认 {@code "scripted"}，测试可改以区分"驱动生成的模型"与"写进节点的选定模型"。 */
	public String modelName = "scripted";

	/**
	 * Builder 调用的目标节点识别：在消息里找到带 {@code # Target node} 段的那条（user 提示词，不是 system
	 * 提示词里的 {@code # Target node schema}），只在该段里找 {@code id=<id>, type=}。
	 * <b>不能</b>在整个提示词里找——生产者声明输出后，{@code # Declared outputs} 段也会列出其它节点的
	 * {@code id=<id>, type=}，End 这类消费节点的提示词就同时命中多个 id（Map.of 的 keySet 又无序），
	 * 响应会串节点（实测：End 的 Builder 拿到了 LLM 的配置）。也不能只取最后一条消息：纠正重试会在末尾再追加一条
	 * user 消息。
	 * @return 命中的 {@code id=<id>, type=} 里的 id
	 */
	private String targetNodeId(List<Message> messages) {
		for (Message message : messages) {
			String content = message.content();
			if (content == null || !content.contains("# Target node")) {
				continue;
			}
			int sectionStart = content.indexOf("# Target node");
			int next = content.indexOf("\n# ", sectionStart);
			String section = content.substring(sectionStart, next < 0 ? content.length() : next);
			for (String id : configsByNode.keySet()) {
				if (section.contains("id=" + id + ", type=")) {
					return id;
				}
			}
		}
		throw new AssertionError("no scripted config matches any id=<id>, type= in any '# Target node' section");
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
				// 第 n 次 Planner 调用抛预设的第 n 个异常（用尽即正常回计划）——MODEL_ERROR 走外层重试的用例
				if (plannerFailures != null && plannerCalls - 1 < plannerFailures.size()) {
					throw plannerFailures.get(plannerCalls - 1);
				}
				int index = plannerResponses.isEmpty() ? -1 : Math.min(plannerCalls - 1, plannerResponses.size() - 1);
				return new LlmResponse(index < 0 ? plannerJson : plannerResponses.get(index), 0, 0);
			}
		}
		// 纠正重试会再追加一条 user 消息，所以不能取「最后一条」——要在全部消息里找带目标节点段的那条 Builder 提示词
		String nodeId = targetNodeId(messages);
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
				return new LlmResponse(scriptResponse(responses.get(Math.min(nodeCallIndex, responses.size() - 1))), 0, 0);
			}
			return new LlmResponse(scriptResponse("{\"config\":" + configsByNode.get(nodeId) + "}"), 0, 0);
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

	/**
	 * 响应文本的规整：带 admin 配置键（{@code input_params} / {@code output_params} / {@code node_param}）但没有
	 * {@code config} 包装的 JSON 对象，补上包装再回（测试夹具可以直接写裸 config，与真实 Builder 的
	 * {@code {"config": …}} 契约同形）。其它文本（{@code {}}、数组、非 JSON、已带包装、无这些键的对象）原样——
	 * {@code {}} 这类<b>故意无效</b>的响应必须保持无效，否则“空对象被拒”的用例会假绿。
	 */
	private static String scriptResponse(String text) {
		String trimmed = text == null ? "" : text.strip();
		if (!trimmed.startsWith("{")) {
			return text;
		}
		try {
			Map<String, Object> parsed = Json.readMap(trimmed);
			if (!parsed.containsKey("config") && (parsed.containsKey("input_params")
					|| parsed.containsKey("output_params") || parsed.containsKey("node_param"))) {
				return "{\"config\":" + trimmed + "}";
			}
		}
		catch (RuntimeException e) {
			// 不是合法 JSON 对象：原样回给调用方，由解析层的重试预算处理
		}
		return text;
	}

}
