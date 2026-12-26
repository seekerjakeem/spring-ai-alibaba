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
package com.alibaba.cloud.ai.studio.generator.generator.builder;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link WorkspaceResources}：读真实导出文件（docs/workspace-resources.json），验目录结构与
 * {@code parameters} 缺键 = 未知的语义；空目录关掉全部目录类校验。
 */
class WorkspaceResourcesTest {

	/** surefire 的工作目录是模块目录（generator-core），导出文件在其上一级的 docs/ 下。 */
	private static WorkspaceResources loadExport() {
		return WorkspaceResources.load(Path.of("docs/workspace-resources.json"));
	}

	@Test
	void loadsTheExportedCatalogue() {
		WorkspaceResources resources = loadExport();
		assertEquals(20, resources.models().size());
		assertEquals(Set.of("2133384050470051841"), resources.knowledgeBaseIds());
		assertEquals(Set.of("plugin:2133403477659926529/getPoem", "mcp:2133383258358964226/bing_search"),
				new HashSet<>(resources.installedToolKeys()));
		assertEquals("Regulations", resources.knowledgeBases().get(0).get("name"));
		assertEquals(5, ((Number) resources.knowledgeBases().get(0).get("document_count")).intValue());
		assertTrue(resources.hasCatalogue());
	}

	@Test
	void unknownParametersStayUnknown() {
		WorkspaceResources resources = loadExport();
		var bing = resources.tools().stream().filter(t -> "bing_search".equals(t.toolName())).findFirst().orElseThrow();
		var poem = resources.tools().stream().filter(t -> "getPoem".equals(t.toolName())).findFirst().orElseThrow();
		assertNull(bing.parameters()); // 导出文件里没有 parameters 键 = 未知
		assertEquals(1, poem.parameters().size());
		assertEquals("encode", poem.parameters().get(0).get("key"));
		assertEquals(List.of("content", "origin", "author", "category"),
				poem.outputs().stream().map(o -> o.get("key")).toList());
	}

	@Test
	void emptyResourcesDisableCatalogueChecks() {
		WorkspaceResources empty = WorkspaceResources.empty();
		assertFalse(empty.hasCatalogue());
		assertTrue(empty.installedToolKeys().isEmpty());
		assertNull(empty.validationContext().installedTools()); // null = 不做目录类检查
		assertNull(empty.validationContext().knowledgeBaseIds());
		assertNull(empty.validationContext().modelKeys());
	}

}
