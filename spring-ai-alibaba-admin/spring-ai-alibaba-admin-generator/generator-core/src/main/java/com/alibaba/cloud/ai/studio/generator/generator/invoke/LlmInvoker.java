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
package com.alibaba.cloud.ai.studio.generator.generator.invoke;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Logger;

import com.alibaba.cloud.ai.studio.generator.generator.ErrorCode;
import com.alibaba.cloud.ai.studio.generator.generator.response.ResponseParser;
import com.alibaba.cloud.ai.studio.generator.llm.LlmClient;
import com.alibaba.cloud.ai.studio.generator.llm.TransientLlmException;

/**
 * 调用模型并把回复解析成 JSON 对象：Dify 的瞬态重试（{@code _invoke_with_retry}）与一次性纠正重试
 * （{@code _invoke_and_parse_json}）。
 *
 * <p>
 * 两层预算互相独立：
 * <ul>
 * <li>{@link #invokeWithRetry} 只管提供方的瞬态错误（连接失败、限流、服务不可用），最多 {@link #INVOKE_MAX_ATTEMPTS}
 * 次尝试，退避 0.5 秒、1.5 秒；永久错误第一次就抛出，不重试。</li>
 * <li>{@link #invokeAndParseJson} 管回复的内容：JSON 解析失败与 schema 校验失败共用 2 次尝试，第二次在原消息之后
 * 追加一条 {@code user} 纠正消息。提供方错误穿过这一层原样抛出。</li>
 * </ul>
 *
 * <p>
 * 保密：日志只记阶段名、第几次尝试、响应字符数与 token 用量，<b>不记响应内容</b>；解析失败只记异常类名，
 * 因为解析器的异常消息里可能夹带被拒绝的回复原文。
 *
 * @see runner.py:1106-1155 _invoke_with_retry
 * @see runner.py:1157-1249 _invoke_and_parse_json
 * @see runner.py:571-577 _stage_error_to_envelope_code
 */
public final class LlmInvoker {

	/** 日志用 {@code java.util.logging}，句子沿用 Dify（设计文档 §14）。 */
	private static final Logger LOGGER = Logger.getLogger(LlmInvoker.class.getName());

	/** Dify 的 {@code logger.info("Workflow generator: %s transient invoke error (attempt %s/%s): %s; retrying in %ss", ...)}。 */
	private static final String TRANSIENT_LOG = "Workflow generator: %s transient invoke error (attempt %s/%s): %s; retrying in %ss";

	/**
	 * Dify 的 {@code logger.info("Workflow generator response metadata: stage=%s attempt=%s response_characters=%s
	 * requested_max_tokens=%s effective_provider_limit=unavailable prompt_tokens=%s completion_tokens=%s total_tokens=%s
	 * finish_reason=unavailable", ...)}，本模块有一处<b>有意</b>不同：结尾打的是真实的 {@code finish_reason}
	 * （缺失时为 {@code unavailable}）。Dify 只能硬编码 {@code unavailable}——它的 {@code LLMResult} 不带这个字段；
	 * 我们的 {@link LlmClient.LlmResponse} 带，如实记录更有用，且不涉及行为与保密。
	 */
	private static final String METADATA_LOG = "Workflow generator response metadata: stage=%s attempt=%s response_characters=%s "
			+ "requested_max_tokens=%s effective_provider_limit=unavailable prompt_tokens=%s completion_tokens=%s "
			+ "total_tokens=%s finish_reason=%s";

	/** Dify：{@code "Workflow generator: %s JSON parse failed on attempt %s"}。 */
	private static final String PARSE_FAILED_LOG = "Workflow generator: %s JSON parse failed on attempt %s";

	/** Dify：{@code "Workflow generator: %s schema rejected on attempt %s"}。 */
	private static final String SCHEMA_REJECTED_LOG = "Workflow generator: %s schema rejected on attempt %s";

