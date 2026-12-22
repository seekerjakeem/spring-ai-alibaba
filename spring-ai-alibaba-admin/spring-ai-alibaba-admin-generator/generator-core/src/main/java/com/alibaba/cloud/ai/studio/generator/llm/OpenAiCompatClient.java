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
package com.alibaba.cloud.ai.studio.generator.llm;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * OpenAI 兼容协议的 LLM 客户端，对齐 Dify 的 {@code model_instance.invoke_llm}。
 *
 * <p>
 * 只实现流水线需要的最小能力：非流式的 chat completion、读取 {@code choices[0].message.content} 与 {@code usage}。
 * 请求体固定为 {@code {model, messages, stream: false}}，之后按调用方给的 {@code params} 依次覆盖；
 * <b>不追加任何提供方专属参数</b>（旧骨架里"模型名含 glm 就写入 thinking: disabled"那条分支已按设计删除）。
 *
 * <p>
 * 错误分类严格贴 Dify（2026-12-22 裁决），证据留档在 {@code docs/reference/dify-plugins/README.md}：
 * <ul>
 * <li>连接失败/超时（{@link IOException}）、HTTP 429、HTTP ≥ 500 → {@link TransientLlmException}（Dify 会重试）；</li>
 * <li>其它 ≥400（400、401、403、404、408、409、422、425 等）→ {@link PermanentLlmException}（Dify 不重试）；</li>
 * <li>200 但响应体为空、不是 JSON、或不是 JSON 对象 → {@link PermanentLlmException}（Dify 的基类 {@code InvokeError}）；</li>
 * <li>{@link InterruptedException} → 恢复中断标志并抛 {@link PermanentLlmException}。</li>
 * </ul>
 *
 * <p>
 * 保密：错误文案固定为 {@code "HTTP " + status + ": " + 响应体}，写入前先把出现的密钥替换成 {@code ***}，
 * 再截断到 500 个字符（顺序不能颠倒，否则跨在截断位置的密钥会留下明文半截）。文案里不出现 {@code baseUrl}、
 * 密钥或 {@code Authorization} 的值，这些变量也不写进任何日志。
 *
 * @see LlmException 错误分类的完整说明
 */
public class OpenAiCompatClient implements LlmClient {

	/** 错误文案里响应体的最大字符数。 */
	private static final int ERROR_BODY_LIMIT = 500;

	/** 密钥被替换成的占位符。 */
	private static final String REDACTED = "***";

	private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(10);

	private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(300);

	private final HttpClient http;

	private final ObjectMapper mapper = new ObjectMapper();

	private final String baseUrl;

	private final String apiKey;

	private final String model;

	private final Duration requestTimeout;

	/**
	 * 默认超时的客户端：连接 10 秒、请求 300 秒（设计文档 §8）。
	 * @param baseUrl 服务地址，末尾的 {@code /} 会被去掉
	 * @param apiKey 密钥，用于 {@code Authorization: Bearer}；不会出现在任何异常文案里
	 * @param model 模型标识
	 */
	public OpenAiCompatClient(String baseUrl, String apiKey, String model) {
		this(baseUrl, apiKey, model, DEFAULT_CONNECT_TIMEOUT, DEFAULT_REQUEST_TIMEOUT);
	}

	/**
	 * 指定超时的客户端。
	 * @param baseUrl 服务地址，末尾的 {@code /} 会被去掉
	 * @param apiKey 密钥，用于 {@code Authorization: Bearer}；不会出现在任何异常文案里
	 * @param model 模型标识
	 * @param connectTimeout 建立连接的超时
	 * @param requestTimeout 单次请求（含读响应）的超时；这是<b>整个请求</b>的超时，不是两次读之间的间隔
	 */
	public OpenAiCompatClient(String baseUrl, String apiKey, String model, Duration connectTimeout, Duration requestTimeout) {
		this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
		this.apiKey = apiKey;
		this.model = model;
		this.requestTimeout = requestTimeout;
		this.http = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
	}

	@Override
	public String model() {
		return model;
	}

