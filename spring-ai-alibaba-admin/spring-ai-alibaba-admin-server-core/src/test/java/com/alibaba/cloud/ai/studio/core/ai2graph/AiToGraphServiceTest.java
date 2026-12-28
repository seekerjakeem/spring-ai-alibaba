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
import com.alibaba.cloud.ai.studio.generator.llm.LlmClient;
import com.alibaba.cloud.ai.studio.runtime.domain.ai2graph.AiToGraphGenerateRequest;
import com.alibaba.cloud.ai.studio.runtime.enums.ErrorCode;
import com.alibaba.cloud.ai.studio.runtime.exception.BizException;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link AiToGraphService} 的装配层测试：普通 JUnit + Mockito，不起 Spring 上下文。{@code ModelManager} 与
 * {@code ProviderManager} 用 Mockito 替身（两者都是 Spring 组件、真构造要数据库与 Redis）；驱动生成的模型走
 * {@link AiToGraphService} 的可注入 {@link LlmClientFactory}，测试交出下面的 {@link FakeModel}
 * ——所以整条生成流水线是真的，只有"模型"是脚本化的。
 *
 * <p>
 * 缺陷路径按 admin 语义断言（模型未启用 / 凭据缺 key / 缺 endpoint 都是 {@link BizException}），不是
 * {@code MODEL_ERROR}；生成失败的那两条走信封错误码。目录路径字段（{@code saagen.workspace-resources}）在普通
 * JUnit 下不被注入、保持 {@code null}——这正是"未配置目录"的语义；"配了路径但文件不存在"那条用例直接给字段赋值。
 *
 * <p>
 * 服务的 warn 日志用 logback 的 {@link ListAppender} 捕获（admin 侧最常见的手法是 Spring Boot 的
 * {@code OutputCaptureExtension}，但那个扩展要起一次 Spring 测试上下文；这里要的只是"日志被发出"这一条行为，
 * 直接用 logback 更轻）。
 */
class AiToGraphServiceTest {

	/** 假计划用的应用名（断言信封的 {@code app_name} 与它一致）。 */
	private static final String APP_NAME = "Daily Digest";

	private static final String PROVIDER = "9ec8c04a";

	private static final String MODEL_ID = "GLM-5.3-Flash";

	private static final String ENDPOINT = "https://open.bigmodel.cn/api/paas/v4";

	private static final String API_KEY = "test-api-key";

	/** 测试用指令（任何非空文本都可以，模型是脚本化的）。 */
	private static final String INSTRUCTION = "总结今天的新闻";

	/** 假 Builder 给 LLM 节点写的提示词；用例 7 拿它证明信封里的 config 就是这次模型跑出来的那份。 */
	private static final String CLAIMED_LLM_PROMPT = "总结今天的头条。";

	/** 不可能存在的目录文件路径（用例：配了路径却找不到文件时要记 warn）。 */
	private static final String MISSING_RESOURCES_PATH = "/tmp/ai-to-graph-no-such-workspace-resources.json";

	/**
	 * 预算为 1 时，一次失败尝试的模型调用数（模型恒回非 JSON 的那条用例实测）：Planner 自己 2 次
	 * （原始调用 + 一次纠正重试，见 {@code LlmInvoker} 的解析层预算），而 Builder 一次都没有——Planner 从没
	 * 产出过 JSON，流水线根本走不到 Builder。把预算改回 3 时整轮会变成 6（每轮轨迹相同），所以这条断言是真的
	 * 钉子，而不是恒真的装饰。
	 */
	private static final int CALLS_OF_ONE_FAILING_ATTEMPT = 2;

	/**
	 * Planner 计划：Start → LLM → End 三步，参照 generator-core 的 {@code AdminEndToEndTest.PLAN} 形态，节点 id 与
	 * 应用名换成这个测试自己的（不含 {@code node_outputs} 等可选段）。
	 */
	private static final String PLAN = """
			{"title":"Daily Digest","description":"Summarize the day's headlines.","app_name":"Daily Digest","icon":"📰",
			 "start_inputs":[{"variable":"topic","label":"Topic","type":"String"}],
			 "nodes":[{"id":"node1","label":"Start","node_type":"Start","purpose":"Collect the topic."},
			  {"id":"node2","label":"Summarize","node_type":"LLM","purpose":"Summarize the headlines about the topic."},
			  {"id":"node3","label":"End","node_type":"End","purpose":"Return the summary."}],
			 "edges":[{"source":"node1","target":"node2"},{"source":"node2","target":"node3"}]}
			""";