	/** Dify：{@code "Workflow generator: %s response recovered on retry"}。 */
	private static final String RECOVERED_LOG = "Workflow generator: %s response recovered on retry";

	/** Dify：{@code "Workflow generator: %s non-object JSON on attempt %s"}。 */
	private static final String NON_OBJECT_LOG = "Workflow generator: %s non-object JSON on attempt %s";

	/**
	 * 每次模型调用的最多尝试次数：1 次原始调用加 2 次重试，用完就让错误浮出去，由上层映射成 {@code MODEL_ERROR}。
	 * @see runner.py:274 _INVOKE_MAX_ATTEMPTS
	 */
	public static final int INVOKE_MAX_ATTEMPTS = 3;

	/**
	 * 每次重试前的退避时长（毫秒），下标是重试序号：第 2 次尝试前等 500 毫秒，第 3 次尝试前等 1500 毫秒。
	 * Dify 的单位是秒（{@code (0.5, 1.5)}）。
	 * @see runner.py:279 _INVOKE_BACKOFF_SECONDS
	 */
	public static final long[] INVOKE_BACKOFF_MILLIS = { 500, 1500 };

	/**
	 * 纠正消息里的 {@code instruction}：Dify 的 {@code _JSON_RETRY_HINT} 原文。保持简短——完整的规范已经在原来的
	 * system 消息里，这里只是一句纠正提示，不是重述规范。
	 * @see runner.py:249-253 _JSON_RETRY_HINT
	 */
	public static final String JSON_RETRY_HINT = "Correct the rejected response using the stage and detail below. "
			+ "Return ONLY a single JSON object matching the required stage schema. "
			+ "Do not include any prose, markdown code fences, comments, or trailing commas.";

	/** 解析层（JSON 与 schema 校验）共用的尝试次数：Dify 的 {@code for attempt in range(2)}。 */
	private static final int PARSE_MAX_ATTEMPTS = 2;

	private LlmInvoker() {
	}

	/**
	 * 调用模型，瞬态错误按有界退避重试。
	 *
	 * <p>
	 * 只捕获 {@link TransientLlmException}（Dify 的 {@code _TRANSIENT_INVOKE_ERRORS}：连接失败、服务不可用、限流）。
	 * 一次掉线、一个 503 或一次限流以前会让整轮生成失败，一次重试就能接住最主要的瞬态情况。永久错误（鉴权失败、
	 * 请求非法）不在其中，第一次就原样抛出：重试一个配错的模型只会增加延迟、白费配额。
	 *
	 * <p>
	 * 退避期间线程被中断：恢复中断标志，不再重试，抛出刚捕获的瞬态异常。
	 *
	 * @param llm 模型客户端
	 * @param messages 消息列表，原样交给客户端
	 * @param params 追加到请求体上的参数，原样交给客户端
	 * @param stage 阶段名，只用于日志
	 * @param sleeper 退避等待；{@code null} 视为 {@link Sleeper#DEFAULT}
	 * @return 第一次成功的调用结果
	 * @throws TransientLlmException 连续 {@link #INVOKE_MAX_ATTEMPTS} 次瞬态错误，或退避期间被中断
	 * @throws com.alibaba.cloud.ai.studio.generator.llm.PermanentLlmException 永久错误，第一次就抛出
	 * @see runner.py:1106-1155 _invoke_with_retry
	 */
	public static LlmClient.LlmResponse invokeWithRetry(LlmClient llm, List<LlmClient.Message> messages, Map<String, Object> params,
			String stage, Sleeper sleeper) {
		Sleeper wait = sleeper == null ? Sleeper.DEFAULT : sleeper;
		TransientLlmException last = null;
		for (int attempt = 0; attempt < INVOKE_MAX_ATTEMPTS; attempt++) {
			try {
				return llm.chat(messages, params);
			}
			catch (TransientLlmException e) {
				// 永久错误与其它异常不捕获，直接穿出去
				last = e;
				if (attempt >= INVOKE_MAX_ATTEMPTS - 1) {
					break;
				}
				long delay = INVOKE_BACKOFF_MILLIS[Math.min(attempt, INVOKE_BACKOFF_MILLIS.length - 1)];
				LOGGER.info(String.format(TRANSIENT_LOG, stage, attempt + 1, INVOKE_MAX_ATTEMPTS, messageOf(e), delay / 1000.0));
				try {
					wait.sleep(delay);
				}
				catch (InterruptedException ie) {
					// 恢复中断标志并停下：不再重试，抛出刚捕获的瞬态异常
					Thread.currentThread().interrupt();
					throw e;
				}
			}
		}
		// 重试预算用完：抛出最后一次的瞬态异常，外层阶段把它映射成 MODEL_ERROR 信封
		throw last;
	}

