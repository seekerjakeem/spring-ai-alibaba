package com.alibaba.cloud.ai.studio.generator.generator.invoke;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.alibaba.cloud.ai.studio.generator.generator.ErrorCode;
import com.alibaba.cloud.ai.studio.generator.jsonrepair.JsonRepairException;
import com.alibaba.cloud.ai.studio.generator.llm.LlmClient;
import com.alibaba.cloud.ai.studio.generator.llm.PermanentLlmException;
import com.alibaba.cloud.ai.studio.generator.llm.TransientLlmException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * {@link LlmInvoker} 的行为锚点：重试预算、退避时长、纠正消息的内容与位置。
 *
 * <p>
 * 期望值移植自 Dify {@code test_runner.py} 的 {@code TestWorkflowGeneratorTransientRetry} 与
 * {@code TestBoundedFragmentRecovery}，一个字都不改；实现与期望值冲突时修实现。
 *
 * <p>
 * 假模型是 {@link ScriptedLlm}，等待是只记录时长的 {@link RecordingSleeper}：全程不联网，也不真的退避。
 */
class LlmInvokerTest {

	/** Jackson 2.17.3 的 readTree(String) 抛受检异常，统一在 tree() 里包成 UncheckedIOException。 */
	private static final ObjectMapper JSON = new ObjectMapper();

	/** 每个用例一个新的记录器（JUnit 默认每个用例新建测试类实例），delays 不会跨用例累加。 */
	private final RecordingSleeper sleeper = new RecordingSleeper();

	private static final Consumer<Map<String, Object>> REQUIRE_CONFIG_OBJECT = parsed -> {
		if (!(parsed.get("config") instanceof Map)) throw new StageSchemaException("Builder node2", "missing 'config' object");
	};

	private static final Consumer<Map<String, Object>> NON_ASCII_SCHEMA_ERROR = parsed -> {
		throw new StageSchemaException("Builder node2", "缺少 config，标题=\"x\"，换行\n");
	};

