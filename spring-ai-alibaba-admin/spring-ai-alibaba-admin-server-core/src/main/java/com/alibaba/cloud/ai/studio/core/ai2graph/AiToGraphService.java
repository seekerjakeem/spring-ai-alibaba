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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 装配层：解析选定模型的凭据、构造生成器的模型客户端、组装 {@link GenerationRequest} 并跑一次生成，
 * 原样返回生成器的信封（{@code {config, app_name, icon, message, error, errors}}）。
 *
 * <p>
 * 本类不拥有生成过程本身：一次生成是同步的、可能跑几分钟，而所有生成失败（模型调用失败、结构校验拒绝）
 * 都走信封表达而不是抛异常——这样调用方才能把机器可读的错误码展示给用户。唯一会抛的是"选定的模型不可用"
 * 这类 admin 参数错误（{@link BizException}）。
 *
 * @since 1.0.0.3
 */

@Slf4j
@Service
public class AiToGraphService {

	/** 节点构建器并发上限，与 CLI 的 {@code NODE_BUILDER_MAX_WORKERS} 对齐。 */
	private static final int NODE_BUILDER_MAX_WORKERS = 4;

	/** 会话回复语言（BCP-47），进提示词。 */
	private static final String REPLY_LANGUAGE = "zh-CN";

	/**
	 * 交互路径的外层生成预算：只跑一次。
	 *
	 * <p>
	 * 为什么是 1：一次生成最坏是 3 倍的墙钟时间（外层每次尝试内部还有多次模型调用），而用户就在页面上等着；
	 * "自动多试几轮"看起来友好，实际代价是让一次请求的耗时不可控。一次失败即按结构化错误返回，用户改一句话
	 * 重点一次，重试权交回用户手里。CLI 的 3 次预算不动（那是离线批处理，没有人在同步等待）。
	 *
	 * <p>
	 * 名字刻意<b>不</b>叫 {@code MAX_GENERATION_ATTEMPTS}：那个名字是
	 * {@link BuilderLoop#MAX_GENERATION_ATTEMPTS}（= 3）的预算名，两个值在本类是要<b>分开</b>的。若沿用同名，
	 * 后来者看到 `BuilderLoop.run(req, MAX_GENERATION_ATTEMPTS)` 会以为"用的是循环自己的预算"，最自然的
	 * "修正"就是把它改回 3，静默推翻这次裁决。
	 *
	 * <p>
	 * 行为差异要说清：预算为 1 时 {@link BuilderLoop} 仍会用<b>原指令</b>跑一次完整流水线（守卫 → Planner →
	 * Builder → 校验），只是不再有第二轮——纠正重试的那段指引文本因此不会出现在任何提示词里，不是"跳过流水线"。
	 */
	private static final int INTERACTIVE_GENERATION_ATTEMPTS = 1;

	/** 选定模型的模式：生成器是单模式（workflow / chat）。 */
	private static final String MODEL_MODE = "chat";

	/** 模型类型的合法取值：只有 llm 类型的注册模型能驱动生成。 */
	private static final String LLM_MODEL_TYPE = "llm";

	private final ModelManager modelManager;

	private final ProviderManager providerManager;

	private final LlmClientFactory llmClientFactory;

	/**
	 * 工作区资源目录文件路径（{@code saagen.workspace-resources}）；留空表示"无目录"——知识库与工具相关的
	 * 目录校验全部关闭。
	 */
	// 包内可见（不是 private）：同包的测试要直接赋值这个字段来钉"配了路径但文件不存在"的行为，
	// 不值得为它包一层 setter。
	@Value("${saagen.workspace-resources:}")
	String workspaceResourcesPath;

	/**
	 * Spring 注入用的构造器（Spring 唯一看得见的候选，见注解说明）。
	 *
	 * <p>
	 * 为什么必须显式标 {@link Autowired}：本类<b>曾经</b>有两个 public 构造器、且谁都没标注解，于是 Spring 的
	 * {@code determineCandidateConstructors} 返回 null，回退到 {@code SimpleInstantiationStrategy}——那条路
	 * 要求无参构造器，本类没有，上下文刷新直接死在
	 * {@code Failed to instantiate [AiToGraphService]: No default constructor found}，整个 admin 起不来。
	 * 一个构造器时不写注解也能跑，两个就<b>必须</b>指定。注意"<b>只</b>把另一个收窄成包内可见"解决不了问题：
	 * 候选选择看的是注解（Spring 遍历 {@code getDeclaredConstructors}，可见性不参与筛选），收窄后两个构造器
	 * 依然都没有注解、候选依然为空。现在的做法是<b>注解 + 收窄</b>两者一起：注解让上面这个成为唯一候选，
	 * 收窄让下面那个在语义上不再像注入入口。
	 * @param modelManager 启用模型清单的来源
	 * @param providerManager 供应商凭据的来源
	 */
	@Autowired
	public AiToGraphService(ModelManager modelManager, ProviderManager providerManager) {
		this(modelManager, providerManager, LlmClientFactory.openAiCompat());
	}