	@Override
	public LlmResponse chat(List<Message> messages, Map<String, Object> params) {
		if (messages == null) {
			throw new PermanentLlmException("messages must not be null");
		}
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("model", model);
		body.put("messages", messages.stream().map(Message::toMap).toList());
		body.put("stream", false);
		if (params != null) {
			body.putAll(params);
		}

		HttpRequest request;
		try {
			// URI 在这里构造：baseUrl 不合法时 JDK 抛出的 IllegalArgumentException 消息里会带上整个 URI
			// （调用方可能把令牌写进 baseUrl），所以必须在这里拦下、换成不含 URI 的永久错误。
			request = HttpRequest.newBuilder()
				.uri(URI.create(baseUrl + "/chat/completions"))
				.header("Content-Type", "application/json")
				.header("Authorization", "Bearer " + apiKey)
				.timeout(requestTimeout)
				.POST(HttpRequest.BodyPublishers.ofString(serialize(body), StandardCharsets.UTF_8))
				.build();
		}
		catch (IllegalArgumentException e) {
			throw new PermanentLlmException("Invalid base URL for the chat completions endpoint");
		}

		HttpResponse<String> response;
		try {
			response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		}
		catch (IOException e) {
			// 连接被拒、连接超时、请求超时（HttpTimeoutException）都落在这里，Dify 把连接类错误视为可重试
			throw new TransientLlmException("I/O error: " + e.getMessage(), e);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new PermanentLlmException("Interrupted", e);
		}

		int status = response.statusCode();
		if (status == 429 || status >= 500) {
			throw new TransientLlmException(errorMessage(status, response.body()));
		}
		if (status >= 400) {
			throw new PermanentLlmException(errorMessage(status, response.body()));
		}
		return parseResponse(status, response.body());
	}

	/** 解析 2xx 的响应体；空响应体、非 JSON、非 JSON 对象都按 Dify 的基类 {@code InvokeError} 处理（不重试）。 */
	private LlmResponse parseResponse(int status, String raw) {
		if (raw == null || raw.isBlank()) {
			throw new PermanentLlmException(errorMessage(status, raw));
		}
		JsonNode root;
		try {
			root = mapper.readTree(raw);
		}
		catch (JsonProcessingException e) {
			throw new PermanentLlmException(errorMessage(status, raw), e);
		}
		if (root == null || !root.isObject()) {
			throw new PermanentLlmException(errorMessage(status, raw));
		}
		JsonNode choice = root.path("choices").path(0);
		String text = choice.path("message").path("content").asText("");
		long promptTokens = root.path("usage").path("prompt_tokens").asLong(0);
		long completionTokens = root.path("usage").path("completion_tokens").asLong(0);
		JsonNode finish = choice.path("finish_reason");
		String finishReason = finish.isMissingNode() || finish.isNull() ? null : finish.asText();
		return new LlmResponse(text, promptTokens, completionTokens, finishReason);
	}

	private String serialize(Map<String, Object> body) {
		try {
			return mapper.writeValueAsString(body);
		}
		catch (JsonProcessingException e) {
			// 请求体由本类组装，序列化失败说明调用方给了一个不可序列化的参数
			throw new PermanentLlmException("Request body is not serializable: " + e.getClass().getSimpleName(), e);
		}
	}

	/**
	 * 错误文案：{@code "HTTP " + status + ": " + 已脱敏并截断的响应体}。
	 *
	 * <p>
	 * 顺序是"先在完整响应体上替换密钥，再截断"：反过来会让一个跨在截断位置上的密钥留下明文半截。
	 * 密钥为 {@code null} 或空串时跳过替换（{@code "abc".replace("", "***")} 会在每个字符之间插入占位符）。
	 */
	private String errorMessage(int status, String raw) {
		String body = raw == null ? "" : raw;
		if (apiKey != null && !apiKey.isEmpty()) {
			// 按字面量替换，不是正则
			body = body.replace(apiKey, REDACTED);
		}
		if (body.length() > ERROR_BODY_LIMIT) {
			body = body.substring(0, ERROR_BODY_LIMIT);
		}
		return "HTTP " + status + ": " + body;
	}

}