	@Test void retriesTransientThenSucceeds() {
		ScriptedLlm llm = new ScriptedLlm().fail(new TransientLlmException("connection reset")).respond("ok");
		assertEquals("ok", LlmInvoker.invokeWithRetry(llm, msgs(), Map.of(), "Planner", sleeper).text());
		assertEquals(2, llm.calls); assertEquals(List.of(500L), sleeper.delays);
	}
	@Test void givesUpAfterThreeTransientAttempts() {
		ScriptedLlm llm = new ScriptedLlm().alwaysFail(new TransientLlmException("503 from upstream"));
		assertThrows(TransientLlmException.class, () -> LlmInvoker.invokeWithRetry(llm, msgs(), Map.of(), "Planner", sleeper));
		assertEquals(3, llm.calls); assertEquals(List.of(500L, 1500L), sleeper.delays);
	}
	@Test void doesNotRetryPermanentErrors() {
		ScriptedLlm llm = new ScriptedLlm().alwaysFail(new PermanentLlmException("bad key"));
		assertThrows(PermanentLlmException.class, () -> LlmInvoker.invokeWithRetry(llm, msgs(), Map.of(), "Planner", sleeper));
		assertEquals(1, llm.calls); assertTrue(sleeper.delays.isEmpty());
	}
	@Test void interruptDuringBackoffRestoresTheFlagAndStops() {
		ScriptedLlm llm = new ScriptedLlm().alwaysFail(new TransientLlmException("x"));
		Sleeper interrupting = millis -> { throw new InterruptedException("boom"); };
		try {
			assertThrows(TransientLlmException.class, () -> LlmInvoker.invokeWithRetry(llm, msgs(), Map.of(), "Planner", interrupting));
			assertTrue(Thread.interrupted());                // 取出并确认中断标志已被恢复
			assertEquals(1, llm.calls);
		} finally { Thread.interrupted(); }
	}
	@ParameterizedTest(name = "[{index}] {0} then {1} -> {2}") @CsvSource({"[],{},INVALID_SCHEMA", "{},[],INVALID_JSON", "[],[],INVALID_JSON"})
	void jsonAndConfigFailuresShareTwoAttempts(String first, String second, String code) {
		ScriptedLlm llm = new ScriptedLlm().respond(first).respond(second);
		RuntimeException e = assertThrows(RuntimeException.class,
				() -> LlmInvoker.invokeAndParseJson(llm, msgs(), Map.of(), "Builder node2", REQUIRE_CONFIG_OBJECT, null, sleeper));
		assertEquals(ErrorCode.valueOf(code), LlmInvoker.stageErrorToEnvelopeCode(e)); assertEquals(2, llm.calls);
	}
	@Test void invalidConfigCorrectsOnTheSecondAttempt() {
		ScriptedLlm llm = new ScriptedLlm().respond("{}").respond("{\"config\": {\"x\": 1}}");
		Map<String, Object> parsed = LlmInvoker.invokeAndParseJson(llm, msgs(), Map.of(), "Builder node2", REQUIRE_CONFIG_OBJECT, null, sleeper);
		assertEquals(tree("{\"config\": {\"x\": 1}}"), JSON.valueToTree(parsed)); assertEquals(2, llm.calls);
		List<LlmClient.Message> first = llm.messageLists.get(0), second = llm.messageLists.get(1);
		assertEquals(first.size() + 1, second.size()); assertEquals(first, second.subList(0, first.size()));
		LlmClient.Message correction = second.get(second.size() - 1);
		assertEquals("user", correction.role());
		JsonNode feedback = tree(correction.content());
		assertEquals(LlmInvoker.JSON_RETRY_HINT, feedback.get("instruction").asText()); assertEquals("Builder node2", feedback.get("stage").asText());
		assertEquals("INVALID_SCHEMA", feedback.get("code").asText());
		assertEquals("Builder node2 schema invalid: missing 'config' object", feedback.get("detail").asText());
	}
	@ParameterizedTest(name = "[{index}] {0}") @CsvSource({"[],list", "\"\"\"private-rejected-value\"\"\",str", "3.5,float", "7,int", "true,bool", "null,NoneType"})
	void nonObjectDetailUsesPythonTypeNames(String answer, String typeName) {
		ScriptedLlm llm = new ScriptedLlm().respond(answer);
		StageJsonException e = assertThrows(StageJsonException.class,
				() -> LlmInvoker.invokeAndParseJson(llm, msgs(), Map.of(), "Planner", null, null, sleeper));
		assertEquals("Planner JSON invalid: Non-object JSON: " + typeName, e.getMessage()); assertEquals(2, llm.calls);
		assertEquals("INVALID_JSON", tree(llm.lastMessageOfCall(2).content()).get("code").asText());
		assertEquals("Planner JSON invalid: Non-object JSON: " + typeName, tree(llm.lastMessageOfCall(2).content()).get("detail").asText());
	}
	@Test void rejectedResponseTextIsNeverEchoed() {
		ScriptedLlm llm = new ScriptedLlm().respond("\"private-rejected-value\"");
		StageJsonException e = assertThrows(StageJsonException.class,
				() -> LlmInvoker.invokeAndParseJson(llm, msgs(), Map.of(), "Builder node2", null, null, sleeper));
		String correction = llm.lastMessageOfCall(2).content();
		assertFalse(correction.contains("private-rejected-value")); assertFalse(String.valueOf(e.getMessage()).contains("private-rejected-value"));
		assertTrue(correction.contains("Non-object JSON: str"));
	}
	@Test void parserExceptionReportsOnlyItsClass() {
		Function<String, Object> throwing = t -> { throw new JsonRepairException("private-parser-response-body"); };
		ScriptedLlm llm = new ScriptedLlm().respond("anything");
		StageJsonException e = assertThrows(StageJsonException.class,
				() -> LlmInvoker.invokeAndParseJson(llm, msgs(), Map.of(), "Builder node2", null, throwing, sleeper));
		assertEquals("Builder node2 JSON invalid: JSON parse failed: JsonRepairException", e.getMessage()); assertEquals(2, llm.calls);
		assertFalse(llm.lastMessageOfCall(2).content().contains("private-parser-response-body"));
	}
	@Test void emptyAnswerUsesTheCorrectiveRetry() {
		ScriptedLlm llm = new ScriptedLlm().respond("").respond("{\"a\": 1}");
		assertEquals(tree("{\"a\": 1}"), JSON.valueToTree(LlmInvoker.invokeAndParseJson(llm, msgs(), Map.of(), "Planner", null, null, sleeper)));
		assertEquals(2, llm.calls);
	}
	@Test void validObjectNeedsNoCorrection() {
		ScriptedLlm llm = new ScriptedLlm().respond("{\"a\": 1}");
		assertEquals(tree("{\"a\": 1}"), JSON.valueToTree(LlmInvoker.invokeAndParseJson(llm, msgs(), Map.of(), "Planner", null, null, sleeper)));
		assertEquals(1, llm.calls);
	}
	/** 纠正消息是 Dify 用 json.dumps 发出的那串字节：空格、小写十六进制的 Unicode 转义都要对。 */
	@Test void correctiveMessageIsPythonsJsonDumps() {
		ScriptedLlm llm = new ScriptedLlm().respond("{}").respond("{\"config\": {\"x\": 1}}");
		LlmInvoker.invokeAndParseJson(llm, msgs(), Map.of(), "Builder node2", REQUIRE_CONFIG_OBJECT, null, sleeper);
		assertEquals("{\"instruction\": \"Correct the rejected response using the stage and detail below. Return ONLY a single JSON object matching the required stage schema. Do not include any prose, markdown code fences, comments, or trailing commas.\", \"stage\": \"Builder node2\", \"code\": \"INVALID_SCHEMA\", \"detail\": \"Builder node2 schema invalid: missing 'config' object\"}",
				llm.lastMessageOfCall(2).content());
		ScriptedLlm cn = new ScriptedLlm().respond("{}").respond("{\"config\": {}}");
		// NON_ASCII_SCHEMA_ERROR 对第二次的回复也同样拒绝，所以两次都败之后抛出的是 schema 异常；
		// 要核对的是第二次调用收到的纠正消息（它由第一次的拒绝生成）
		assertThrows(StageSchemaException.class,
				() -> LlmInvoker.invokeAndParseJson(cn, msgs(), Map.of(), "Builder node2", NON_ASCII_SCHEMA_ERROR, null, sleeper));
		assertEquals("{\"instruction\": \"Correct the rejected response using the stage and detail below. Return ONLY a single JSON object matching the required stage schema. Do not include any prose, markdown code fences, comments, or trailing commas.\", \"stage\": \"Builder node2\", \"code\": \"INVALID_SCHEMA\", \"detail\": \"Builder node2 schema invalid: \\u7f3a\\u5c11 config\\uff0c\\u6807\\u9898=\\\"x\\\"\\uff0c\\u6362\\u884c\\n\"}",
				cn.lastMessageOfCall(2).content());
	}

