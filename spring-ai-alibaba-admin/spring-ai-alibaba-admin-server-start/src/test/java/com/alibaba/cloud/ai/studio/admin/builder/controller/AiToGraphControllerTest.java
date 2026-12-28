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

package com.alibaba.cloud.ai.studio.admin.builder.controller;

import com.alibaba.cloud.ai.studio.core.ai2graph.AiToGraphService;
import com.alibaba.cloud.ai.studio.core.context.RequestContextHolder;
import com.alibaba.cloud.ai.studio.runtime.domain.RequestContext;
import com.alibaba.cloud.ai.studio.runtime.domain.Result;
import com.alibaba.cloud.ai.studio.runtime.domain.ai2graph.AiToGraphGenerateRequest;
import com.alibaba.cloud.ai.studio.runtime.enums.ErrorCode;
import com.alibaba.cloud.ai.studio.runtime.exception.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link AiToGraphController}. Plain JUnit + Mockito: no Spring context is
 * started, the controller is constructed directly with a stubbed service and the request
 * context is fed through {@link RequestContextHolder}.
 */
class AiToGraphControllerTest {

	private static final String ENVELOPE_REQUEST_ID = "req-1";

	private AiToGraphService aiToGraphService;

	private AiToGraphController controller;

	@BeforeEach
	void setUp() {
		RequestContext context = new RequestContext();
		context.setRequestId(ENVELOPE_REQUEST_ID);
		RequestContextHolder.setRequestContext(context);
		aiToGraphService = mock(AiToGraphService.class);
		controller = new AiToGraphController(aiToGraphService);
	}

	@AfterEach
	void tearDown() {
		RequestContextHolder.clearRequestContext();
	}

	@Test
	void generateRejectsBlankInstruction() {
		AiToGraphGenerateRequest body = request("  ", "9ec8c04a", "GLM-5.3-Flash");
		BizException exception = assertThrows(BizException.class, () -> controller.generate(body));
		assertMissingParam(exception, "instruction");
	}

	@Test
	void generateRejectsBlankProvider() {
		AiToGraphGenerateRequest body = request("生成一个翻译工作流", "", "GLM-5.3-Flash");
		BizException exception = assertThrows(BizException.class, () -> controller.generate(body));
		assertMissingParam(exception, "provider");
	}

	@Test
	void generateRejectsBlankModelId() {
		AiToGraphGenerateRequest body = request("生成一个翻译工作流", "9ec8c04a", null);
		BizException exception = assertThrows(BizException.class, () -> controller.generate(body));
		assertMissingParam(exception, "model_id");
	}

	@Test
	void generateRejectsNullBody() {
		BizException exception = assertThrows(BizException.class, () -> controller.generate(null));
		assertMissingParam(exception, "ai_to_graph_request");
	}

	@Test
	void generateReturnsEnvelopeFromService() {
		Map<String, Object> envelope = Map.of("config", Map.of("nodes", List.of()), "errors", List.of());
		when(aiToGraphService.generate(any())).thenReturn(envelope);

		Result<Map<String, Object>> result = controller.generate(request("生成一个翻译工作流", "9ec8c04a", "GLM-5.3-Flash"));

		assertSame(envelope, result.getData());
		assertEquals(200, result.getCode());
		assertEquals(ENVELOPE_REQUEST_ID, result.getRequestId());
	}

	private static AiToGraphGenerateRequest request(String instruction, String provider, String modelId) {
		AiToGraphGenerateRequest body = new AiToGraphGenerateRequest();
		body.setInstruction(instruction);
		body.setProvider(provider);
		body.setModelId(modelId);
		return body;
	}

	private static void assertMissingParam(BizException exception, String param) {
		assertEquals(ErrorCode.MISSING_PARAMS.getCode(), exception.getError().getCode());
		assertTrue(exception.getError().getMessage().contains(param), exception.getError().getMessage());
	}

}
