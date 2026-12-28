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

package com.alibaba.cloud.ai.studio.runtime.domain.ai2graph;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

/**
 * Request for generating an admin workflow from a natural language instruction.
 *
 * @since 1.0.0.3
 */

@Data
public class AiToGraphGenerateRequest {

	/**
	 * Natural language description of the workflow to generate (required)
	 */
	private String instruction;

	/**
	 * Identifier of the registered provider whose credential drives the generation
	 * (required)
	 */
	private String provider;

	/**
	 * Identifier of the registered model, chosen inside the provider above (required)
	 */
	@JsonProperty("model_id")
	private String modelId;

	/**
	 * Optional description of the ideal output, forwarded to the generator, may be blank
	 */
	@JsonProperty("ideal_output")
	private String idealOutput;

}