	/** 参数原样转发给客户端；{@code params} 为 {@code null} 时也原样传（不换成空 Map）。 */
	@Test void forwardsParamsUnchangedAndPassesNullThrough() {
		ScriptedLlm llm = new ScriptedLlm().respond("{\"a\": 1}");
		Map<String, Object> params = new java.util.LinkedHashMap<>();
		params.put("temperature", 0.2);
		params.put("max_tokens", 1024);
		LlmInvoker.invokeAndParseJson(llm, msgs(), params, "Planner", null, null, sleeper);
		assertEquals(params, llm.paramLists.get(0));
		assertEquals(0.2, llm.paramLists.get(0).get("temperature"));
		ScriptedLlm nullParams = new ScriptedLlm().respond("ok");
		LlmInvoker.invokeWithRetry(nullParams, msgs(), null, "Planner", sleeper);
		assertNull(nullParams.paramLists.get(0));
	}
	/** 未识别的异常也算"解析失败"（Dify 的 {@code except Exception}），但文案里只带类名、不带原文。 */
	@Test void unlistedParserExceptionIsTreatedAsParseFailure() {
		// 两次尝试都抛同一个异常：脚本里写两条，才能走到第 2 次尝试
		ScriptedLlm llm = new ScriptedLlm().respond("x");
		assertThrows(StageJsonException.class, () -> LlmInvoker.invokeAndParseJson(llm, msgs(), Map.of(), "Planner",
				null, t -> { throw new IllegalStateException("private-text"); }, sleeper));
		assertEquals(2, llm.calls);
		assertEquals("INVALID_JSON", tree(llm.lastMessageOfCall(2).content()).get("code").asText());
		assertEquals("Planner JSON invalid: JSON parse failed: IllegalStateException",
				tree(llm.lastMessageOfCall(2).content()).get("detail").asText());
	}
	/** schema 校验里抛出的非 schema 异常原样穿出来，不算校验失败、也不进纠正重试。 */
	@Test void nonSchemaExceptionFromValidatorPropagates() {
		ScriptedLlm llm = new ScriptedLlm().respond("{}");
		assertThrows(IllegalStateException.class, () -> LlmInvoker.invokeAndParseJson(llm, msgs(), Map.of(), "Planner",
				parsed -> { throw new IllegalStateException("validator bug"); }, null, sleeper));
		assertEquals(1, llm.calls);
	}
	/** 调用器抛出的非瞬态异常（这里是永久错误）穿过解析层原样抛出，不消耗纠正预算。 */
	@Test void nonTransientFromInvokerPropagatesOutOfParseLayer() {
		ScriptedLlm llm = new ScriptedLlm().alwaysFail(new PermanentLlmException("bad key"));
		assertThrows(PermanentLlmException.class,
				() -> LlmInvoker.invokeAndParseJson(llm, msgs(), Map.of(), "Planner", null, null, sleeper));
		assertEquals(1, llm.calls);
	}