	/**
	 * 逐节点的 Builder 回复 config（照 {@code AdminEndToEndTest.CONFIGS} 的最小通过形态）：Start 声明输出
	 * {@code topic}；LLM 故意写一个别的模型（装配层必须把它盖成选定模型，否则校验会报 {@code UNKNOWN_RESOURCE}）；
	 * End 引用 LLM 的输出。
	 */
	private static final Map<String, String> CONFIGS = Map.of(
			"node1", "{\"input_params\":[],\"output_params\":[{\"key\":\"topic\",\"type\":\"String\",\"desc\":\"Topic\"}],\"node_param\":{}}",
			"node2", "{\"input_params\":[],\"output_params\":[],\"node_param\":{\"sys_prompt_content\":\"You are a news editor.\","
					+ "\"prompt_content\":\"" + CLAIMED_LLM_PROMPT + "\","
					+ "\"model_config\":{\"model_id\":\"whatever\",\"provider\":\"x\",\"mode\":\"chat\"}}}",
			"node3", "{\"input_params\":[],\"output_params\":[],\"node_param\":{\"output_type\":\"text\","
					+ "\"text_template\":\"${node2.output}\",\"json_params\":[]}}");

	private ModelManager modelManager;

	private ProviderManager providerManager;

	@BeforeEach
	void setUp() {
		modelManager = mock(ModelManager.class);
		providerManager = mock(ProviderManager.class);
	}

	@Test
	void generateReturnsNonEmptyConfigOnHappyPath() {
		stubEnabledModel();
		stubCredential(ENDPOINT, API_KEY);
		RecordingFactory factory = recordingFactory(FakeModel.Mode.NORMAL);

		Map<String, Object> envelope = serviceWithFactory(factory).generate(request(INSTRUCTION));

		assertEquals(List.of(), envelope.get("errors"));
		assertEquals("", envelope.get("error"));
		assertEquals(APP_NAME, envelope.get("app_name"));
		List<?> nodes = (List<?>) config(envelope).get("nodes");
		assertFalse(nodes.isEmpty(), "the generated config must carry the planned nodes");
	}

	@Test
	void rejectsModelNotEnabledInWorkspace() {
		when(modelManager.queryEnabledModelEntities()).thenReturn(List.of());

		BizException exception = assertThrows(BizException.class,
				() -> serviceWithFactory(recordingFactory(FakeModel.Mode.NORMAL)).generate(request(INSTRUCTION)));

		assertEquals(ErrorCode.INVALID_PARAMS.getCode(), exception.getError().getCode());
		assertTrue(exception.getError().getMessage().contains("model_id"), exception.getError().getMessage());
	}

	/**
	 * 同 provider、同 model_id 但类型不是 llm（例如一个已启用的 embedding / rerank 模型）必须同样按"未启用"
	 * 拒：否则它会通过工作区检查被当成驱动模型，最后以生成器的 {@code MODEL_ERROR} 信封暴露——那正是设计反目标
	 * 里写的"掩盖真实原因"。文案与错误码跟"没这条目"完全一致，不给用户多一个文案分叉。
	 */
	@Test
	void rejectsEnabledModelWhoseTypeIsNotLlm() {
		ModelEntity entity = enabledModelEntity("embedding");
		when(modelManager.queryEnabledModelEntities()).thenReturn(List.of(entity));

		BizException exception = assertThrows(BizException.class,
				() -> serviceWithFactory(recordingFactory(FakeModel.Mode.NORMAL)).generate(request(INSTRUCTION)));

		assertEquals(ErrorCode.INVALID_PARAMS.getCode(), exception.getError().getCode());
		assertTrue(exception.getError().getMessage().contains("model_id"), exception.getError().getMessage());
	}

	/** 库里的 type 缺省就是 llm：类型留空的条目必须照常通过（`ModelManager` 不保证这个字段总被写）。 */
	@Test
	void acceptsEnabledModelWithNoTypeAtAll() {
		ModelEntity entity = enabledModelEntity(null);
		when(modelManager.queryEnabledModelEntities()).thenReturn(List.of(entity));
		stubCredential(ENDPOINT, API_KEY);

		Map<String, Object> envelope = serviceWithFactory(recordingFactory(FakeModel.Mode.NORMAL))
			.generate(request(INSTRUCTION));

		assertEquals(List.of(), envelope.get("errors"));
	}