	/**
	 * 调用模型并把回复解析成 JSON 对象，可选地做 schema 校验；JSON 失败与 schema 失败共用一次纠正机会。
	 *
	 * <p>
	 * 为什么只重试一次：每次模型调用都很贵（完整的 system 加 user 提示词），开放的重试循环会为一个根本不按 JSON
	 * 回答的模型白烧配额。带纠正提示的一次重试能接住最主要的失败——多出来的 markdown 围栏或尾随的说明文字——
	 * 又不会掩盖一个压根跟不住规范的模型。
	 *
	 * <p>
	 * {@code validate} 必须抛 {@link StageSchemaException}，且 {@code detail} 里不得带响应里的值；只有这一种异常算
	 * 校验失败，其余异常原样抛出。最后一次拒绝决定错误码是 {@code INVALID_JSON} 还是 {@code INVALID_SCHEMA}。
	 * 提供方错误穿过这里原样抛出（由 {@link #invokeWithRetry} 的预算处理）。
	 *
	 * <p>
	 * 纠正提示作为末尾的 {@code user} 消息进入，而不是 system：追加在 user 轮次之后的 system 消息会被一些提供方
	 * （Anthropic、Gemini）悄悄丢掉或重排，纠正提示就永远到不了模型；user 轮次永远是模型要回答的最新指令。
	 * 内容见 {@link #correctiveMessage}。调用方传入的消息列表不被修改。
	 *
	 * <p>
	 * 每次调用记一条 INFO 日志（阶段、第几次尝试、响应字符数、token 用量），不记响应内容。
	 *
	 * @param llm 模型客户端
	 * @param messages 消息列表；第二次尝试用的是它的副本，末尾多一条纠正消息
	 * @param params 追加到请求体上的参数，原样交给客户端
	 * @param stage 阶段名，用于纠正消息与日志
	 * @param validate 可选的 schema 校验；{@code null} 表示不校验
	 * @param parser 把回复文本解析成 JSON 值的函数；{@code null} 时用 {@link ResponseParser#parse(String)}。
	 * {@code Function} 不声明受检异常，它抛出的任何运行时异常都按"解析失败"处理（Dify 的 {@code except Exception}）
	 * @param sleeper 退避等待；{@code null} 视为 {@link Sleeper#DEFAULT}
	 * @return 解析出的 JSON 对象（已通过 {@code validate}）
	 * @throws StageJsonException 两次尝试都败，且最后一次是 JSON 拒绝（不是合法 JSON，或不是 JSON 对象）
	 * @throws StageSchemaException 两次尝试都败，且最后一次是 schema 拒绝（没有通过 {@code validate}）
	 * @see runner.py:1157-1249 _invoke_and_parse_json
	 */
	public static Map<String, Object> invokeAndParseJson(LlmClient llm, List<LlmClient.Message> messages, Map<String, Object> params,
			String stage, Consumer<Map<String, Object>> validate, Function<String, Object> parser, Sleeper sleeper) {
		Function<String, Object> parse = parser == null ? ResponseParser::parse : parser;
		RuntimeException lastError = null;
		for (int attempt = 0; attempt < PARSE_MAX_ATTEMPTS; attempt++) {
			// 纠正提示作为末尾的 user 消息进入（不是 system）；第一次尝试就是原消息列表
			List<LlmClient.Message> attemptMessages = messages;
			if (lastError != null) {
				attemptMessages = new ArrayList<>(messages);
				attemptMessages.add(LlmClient.Message.user(correctiveMessage(stage, lastError)));
			}
			LlmClient.LlmResponse response = invokeWithRetry(llm, attemptMessages, params, stage, sleeper);
			// Dify: response.message.get_text_content() or ""
			String text = response.text() == null ? "" : response.text();
			LOGGER.info(String.format(METADATA_LOG, stage, attempt + 1, text.codePointCount(0, text.length()),
					requestedMaxTokens(params), response.promptTokens(), response.completionTokens(), "unavailable",
					response.finishReason() == null ? "unavailable" : response.finishReason()));
			Object parsed;
			try {
				// Dify 还有一支 CognitionPolicyDeniedError 原样抛出（策略拒绝），本模块没有对应物
				parsed = parse.apply(text);
			}
			catch (RuntimeException e) {
				// 解析器的异常消息里可能夹带被拒绝的回复原文，所以只记类名
				lastError = new StageJsonException(stage, "JSON parse failed: " + e.getClass().getSimpleName());
				LOGGER.info(String.format(PARSE_FAILED_LOG, stage, attempt + 1));
				continue;
			}
			if (parsed instanceof Map) {
				@SuppressWarnings("unchecked")
				Map<String, Object> object = (Map<String, Object>) parsed;
				if (validate != null) {
					try {
						validate.accept(object);
					}
					catch (StageSchemaException e) {
						// 只有 schema 异常算校验失败，其余异常原样抛出
						lastError = e;
						LOGGER.info(String.format(SCHEMA_REJECTED_LOG, stage, attempt + 1));
						continue;
					}
				}
				if (attempt > 0) {
					LOGGER.info(String.format(RECOVERED_LOG, stage));
				}
				return object;
			}
			lastError = new StageJsonException(stage, "Non-object JSON: " + pythonTypeName(parsed));
			LOGGER.info(String.format(NON_OBJECT_LOG, stage, attempt + 1));
		}
		throw lastError;
	}

