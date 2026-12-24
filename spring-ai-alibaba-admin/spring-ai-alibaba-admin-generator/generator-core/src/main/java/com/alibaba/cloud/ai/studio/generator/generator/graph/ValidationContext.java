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

import java.util.Set;

/**
 * 结构校验需要的目录类事实（工具目录、知识库、模型的可用性）。
 *
 * <p>
 * 三项都允许为 {@code null}：{@code null} 表示"这次不做该项检查"（用户没接目录时不误报），
 * 空集合表示"接了目录、但里面什么都没有"（那时照常报错）。
 *
 * @param installedTools 本租户已安装的工具身份集合；{@code null} = 不查工具目录
 * @param knowledgeBaseIds 可用的知识库 id 集合；{@code null} = 不查知识库
 * @param modelKeys 可用的模型键集合（供应方与模型标识的拼法由引擎决定）；{@code null} = 不查模型
 * @see runner.py:3275-3415 _validate_structure（Dify 的 installed_tools 参数）
 */
public record ValidationContext(Set<String> installedTools, Set<String> knowledgeBaseIds, Set<String> modelKeys) {
}
