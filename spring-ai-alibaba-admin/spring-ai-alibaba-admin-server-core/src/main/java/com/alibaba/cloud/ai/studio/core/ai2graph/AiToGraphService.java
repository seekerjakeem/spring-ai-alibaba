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

import com.alibaba.cloud.ai.studio.core.base.entity.ModelEntity;
import com.alibaba.cloud.ai.studio.core.base.manager.ModelManager;
import com.alibaba.cloud.ai.studio.core.base.manager.ProviderManager;
import com.alibaba.cloud.ai.studio.core.model.llm.domain.ModelCredential;
import com.alibaba.cloud.ai.studio.core.model.llm.domain.ProviderConfigInfo;
import com.alibaba.cloud.ai.studio.generator.admin.AdminEngine;
import com.alibaba.cloud.ai.studio.generator.admin.AdminPromptTemplates;
import com.alibaba.cloud.ai.studio.generator.generator.GenerationRequest;
import com.alibaba.cloud.ai.studio.generator.generator.ModelSelection;
import com.alibaba.cloud.ai.studio.generator.generator.builder.BuilderLoop;
import com.alibaba.cloud.ai.studio.generator.generator.builder.WorkspaceResources;
import com.alibaba.cloud.ai.studio.generator.generator.catalog.ToolCatalogueEntry;
import com.alibaba.cloud.ai.studio.generator.llm.LlmClient;
import com.alibaba.cloud.ai.studio.runtime.domain.ai2graph.AiToGraphGenerateRequest;
import com.alibaba.cloud.ai.studio.runtime.enums.ErrorCode;
import com.alibaba.cloud.ai.studio.runtime.exception.BizException;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Assembly layer for the AI-to-Graph generation: resolves the selected model's credential,
 * builds the generator's model client, assembles the {@link GenerationRequest} and runs the
 * retry loop, returning the generator envelope unchanged.
 *
 * <p>
 * The service owns nothing of the generation itself: the pipeline can be a multi-minute
 * synchronous call, and every generation failure (model error, structural rejection) is
 * reported through the envelope rather than thrown, so the caller can surface the
 * machine-readable codes.
 *
 * @since 1.0.0.3
 */

@Slf4j
@Service
public class AiToGraphService {

	/** Node-builder concurrency, aligned with the CLI's {@code NODE_BUILDER_MAX_WORKERS}. */
	private static final int NODE_BUILDER_MAX_WORKERS = 4;

	/**
	 * Conversation reply language forwarded to the prompts.
	 */
	private static final String REPLY_LANGUAGE = "zh-CN";

	/**
	 * 交互路径的外层重试预算：只跑一次。
	 *
	 * <p>
	 * 为什么是 1：一次生成最坏是 3 倍的墙钟时间（外层每次尝试内部还有多次模型调用），而用户就在页面上等着；
	 * "自动多试几轮"看起来友好，实际代价是让一次请求的耗时不可控。一次失败即按结构化错误返回，用户改一句话
	 * 重点一次，重试权交回用户手里。CLI 的 3 次预算不动（那是离线批处理，没有人在同步等待）。
	 *
	 * <p>
	 * 行为差异要说清：预算为 1 时 {@link BuilderLoop} 仍会用<b>原指令</b>跑一次完整流水线（守卫 → Planner →
	 * Builder → 校验），只是不再有第二轮——纠正重试的那段指引文本因此不会出现在任何提示词里。不是"跳过流水线"。
	 */
	private static final int MAX_GENERATION_ATTEMPTS = 1;

	/** Selected-model mode: the generator is single-mode (workflow / chat). */
	private static final String MODEL_MODE = "chat";

	private final ModelManager modelManager;

	private final ProviderManager providerManager;

	private final LlmClientFactory llmClientFactory;

	/**
	 * Workspace resource catalogue path ({@code saagen.workspace-resources}); blank means
	 * "no catalogue" — knowledge-base and tool checks stay off.
	 */
	// 包内可见（不是 private）：同包的测试要直接赋值这个字段来钉"配了路径但文件不存在"的行为，
	// 不值得为它包一层 setter。
	@Value("${saagen.workspace-resources:}")
	String workspaceResourcesPath;

	public AiToGraphService(ModelManager modelManager, ProviderManager providerManager) {
		this(modelManager, providerManager, LlmClientFactory.openAiCompat());
	}

	public AiToGraphService(ModelManager modelManager, ProviderManager providerManager,
			LlmClientFactory llmClientFactory) {
		this.modelManager = modelManager;
		this.providerManager = providerManager;
		this.llmClientFactory = llmClientFactory;
	}