	/**
	 * 大写 {@code LLM} 也必须放行：建表 DDL 给 {@code type} 的列默认值就是大写的 {@code 'LLM'}，手工 SQL 插入
	 * 的行会吃这个默认值。只比小写会把这种行误判成"未启用的模型"，而那句提示指错了方向（真实原因是类型大小写）。
	 */
	@Test
	void acceptsEnabledModelWhoseTypeIsUpperCaseLlm() {
		ModelEntity entity = enabledModelEntity("LLM");
		when(modelManager.queryEnabledModelEntities()).thenReturn(List.of(entity));
		stubCredential(ENDPOINT, API_KEY);

		Map<String, Object> envelope = serviceWithFactory(recordingFactory(FakeModel.Mode.NORMAL))
			.generate(request(INSTRUCTION));

		assertEquals(List.of(), envelope.get("errors"));
	}

	/** provider 为 null 时不能 NPE（那会变成 500 而不是参数错误）：按"不匹配"处理即可。 */
	@Test
	void rejectsNullProviderAsAMissingModelInsteadOfThrowingANullPointerException() {
		ModelEntity entity = enabledModelEntity("llm");
		when(modelManager.queryEnabledModelEntities()).thenReturn(List.of(entity));
		AiToGraphGenerateRequest blankProvider = request(INSTRUCTION);
		blankProvider.setProvider(null);

		BizException exception = assertThrows(BizException.class,
				() -> serviceWithFactory(recordingFactory(FakeModel.Mode.NORMAL)).generate(blankProvider));

		assertEquals(ErrorCode.INVALID_PARAMS.getCode(), exception.getError().getCode());
		assertTrue(exception.getError().getMessage().contains("model_id"), exception.getError().getMessage());
	}

	@Test
	void rejectsProviderWithoutApiKey() {
		stubEnabledModel();
		stubCredential(ENDPOINT, "   ");

		BizException exception = assertThrows(BizException.class,
				() -> serviceWithFactory(recordingFactory(FakeModel.Mode.NORMAL)).generate(request(INSTRUCTION)));

		assertEquals(ErrorCode.INVALID_PARAMS.getCode(), exception.getError().getCode());
		assertTrue(exception.getError().getMessage().contains("apikey"), exception.getError().getMessage());
	}

	@Test
	void rejectsProviderWithoutEndpoint() {
		stubEnabledModel();
		stubCredential("", API_KEY);

		BizException exception = assertThrows(BizException.class,
				() -> serviceWithFactory(recordingFactory(FakeModel.Mode.NORMAL)).generate(request(INSTRUCTION)));

		assertEquals(ErrorCode.INVALID_PARAMS.getCode(), exception.getError().getCode());
		assertTrue(exception.getError().getMessage().contains("endpoint"), exception.getError().getMessage());
	}

	@Test
	void returnsErrorsEnvelopeWhenModelKeepsFailing() {
		stubEnabledModel();
		stubCredential(ENDPOINT, API_KEY);
		RecordingFactory factory = recordingFactory(FakeModel.Mode.INVALID_JSON);

		Map<String, Object> envelope = serviceWithFactory(factory).generate(request(INSTRUCTION));

		List<Map<String, Object>> errors = errors(envelope);
		assertFalse(errors.isEmpty(), "a model that never returns JSON must fail through the envelope");
		assertTrue(errors.stream().anyMatch(error -> "INVALID_JSON".equals(error.get("code"))),
				() -> "error codes: " + errors);
	}

	/**
	 * 交互路径的外层预算就是 1：模型恒回非 JSON 时（每一轮都会被拒），整轮只跑一遍完整尝试，共
	 * {@link #CALLS_OF_ONE_FAILING_ATTEMPT} 次模型调用；把预算改回 3，整轮读数会变成 3 倍（每轮轨迹相同）。
	 *
	 * <p>
	 * 事实订正（曾写错过）：客户端的 {@code create} 每次 {@code generate()} 只被调用<b>一次</b>（在跑预算循环
	 * 之前），所以这里两个读数本来就是同一个值——{@link RecordingFactory#callsAcrossAllCreatedClients()} 不是
	 * 第二个"更重的"钉子，它只是把"整轮一共调了几次模型"的读法写明白，两者不会分叉。因此请勿据此把工厂改成
	 * "每轮新建客户端"——生产不是那样，改了反而失真。
	 */
	@Test
	void runsExactlyOneAttemptForTheInteractivePath() {
		stubEnabledModel();
		stubCredential(ENDPOINT, API_KEY);
		RecordingFactory factory = recordingFactory(FakeModel.Mode.INVALID_JSON);

		serviceWithFactory(factory).generate(request(INSTRUCTION));

		assertEquals(CALLS_OF_ONE_FAILING_ATTEMPT, factory.created.calls,
				"one attempt = a planner call plus its one corrective retry");
		// 与上面同值：整轮只调了一次 create，所以"所有被创建过的客户端"就是同一个
		assertEquals(CALLS_OF_ONE_FAILING_ATTEMPT, factory.callsAcrossAllCreatedClients(),
				"the whole run must not retry: with a budget of 3 this reading would be 3x");
	}