	/**
	 * 可注入客户端工厂的构造器：给测试一个替换模型的接缝，将来换协议时也走这里。包内可见——Spring 只认上面
	 * 那个带 {@link Autowired} 的，这个不该成为注入候选。
	 * @param modelManager 启用模型清单的来源
	 * @param providerManager 供应商凭据的来源
	 * @param llmClientFactory 驱动生成用的客户端工厂
	 */
	AiToGraphService(ModelManager modelManager, ProviderManager providerManager, LlmClientFactory llmClientFactory) {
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

		// 1. 选定模型必须是当前工作区启用的模型，且类型是 llm。按 provider + model_id 精确匹配（模型标识可能
		// 在不同 provider 下重名，只比 model_id 会串台）；type 非空且不是 llm 时同样拒——否则一个"已启用的
		// 非对话模型"会通过这里、被当成驱动模型，最后以生成器的 MODEL_ERROR 信封暴露，掩盖真实原因（设计反目标）。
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

		// 6. 跑循环：预算 1 就是这一遍（见 INTERACTIVE_GENERATION_ATTEMPTS 的取舍）。日志只记 provider /
		// 模型 id / 尝试次数 / 耗时——绝不记 prompt、模型原文或 apiKey。
		long startedAt = System.nanoTime();
		BuilderLoop.BuilderLoopResult loop = BuilderLoop.run(generationRequest, INTERACTIVE_GENERATION_ATTEMPTS);
		log.info("AI to Graph: provider={} model={} succeeded={} attempts={} elapsedMs={}", provider, modelId,
				loop.succeeded(), loop.attempts().size(), (System.nanoTime() - startedAt) / 1_000_000);
		return loop.result().toMap();
	}

	/**
	 * 选定的 provider + model 必须是当前工作区启用的对话模型。
	 *
	 * <p>
	 * {@code type} 为空按 llm 处理（库里这个字段缺省就是 llm）；非空且不是 llm 时按"未启用"拒——同一句文案、
	 * 同一个错误码，不给用户多一个文案分叉。
	 * @param provider 注册的供应商 id
	 * @param modelId 注册的模型标识
	 */
	private void checkModelEnabled(String provider, String modelId) {
		for (ModelEntity entity : modelManager.queryEnabledModelEntities()) {
			// Objects.equals：provider 为 null 时不能用 equals 去调（会 NPE → 500，而这是参数错误）
			if (Objects.equals(provider, entity.getProvider()) && Objects.equals(modelId, entity.getModelId())
					&& isLlmModel(entity)) {
				return;
			}
		}
		throw new BizException(ErrorCode.INVALID_PARAMS.toError("model_id", "model is not enabled in this workspace"));
	}

	/**
	 * 类型是 llm（或库里没写类型时的缺省语义）。
	 *
	 * <p>
	 * 大小写不敏感：建表 DDL 给 {@code type} 的列默认值是<b>大写</b> {@code 'LLM'}
	 * （{@code docker/middleware/init/mysql/agentscope-schema.sql}），而应用自己写入的一律是小写 {@code 'llm'}
	 * （本机库现有 20 条 llm / 3 条 text_embedding / 1 条 rerank）。只比小写会把"手工 SQL 插入、吃了列默认值"
	 * 的那种行误判成"未启用的模型"，用户看到的是"模型没启用"这种指错方向的提示——所以两边都先 trim 再忽略
	 * 大小写比。将来若出现合法的非 llm 驱动模型类型（例如用 embedding 做规划），这里要改成白名单而不是
	 * "非 llm 即拒"。
	 */
	private static boolean isLlmModel(ModelEntity entity) {
		String type = entity.getType();
		return StringUtils.isBlank(type) || LLM_MODEL_TYPE.equalsIgnoreCase(type.strip());
	}

	/**
	 * 选定供应商的解密后凭据。
	 * @param provider 注册的供应商 id
	 * @return apiKey 与 endpoint 都非空白的凭据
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
	 * 工作区资源目录；"没有目录"时返回 {@code null}。
	 *
	 * <p>
	 * 取舍：目录文件读不出、路径本身不合法、或解析出的 JSON 结构不符时都只记一条 warn、按"没有目录"继续生成，
	 * 不让整个功能瘫掉——目录类校验（知识库 / 工具）本来是可选项，宁可按放松的语义放行，也好过用户拿着一个
	 * 配错的路径连生成都做不了。{@code Path.of} 也在 try 内：路径里带 NUL 这类字符会抛
	 * {@code InvalidPathException}（{@code RuntimeException} 的子类），放外面会逃成 500 而不是走这条取舍。
	 * 日志里只有路径原文。
	 * @return 读到目录返回它；未配置或读不出返回 {@code null}
	 */
	private WorkspaceResources loadWorkspaceResources() {
		if (StringUtils.isBlank(workspaceResourcesPath)) {
			return null;
		}
		try {
			Path path = Path.of(workspaceResourcesPath);
			// 配了路径却找不到文件：和"文件存在但读坏"一样记一条 warn。路径敲错是目前最容易犯的配置错误，
			// 静默降级会让人以为"目录已生效、只是模型没生成检索节点"，根本无从排查。
			if (!Files.exists(path)) {
				log.warn("AI to Graph: workspace resources file not found at {}, continuing without a catalogue",
						workspaceResourcesPath);
				return null;
			}
			return WorkspaceResources.load(path);
		}
		catch (RuntimeException e) {
			log.warn("AI to Graph: failed to load workspace resources from {}, continuing without a catalogue",
					workspaceResourcesPath, e);
			return null;
		}
	}

}
