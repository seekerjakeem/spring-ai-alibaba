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

/**
 * 生成流水线的流式事件——{@code _iter_generation_events} 产出的 {@code (event_name, payload)}
 * 二元组的类型化版本（runner.py:732-914）。
 *
 * <p>至多一个 {@link Plan}（Planner 出了非空计划后才发，先于较慢的构建器调用），后跟恰好一个
 * {@link Result}（携带与阻塞式 {@link WorkflowGenerator#generateResult} 返回值相同的信封）。
 * Planner / 空计划 / 构建器失败时只发 {@link Result}，不发 {@link Plan}。
 */
public sealed interface GenerationEvent permits GenerationEvent.Plan, GenerationEvent.Result {

	/** 高层计划事件（上游 {@code "plan"} 事件；非流式调用方忽略它）。 */
	record Plan(PlanEvent event) implements GenerationEvent {
	}

	/** 结果信封事件（上游 {@code "result"} 事件；流恒以它收尾）。 */
	record Result(GenerateResult result) implements GenerationEvent {
	}

}