	/**
	 * 配了目录路径却找不到文件：按"没有目录"继续生成（不抛异常），并记一条 warn——路径敲错是最容易犯的配置
	 * 错误，静默降级会让人无从排查。日志经 logback 的 {@link ListAppender} 捕获，断言只落在"warn 被发出且点了
	 * 那三个字"。注意角色的另一个半边（路径为空时不记这条 warn）也在断言里：未配置是正常状态，不该刷噪音。
	 */
	@Test
	void warnsWhenTheConfiguredResourcesFileIsMissing() {
		stubEnabledModel();
		stubCredential(ENDPOINT, API_KEY);
		RecordingFactory factory = recordingFactory(FakeModel.Mode.NORMAL);
		AiToGraphService service = serviceWithFactory(factory);
		service.workspaceResourcesPath = MISSING_RESOURCES_PATH;
		ListAppender<ILoggingEvent> appender = captureAiToGraphLogs();
		try {
			Map<String, Object> envelope = service.generate(request(INSTRUCTION));

			assertTrue(hasWarnAbout(appender, "not found"), logMessages(appender));
			assertFalse(hasWarnAbout(appender, "failed to load"), logMessages(appender));
			// 目录按 null 传的可见后果：没有目录 → 不做目录类校验 → 生成照常成功
			assertEquals(List.of(), errors(envelope));
		}
		finally {
			detach(appender);
		}
	}

	/**
	 * 目录路径为空（未配置）时不记那条 warn：未配置目录是正常状态，不是异常。防止"给空值也刷 warn"的过度告警。
	 */
	@Test
	void doesNotWarnWhenNoResourcesPathIsConfigured() {
		stubEnabledModel();
		stubCredential(ENDPOINT, API_KEY);
		ListAppender<ILoggingEvent> appender = captureAiToGraphLogs();
		try {
			serviceWithFactory(recordingFactory(FakeModel.Mode.NORMAL)).generate(request(INSTRUCTION));

			assertFalse(hasWarnAbout(appender, "not found"), logMessages(appender));
		}
		finally {
			detach(appender);
		}
	}

	@Test
	void returnsEmptyInstructionErrorWithoutCallingTheModel() {
		stubEnabledModel();
		stubCredential(ENDPOINT, API_KEY);
		RecordingFactory factory = recordingFactory(FakeModel.Mode.NORMAL);

		Map<String, Object> envelope = serviceWithFactory(factory).generate(request("   "));

		assertTrue(errors(envelope).stream().anyMatch(error -> "EMPTY_INSTRUCTION".equals(error.get("code"))),
				() -> "error codes: " + errors(envelope));
		// 边界守卫在流水线入口，任何模型调用之前
		assertEquals(0, factory.created.calls);
	}

	@Test
	void usesTheSelectedModelTripleAsTheDrivingModel() {
		stubEnabledModel();
		stubCredential(ENDPOINT, API_KEY);
		RecordingFactory factory = recordingFactory(FakeModel.Mode.NORMAL);

		Map<String, Object> envelope = serviceWithFactory(factory).generate(request(INSTRUCTION));

		// 驱动生成的模型标识就是选定的 model_id（工厂收到的第三个参数）
		assertEquals(MODEL_ID, factory.modelId);
		Map<String, Object> llmNode = llmNode(envelope);
		Map<String, Object> nodeParam = nodeParam(llmNode);
		Map<String, Object> modelConfig = nodeParam.get("model_config") instanceof Map<?, ?> map
				? castMap(map) : null;
		assertEquals(PROVIDER, modelConfig.get("provider"));
		assertEquals(MODEL_ID, modelConfig.get("model_id"));
		// 信封里就是这次跑出来的 config（假 Builder 写的水印提示词原样出现在 LLM 节点上）
		assertEquals(CLAIMED_LLM_PROMPT, nodeParam.get("prompt_content"));
	}