	/**
	 * 脚本化的假模型：{@code respond} / {@code fail} 入队的一次性步骤按调用顺序消费，{@code alwaysFail} 设定后每次都抛。
	 *
	 * <p>
	 * 一次性步骤用完之后，模型重复最后一次给出的响应——Dify 自己的假模型就是这样
	 * （{@code test_runner.py:523-525} 的 {@code responses[min(node_call_index, len(responses) - 1)]}），只写一条
	 * {@code respond} 却断言两次调用的用例靠的正是这一点。从没给过响应就被调用才是脚本写错了，抛
	 * {@link IllegalStateException}。
	 *
	 * <p>
	 * {@code chat} 先记录本次消息列表的不可变副本并给 {@code calls} 加一，再按脚本应答。
	 */
	private static final class ScriptedLlm implements LlmClient {

		/** 按入队顺序等待消费的一次性步骤：{@link String} 是响应文本，{@link RuntimeException} 是要抛的异常。 */
		private final Deque<Object> pending = new ArrayDeque<>();

		/** 每次调用收到的消息列表的不可变副本。 */
		private final List<List<LlmClient.Message>> messageLists = new ArrayList<>();

		/** 每次调用收到的 {@code params} 的不可变副本（用来钉住"原样转发"）。 */
		private final List<Map<String, Object>> paramLists = new ArrayList<>();

		/** {@code alwaysFail} 设定的异常；为 {@code null} 时不生效。 */
		private RuntimeException always;

		/** 最近一次给出的响应文本；一次性步骤用完之后重复它。 */
		private String lastResponse;

		/** {@code chat} 被调用的次数。 */
		private int calls;

		/** 入队一条文本响应。 */
		ScriptedLlm respond(String text) {
			pending.addLast(text);
			return this;
		}

		/** 入队一个要抛的异常。 */
		ScriptedLlm fail(RuntimeException e) {
			pending.addLast(e);
			return this;
		}

		/** 之后每次调用都抛这个异常。 */
		ScriptedLlm alwaysFail(RuntimeException e) {
			always = e;
			return this;
		}

		@Override
		public String model() {
			return "scripted";
		}

		@Override
		public LlmResponse chat(List<Message> messages, Map<String, Object> params) {
			messageLists.add(List.copyOf(messages));
			paramLists.add(params == null ? null : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(params)));
			calls++;
			if (always != null) {
				throw always;
			}
			if (!pending.isEmpty()) {
				Object step = pending.removeFirst();
				if (step instanceof RuntimeException e) {
					throw e;
				}
				lastResponse = (String) step;
			}
			else if (lastResponse == null) {
				throw new IllegalStateException("scripted LLM has no response to give");
			}
			return new LlmResponse(lastResponse, 0, 0);
		}

		/** 第 {@code n} 次调用（从 1 数）消息列表的最后一条。 */
		Message lastMessageOfCall(int n) {
			List<Message> messages = messageLists.get(n - 1);
			return messages.get(messages.size() - 1);
		}

	}

	/** 只记录时长的 {@link Sleeper}：不真的等待，把每次的毫秒数记进 {@code delays}。 */
	private static final class RecordingSleeper implements Sleeper {

		/** 每次等待的时长（毫秒），按调用顺序。 */
		private final List<Long> delays = new ArrayList<>();

		@Override
		public void sleep(long millis) {
			delays.add(millis);
		}

	}

	/** 一条 system 消息加一条 user 消息。 */
	private static List<LlmClient.Message> msgs() {
		return List.of(LlmClient.Message.system("s"), LlmClient.Message.user("u"));
	}

	/** Jackson 树；{@code readTree(String)} 抛受检异常，这里包成 {@link UncheckedIOException}。 */
	private static JsonNode tree(String text) {
		try {
			return JSON.readTree(text);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

}