	/**
	 * 第二次尝试时追加的纠正消息：Dify 的 {@code json.dumps({instruction, stage, code, detail})} 的默认格式。
	 *
	 * <p>
	 * 键序 {@code instruction}、{@code stage}、{@code code}、{@code detail}，四个值都是字符串（{@code code} 是枚举名，
	 * Dify 的 {@code StrEnum} 取值与名字相同）；分隔符是 {@code ", "} 与 {@code ": "}，逗号和冒号后各一个空格；
	 * 字符串转义见 {@link #pyAsciiString}。不用 Jackson 序列化：默认不转义非 ASCII，{@code ESCAPE_NON_ASCII} 又用
	 * 大写十六进制且不转义 U+007F，两种模式都对不上发给模型的字节。
	 *
	 * @param stage 阶段名
	 * @param lastError 上一次的拒绝原因；{@code detail} 是它的消息（Dify 的 {@code str(last_error)}）
	 * @return 纠正消息全文，一条合法 JSON
	 * @see runner.py:1192-1199 correction = json.dumps(...)
	 */
	static String correctiveMessage(String stage, RuntimeException lastError) {
		return "{" + "\"instruction\": " + pyAsciiString(JSON_RETRY_HINT) + ", \"stage\": " + pyAsciiString(stage) + ", \"code\": "
				+ pyAsciiString(stageErrorToEnvelopeCode(lastError).name()) + ", \"detail\": " + pyAsciiString(messageOf(lastError))
				+ "}";
	}

