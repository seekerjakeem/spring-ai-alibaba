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

package com.alibaba.cloud.ai.studio.core.ai2graph;

import com.alibaba.cloud.ai.studio.core.base.manager.ModelManager;
import com.alibaba.cloud.ai.studio.core.base.manager.ProviderManager;
import com.alibaba.cloud.ai.studio.core.base.service.AppService;
import com.alibaba.cloud.ai.studio.runtime.domain.ai2graph.AiToGraphGenerateRequest;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * Assembly layer for the AI-to-Graph generation: resolves the selected model's credential
 * and runs the workflow generator, returning its envelope unchanged. The implementation
 * lands with the generator wiring; this skeleton only fixes the constructor signature.
 *
 * @since 1.0.0.3
 */

@Service
public class AiToGraphService {

	private final ModelManager modelManager;

	private final ProviderManager providerManager;

	private final AppService appService;

	public AiToGraphService(ModelManager modelManager, ProviderManager providerManager, AppService appService) {
		this.modelManager = modelManager;
		this.providerManager = providerManager;
		this.appService = appService;
	}

	/**
	 * Runs the generator for the requested instruction and returns its envelope.
	 * @param request Instruction plus the selected provider and model
	 * @return The generator envelope
	 */
	public Map<String, Object> generate(AiToGraphGenerateRequest request) {
		throw new UnsupportedOperationException("implemented in task 2");
	}

}