	/**
	 * Runs the generator for the requested instruction and returns its envelope.
	 * @param request Instruction plus the selected provider and model
	 * @return The generator envelope {@code {config, app_name, icon, message, error, errors}}
	 * @throws BizException the selected model is not an enabled workspace model, or its
	 * provider credential is unusable
	 */
	public Map<String, Object> generate(AiToGraphGenerateRequest request) {
		String provider = request.getProvider();
		String modelId = request.getModelId();

		// 1. 选定模型必须是当前工作区启用的模型。按 provider + model_id 精确匹配（模型标识可能在不同
		// provider 下重名，只比 model_id 会串台）；type 不参与判定——库里这个字段缺省就是 llm。
		checkModelEnabled(provider, modelId);

		// 2. 取驱动模型的凭据（mask=false 才会解密出真实 apiKey）。凭据不完整在这里就拒，
		// 让它以 admin 的参数错误报出去，而不是掉进生成流水线、最后被当成"模型调用失败"。
		ModelCredential credential = resolveCredential(provider);

		// 3. 构造驱动生成的客户端。endpoint 原样使用、不做任何路径改写：ModelFactory.buildOpenAiApi
		// 那套"剥 /v1、或对 /v4 改走根级路径"的规则是给 Spring AI 客户端补版本段用的（那个客户端会自己加
		// /v1），而生成器的 OpenAiCompatClient 是直接拼 /chat/completions（OpenAiCompatClient:130）。
		// 两套规则不同，不要"统一"：本机 GLM 的 endpoint https://open.bigmodel.cn/api/paas/v4 正因原样
		// 拼接才得到正确的 .../v4/chat/completions；照 ModelFactory 剥掉版本段反而会拼错。endpoint 填成
		// 根地址（如 https://api.deepseek.com）会 404，那是工作区配置该管的事，这里不补救。
		LlmClient llm = llmClientFactory.create(credential.getEndpoint(), credential.getApiKey(), modelId);
		log.info("AI to Graph: provider={} model={} driving generation", provider, modelId);

		// 4. 目录：只读工作区导出文件里的知识库与工具；模型目录是库里的实时数据（第 1 步），不从这里取，
		// 免得文件与库漂移把合法模型误拒。
		WorkspaceResources resources = loadWorkspaceResources();
		List<Map<String, Object>> knowledgeBases = resources == null ? null : resources.knowledgeBases();
		List<ToolCatalogueEntry> toolEntries = resources == null ? null : resources.tools();

		// 5. 组装生成请求。engine 必须与 selectedModel 同一个三元组，否则用模型的节点盖不上选定模型、
		// 结构校验会以 UNKNOWN_RESOURCE 整图失败。
		ModelSelection selected = new ModelSelection(provider, modelId, MODEL_MODE);
		String idealOutput = request.getIdealOutput() == null ? "" : request.getIdealOutput();
		GenerationRequest generationRequest = new GenerationRequest(request.getInstruction(), idealOutput, llm, Map.of(),
				null, selected, new AdminEngine(selected), new AdminPromptTemplates(), knowledgeBases, toolEntries,
				REPLY_LANGUAGE, NODE_BUILDER_MAX_WORKERS, null, null);

		// 6. 跑循环：预算 1 就是这一遍（见 MAX_GENERATION_ATTEMPTS 的取舍）。日志只记 provider / 模型 id /
		// 尝试次数 / 耗时——绝不记 prompt、模型原文或 apiKey。
		long startedAt = System.nanoTime();
		BuilderLoop.BuilderLoopResult loop = BuilderLoop.run(generationRequest, MAX_GENERATION_ATTEMPTS);
		log.info("AI to Graph: provider={} model={} succeeded={} attempts={} elapsedMs={}", provider, modelId,
				loop.succeeded(), loop.attempts().size(), (System.nanoTime() - startedAt) / 1_000_000);
		return loop.result().toMap();
	}

	/**
	 * The selected provider + model must be one of the workspace's enabled models.
	 * @param provider registered provider id
	 * @param modelId registered model identifier
	 */
	private void checkModelEnabled(String provider, String modelId) {
		for (ModelEntity entity : modelManager.queryEnabledModelEntities()) {
			if (provider.equals(entity.getProvider()) && modelId.equals(entity.getModelId())) {
				return;
			}
		}
		throw new BizException(ErrorCode.INVALID_PARAMS.toError("model_id", "model is not enabled in this workspace"));
	}

	/**
	 * The decrypted credential of the selected provider.
	 * @param provider registered provider id
	 * @return credential with a non-blank apiKey and endpoint
	 */
	private ModelCredential resolveCredential(String provider) {
		ProviderConfigInfo providerInfo = providerManager.getProviderDetail(provider, false);
		ModelCredential credential = providerInfo == null ? null : providerInfo.getCredential();
		if (credential == null || StringUtils.isBlank(credential.getApiKey())) {
			throw new BizException(ErrorCode.INVALID_PARAMS.toError("apikey", "api key is invalid."));
		}
		if (StringUtils.isBlank(credential.getEndpoint())) {
			throw new BizException(ErrorCode.INVALID_PARAMS.toError("endpoint", "endpoint is required for generation"));
		}
		return credential;
	}

	/**
	 * The workspace resource catalogue, or {@code null} for "no catalogue".
	 *
	 * <p>
	 * 取舍：目录文件读坏/写坏时只记一条 warn、按"没有目录"继续生成，不让整个功能瘫掉——目录类校验
	 * （知识库 / 工具）本来是可选项，宁可按放松的语义放行，也好过用户拿着一个配错的路径连生成都做不了。
	 * {@code WorkspaceResources.load} 读不出文件时抛 {@code UncheckedIOException}，顺带把解析出的
	 * JSON 结构不符抛的运行时异常也一并接住，两种都按"没有目录"处理。
	 * @return loaded catalogue, or {@code null} when unconfigured or unreadable
	 */
	private WorkspaceResources loadWorkspaceResources() {
		if (StringUtils.isBlank(workspaceResourcesPath)) {
			return null;
		}
		// 配了路径却找不到文件：和"文件存在但读坏"一样记一条 warn。路径敲错是目前最容易犯的配置错误，
		// 静默降级会让人以为"目录已生效、只是模型没生成检索节点"，根本无从排查。日志里只有路径原文。
		if (!Files.exists(Path.of(workspaceResourcesPath))) {
			log.warn("AI to Graph: workspace resources file not found at {}, continuing without a catalogue",
					workspaceResourcesPath);
			return null;
		}
		try {
			return WorkspaceResources.load(Path.of(workspaceResourcesPath));
		}
		catch (RuntimeException e) {
			log.warn("AI to Graph: failed to load workspace resources from {}, continuing without a catalogue",
					workspaceResourcesPath, e);
			return null;
		}
	}

}
