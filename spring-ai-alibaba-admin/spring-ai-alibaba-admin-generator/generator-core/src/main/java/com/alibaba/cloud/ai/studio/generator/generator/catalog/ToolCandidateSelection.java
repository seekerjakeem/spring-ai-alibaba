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
package com.alibaba.cloud.ai.studio.generator.generator.catalog;

import java.util.List;

/**
 * 上游 {@code ToolCandidateSelection}（tool_catalogue.py:106-110，frozen dataclass）。
 *
 * @param entries pin + 路由后的最终入选条目（保持 pin 在前、路由在后）
 * @param unmatchedQueries 没有置信命中的 capability 文本（已 strip、去空）
 * @param pinnedCount 显式文本与既有图里钉住的数量
 */
public record ToolCandidateSelection(List<ToolCatalogueEntry> entries, List<String> unmatchedQueries,
		int pinnedCount) {
}