	/**
	 * Python {@code json.encoder.encode_basestring_ascii} 的逐字符等价物（{@code json.dumps} 默认的
	 * {@code ensure_ascii=True}）。
	 *
	 * <p>
	 * 反斜杠与双引号转义；退格、换页、换行、回车、制表用短转义；U+0020..U+007E 之外的<b>每个 UTF-16 单元</b>写成
	 * 4 位小写十六进制的 Unicode 转义（增补字符自然是两个代理单元、两个转义；U+007F 也转义）。
	 *
	 * @param s 待转义的字符串
	 * @return 带双引号的 JSON 字符串字面量，纯 ASCII
	 */
	static String pyAsciiString(String s) {
		StringBuilder out = new StringBuilder("\"");
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			switch (c) {
				case '\\': out.append("\\\\"); break;
				case '"': out.append("\\\""); break;
				case '\b': out.append("\\b"); break;
				case '\f': out.append("\\f"); break;
				case '\n': out.append("\\n"); break;
				case '\r': out.append("\\r"); break;
				case '\t': out.append("\\t"); break;
				default:
					if (c < 0x20 || c > 0x7e) out.append(String.format("\\u%04x", (int) c));
					else out.append(c);
			}
		}
		return out.append('"').toString();
	}

	/**
	 * 把阶段异常映射成结果信封的错误码。
	 * @param e 阶段里抛出的异常；不是阶段异常的（永久错误、瞬态错误重试耗尽等）一律映射成 {@code MODEL_ERROR}
	 * @return 错误码
	 * @see runner.py:571-577 _stage_error_to_envelope_code
	 */
	public static ErrorCode stageErrorToEnvelopeCode(RuntimeException e) {
		if (e instanceof StageJsonException) {
			return ErrorCode.INVALID_JSON;
		}
		if (e instanceof StageSchemaException) {
			return ErrorCode.INVALID_SCHEMA;
		}
		return ErrorCode.MODEL_ERROR;
	}

	/**
	 * Python 的 {@code type(value).__name__}，用在错误文案里（{@code "Non-object JSON: list"}），必须是 Python 的类型名，
	 * 否则与 Dify 的反馈文本不一致。
	 * @param value 解析出的 JSON 值
	 * @return {@code dict} / {@code list} / {@code str} / {@code float} / {@code int} / {@code bool} / {@code NoneType}
	 * @throws IllegalArgumentException 不是 {@code JsonRepair.loads} 会产出的类型
	 */
	public static String pythonTypeName(Object value) {
		if (value == null) {
			return "NoneType";
		}
		if (value instanceof Boolean) {
			return "bool";
		}
		if (value instanceof Integer || value instanceof Long || value instanceof BigInteger) {
			return "int";
		}
		if (value instanceof Double || value instanceof Float || value instanceof BigDecimal) {
			return "float";
		}
		if (value instanceof String) {
			return "str";
		}
		if (value instanceof Map) {
			return "dict";
		}
		if (value instanceof List) {
			return "list";
		}
		throw new IllegalArgumentException("Unsupported JSON value type: " + value.getClass().getName());
	}

	/** 日志里的 {@code requested_max_tokens}：Dify 是 {@code requested_max_tokens if type(x) is int else "unavailable"}。 */
	private static String requestedMaxTokens(Map<String, Object> params) {
		if (params != null) {
			Object value = params.get("max_tokens");
			// Python 的 int 在本模块对应 Integer / Long / BigInteger；Boolean 虽然也算数值，type(True) is int 为假
			if (value instanceof Integer || value instanceof Long || value instanceof BigInteger) {
				return value.toString();
			}
		}
		return "unavailable";
	}

	/** Python 的 {@code str(e)}：只有消息，没有类名；没有消息时是空串。 */
	private static String messageOf(Throwable e) {
		return e.getMessage() == null ? "" : e.getMessage();
	}

}
