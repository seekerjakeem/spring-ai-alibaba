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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Planner 返回之后、较慢的 Builder 开跑之前发出的计划事件：应用的标题、说明、名字与图标，以及计划里的节点和开始节点的输入。
 *
 * <p>
 * 对应 Dify 的 {@code plan} 事件。Dify 的事件另带 {@code mode}（workflow / advanced-chat）；admin 不做 advanced-chat
 * 模式（设计文档 §2），所以这里没有这一项。
 *
 * @param title 计划标题
 * @param description 计划说明
 * @param appName 应用名，对应 Planner 输出的 {@code app_name}
 * @param icon 应用图标，对应 Planner 输出的 {@code icon}
 * @param nodes 计划里的节点；Dify 的事件里每一项只取 {@code label}、{@code node_type}、{@code purpose}
 * @param startInputs 开始节点要声明的用户输入
 * @see runner.py:392-420 _build_plan_event（services/workflow_generation）
 */
public record PlanEvent(String title, String description, String appName, String icon, List<Map<String, Object>> nodes,
		List<Map<String, Object>> startInputs) {

	/**
	 * 转成输出用的 Map，键序为 {@code title}、{@code description}、{@code app_name}、{@code icon}、{@code nodes}、
	 * {@code start_inputs}，键名与 Dify 的计划事件相同。
	 * @return 每次调用新建的 {@link LinkedHashMap}
	 * @see runner.py:405-420 _build_plan_event
	 */
	public Map<String, Object> toMap() {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("title", title);
		out.put("description", description);
		out.put("app_name", appName);
		out.put("icon", icon);
		out.put("nodes", nodes);
		out.put("start_inputs", startInputs);
		return out;
	}

}
