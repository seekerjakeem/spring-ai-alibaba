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
import io.swagger.v3.oas.annotations.tags.Tag;
import org.apache.commons.lang3.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.Objects;

/**
 * REST controller for generating an admin workflow from a natural language instruction.
 * Returns the generator envelope unchanged, so the caller can create a workflow app from
 * it and open the canvas.
 *
 * @since 1.0.0.3
 */

@RestController
@Tag(name = "ai-to-graph")
@RequestMapping("/console/v1/ai-to-graph")
public class AiToGraphController {

	/** Assembly service that runs the workflow generator */
	private final AiToGraphService aiToGraphService;

	public AiToGraphController(AiToGraphService aiToGraphService) {
		this.aiToGraphService = aiToGraphService;
	}

	/**
	 * Generates a workflow config from the given instruction.
	 * @param body Instruction plus the registered provider and model that drive the
	 * generation
	 * @return The generator envelope: { config, app_name, icon, message, error, errors }
	 */
	@PostMapping("/generate")
	public Result<Map<String, Object>> generate(@RequestBody AiToGraphGenerateRequest body) {
		RequestContext context = RequestContextHolder.getRequestContext();

		if (Objects.isNull(body)) {
			throw new BizException(ErrorCode.MISSING_PARAMS.toError("ai_to_graph_request"));
		}

		if (StringUtils.isBlank(body.getInstruction())) {
			throw new BizException(ErrorCode.MISSING_PARAMS.toError("instruction"));
		}

		if (StringUtils.isBlank(body.getProvider())) {
			throw new BizException(ErrorCode.MISSING_PARAMS.toError("provider"));
		}

		if (StringUtils.isBlank(body.getModelId())) {
			throw new BizException(ErrorCode.MISSING_PARAMS.toError("model_id"));
		}

		Map<String, Object> envelope = aiToGraphService.generate(body);
		return Result.success(context.getRequestId(), envelope);
	}

}