	/**
	 * 凭据里的 endpoint <b>原样</b>交给客户端工厂：装配层不做"剥 {@code /v1}"或"对 {@code /v4} 改走根级路径"
	 * 的改写（那套是 {@code ModelFactory} 给 Spring AI 客户端补版本段用的，生成器的客户端自己拼
	 * {@code /chat/completions}）。这条钉子防的是以后有人把两套规则"统一"掉。
	 */
	@Test
	void passesTheCredentialEndpointVerbatimToTheClientFactory() {
		stubEnabledModel();
		stubCredential(ENDPOINT, API_KEY);
		RecordingFactory factory = recordingFactory(FakeModel.Mode.NORMAL);

		serviceWithFactory(factory).generate(request(INSTRUCTION));

		assertEquals(ENDPOINT, factory.baseUrl);
	}

	// —— 替身与断言辅助 ——

	/** 该 provider + model 的启用条目；{@code type} 传 {@code null} 表示库里没写这个字段。 */
	private static ModelEntity enabledModelEntity(String type) {
		ModelEntity entity = new ModelEntity();
		entity.setProvider(PROVIDER);
		entity.setModelId(MODEL_ID);
		entity.setType(type);
		entity.setEnable(true);
		return entity;
	}

	private void stubEnabledModel() {
		when(modelManager.queryEnabledModelEntities()).thenReturn(List.of(enabledModelEntity("llm")));
	}

	/**
	 * 装配服务的构造器是包内可见的（Spring 只认带 {@code @Autowired} 的那个），测试与本测试同包、直接 new。
	 */
	private AiToGraphService serviceWithFactory(LlmClientFactory factory) {
		return new AiToGraphService(modelManager, providerManager, factory);
	}

	private void stubCredential(String endpoint, String apiKey) {
		ModelCredential credential = new ModelCredential();
		credential.setEndpoint(endpoint);
		credential.setApiKey(apiKey);
		ProviderConfigInfo info = new ProviderConfigInfo();
		info.setProvider(PROVIDER);
		info.setCredential(credential);
		when(providerManager.getProviderDetail(PROVIDER, false)).thenReturn(info);
	}

	/** 挂一个 logback appender 到 {@link AiToGraphService} 的 logger 上，收它这次调用发出的日志。 */
	private static ListAppender<ILoggingEvent> captureAiToGraphLogs() {
		Logger logger = (Logger) LoggerFactory.getLogger(AiToGraphService.class);
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		logger.addAppender(appender);
		return appender;
	}

	private static void detach(ListAppender<ILoggingEvent> appender) {
		((Logger) LoggerFactory.getLogger(AiToGraphService.class)).detachAppender(appender);
	}

	private static boolean hasWarnAbout(ListAppender<ILoggingEvent> appender, String text) {
		return appender.list.stream()
			.anyMatch(event -> event.getLevel().toString().equals("WARN")
					&& event.getFormattedMessage().contains(text));
	}

	private static String logMessages(ListAppender<ILoggingEvent> appender) {
		return appender.list.stream().map(event -> event.getLevel() + " " + event.getFormattedMessage())
			.toList()
			.toString();
	}

	private RecordingFactory recordingFactory(FakeModel.Mode mode) {
		return new RecordingFactory(mode);
	}

