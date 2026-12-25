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
 * 上游 {@code LegacyToolFallbackSelection}（tool_catalogue.py:113-123，frozen dataclass）。
 *
 * @param entries pin 在前 + 常规目录补到 legacy 上限的入选条目
 * @param omittedEntries 被 legacy 上限截掉的常规条目（pin 溢出不算截掉）
 * @param pinnedCount 钉住的条目数
 * @param limit legacy 提示词上限（{@code _MAX_PROMPT_TOOLS} = 80）
 */
public record LegacyToolFallbackSelection(List<ToolCatalogueEntry> entries, List<ToolCatalogueEntry> omittedEntries,
		int pinnedCount, int limit) {

	/** 上游 {@code overflow_count}（tool_catalogue.py:120-123）：pin 溢出 legacy 上限的数量。 */
	public int overflowCount() {
		return Math.max(0, entries.size() - limit);
	}
}