	private static AiToGraphGenerateRequest request(String instruction) {
		AiToGraphGenerateRequest request = new AiToGraphGenerateRequest();
		request.setInstruction(instruction);
		request.setProvider(PROVIDER);
		request.setModelId(MODEL_ID);
		return request;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> config(Map<String, Object> envelope) {
		return (Map<String, Object>) envelope.get("config");
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> errors(Map<String, Object> envelope) {
		return (List<Map<String, Object>>) envelope.get("errors");
	}

	private static Map<String, Object> llmNode(Map<String, Object> envelope) {
		List<?> nodes = (List<?>) config(envelope).get("nodes");
		return nodes.stream()
			.map(AiToGraphServiceTest::castMap)
			.filter(node -> "LLM".equals(node.get("type")))
			.findFirst()
			.orElseThrow(() -> new AssertionError("no LLM node in the generated config: " + nodes));
	}

	private static Map<String, Object> nodeParam(Map<String, Object> node) {
		return castMap(castMap(node.get("config")).get("node_param"));
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> castMap(Object value) {
		return (Map<String, Object>) value;
	}

	/**
	 * 注入的工厂：记下服务交给它的 {@code baseUrl} / {@code modelId}，并交出一个 {@link FakeModel}
	 * （用例 7 与端点钉子都靠这些记录）。
	 *
	 * <p>
	 * 事实订正：{@code create} 每次 {@code generate()} 只被调用<b>一次</code>（生产在跑预算循环之前就造好客户端，
	 * 见 {@code AiToGraphService} 第 3 步），所以这里 {@code createdClients} 实际恒为单元素，
	 * {@link #callsAcrossAllCreatedClients()} 与 {@code created.calls} 恒为同一个值——保留列表只是让"整轮一共调了
	 * 几次模型"这个读法有个明确入口，不代表生产会每轮新建客户端。
	 */
	private static final class RecordingFactory implements LlmClientFactory {

		private final FakeModel.Mode mode;

		private final List<FakeModel> createdClients = new ArrayList<>();

		private FakeModel created;

		private String baseUrl;

		private String modelId;

		RecordingFactory(FakeModel.Mode mode) {
			this.mode = mode;
		}

		@Override
		public LlmClient create(String baseUrl, String apiKey, String modelId) {
			this.baseUrl = baseUrl;
			this.modelId = modelId;
			this.created = new FakeModel(modelId, mode);
			this.createdClients.add(created);
			return created;
		}

		/** 本次生成一共发生了几次模型调用（被创建出来的假模型实例的计数之和）。 */
		int callsAcrossAllCreatedClients() {
			return createdClients.stream().mapToInt(client -> client.calls).sum();
		}

	}

	/**
	 * 脚本化假模型（generator-core 测试夹具 {@code ScriptedModel} 识别规则的简化移植，那边是 test 作用域、跨模块
	 * 引不到）：
	 *
	 * <p>
	 * 识别规则：system 消息内容含小写 {@code workflow planner} → 回 {@link #PLAN}（Planner 调用）；否则在全部消息里
	 * 找带 {@code # Target node} 段的那条（user 提示词，不是 system 里那段 {@code # Target node schema}），只在
	 * 该段里按 {@code id=<节点 id>, type=} 认目标节点 → 回 {@code {"config": …}}（Builder 调用）。整条提示词里找
	 * 会串节点（{@code # Declared outputs} 段也列别的节点的 {@code id=…, type=…}），所以只认那一段；某条消息的
	 * 段里认不出就继续看下一条，全都认不出才报 {@link AssertionError}（脚本写错要炸在测试里，不能静默回错配置）。
	 * {@link Mode#INVALID_JSON} 时不认阶段、一律回非 JSON 文本——"模型恒回非 JSON"的信封用例用。
	 */
	private static final class FakeModel implements LlmClient {

		private enum Mode {

			/** 正常：Planner 回计划、Builder 按目标节点回 config。 */
			NORMAL,

			/** 恒回非 JSON：走 {@code INVALID_JSON} 信封。 */
			INVALID_JSON

		}

		private final String modelName;

		private final Mode mode;

		private int calls;

		FakeModel(String modelName, Mode mode) {
			this.modelName = modelName;
			this.mode = mode;
		}

		@Override
		public String model() {
			return modelName;
		}

		@Override
		public LlmResponse chat(List<Message> messages, Map<String, Object> params) {
			calls++;
			if (mode == Mode.INVALID_JSON) {
				return new LlmResponse("not a json object", 0, 0);
			}
			String system = messages.get(0).content();
			if (system != null && system.toLowerCase(Locale.ROOT).contains("workflow planner")) {
				return new LlmResponse(PLAN, 0, 0);
			}
			return new LlmResponse("{\"config\":" + CONFIGS.get(targetNodeId(messages)) + "}", 0, 0);
		}

		/** 目标节点识别：逐个消息找 {@code # Target node} 段，段里按 {@code id=<id>, type=} 命中配置表的键。 */
		private String targetNodeId(List<Message> messages) {
			for (Message message : messages) {
				String content = message.content();
				if (content == null || !content.contains("# Target node")) {
					continue;
				}
				int sectionStart = content.indexOf("# Target node");
				int next = content.indexOf("\n# ", sectionStart);
				String section = content.substring(sectionStart, next < 0 ? content.length() : next);
				for (String nodeId : CONFIGS.keySet()) {
					if (section.contains("id=" + nodeId + ", type=")) {
						return nodeId;
					}
				}
			}
			throw new AssertionError("no scripted config matches any id=<id>, type= in any '# Target node' section");
		}

	}

}
