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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * {@link OpenAiCompatClient} 的行为测试：请求形状、响应字段、错误分类与密钥不泄漏。
 *
 * <p>
 * 服务端是 JDK 自带的 {@code com.sun.net.httpserver.HttpServer}，绑定 127.0.0.1 的临时端口，按用例设置的状态码、
 * 响应体与应答延迟作答，并记录最后一次请求的路径、请求体与 {@code Authorization} 头；全程不联网。
 *
 * <p>
 * 默认单线程的 {@code HttpServer} 会让 {@code replyLater} 的 sleep 占住唯一的线程，所以这里显式给了 4 个线程的
 * 执行器。
 */
class OpenAiCompatClientTest {

	private static final ObjectMapper JSON = new ObjectMapper();

	/** 用例里固定使用的密钥，用于断言它不会出现在异常文案里。 */
	private static final String API_KEY = "secret-key";

	private static HttpServer server;

	private static ExecutorService serverPool;

	/** 服务端对下一次（及后续）请求的应答。 */
	private static volatile Reply pending = new Reply(200, 0, "");

	private static volatile String lastPath;

	private static volatile String lastBody;

	private static volatile String lastAuthorization;

	/** 一次应答的配方：状态码、应答前的延迟、响应体。 */
	private record Reply(int status, long delayMillis, String body) {
	}

	@BeforeAll
	static void startServer() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		serverPool = Executors.newFixedThreadPool(4);
		server.setExecutor(serverPool);
		server.createContext("/", OpenAiCompatClientTest::handle);
		server.start();
	}

	@AfterAll
	static void stopServer() {
		server.stop(0);
		serverPool.shutdownNow();
	}

	@Test void sendsAnOpenAiCompatibleChatCompletion() {
		reply(200, "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"{\\\"a\\\": 1}\"},\"finish_reason\":\"stop\"}],"
				+ "\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":3}}");
		LlmClient.LlmResponse r = client("/v1").chat(List.of(LlmClient.Message.system("s"), LlmClient.Message.user("u")), Map.of("temperature", 0.2));
		assertEquals("{\"a\": 1}", r.text()); assertEquals(5, r.promptTokens()); assertEquals(3, r.completionTokens()); assertEquals("stop", r.finishReason());
		assertEquals("/v1/chat/completions", lastRequestPath());
		assertEquals(tree("{\"model\":\"m\",\"messages\":[{\"role\":\"system\",\"content\":\"s\"},{\"role\":\"user\",\"content\":\"u\"}],"
				+ "\"stream\":false,\"temperature\":0.2}"), tree(lastRequestBody()));
		assertEquals("Bearer secret-key", lastAuthorizationHeader());
	}
	@Test void nullContentBecomesEmptyText() {
		reply(200, "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":null},\"finish_reason\":\"length\"}],\"usage\":{}}");
		LlmClient.LlmResponse r = chat();
		assertEquals("", r.text()); assertEquals(0, r.promptTokens()); assertEquals(0, r.completionTokens()); assertEquals("length", r.finishReason());
	}
	@Test void statusCodesFollowTheZhipuaiPluginMapping() {
		// 瞬态 = 限流 + 服务不可用（GLM 插件 _transform_invoke_error 的 429 / >=500 两支）。
		for (int status : new int[]{429, 500, 501, 502, 503}) {
			reply(status, "{\"error\":\"x\"}");
			assertThrows(TransientLlmException.class, this::chat, "HTTP " + status);
		}
		// 永久 = 其余状态码，包括 408/409/425 —— 通用 OpenAI 兼容插件会把所有非 200 抛成基类 InvokeError，
		// 那等于全都不重试；GLM 插件只认 429 与 >=500，所以这里贴 GLM（见 docs/reference/dify-plugins/README.md）。
		for (int status : new int[]{400, 401, 403, 404, 408, 409, 422, 425}) {
			reply(status, "{\"error\":\"x\"}");
			assertThrows(PermanentLlmException.class, this::chat, "HTTP " + status);
		}
	}
	@Test void ioProblemsAreTransient() {
		replyLater(200, 400, okBody("late"));                 // 400ms 后才应答
		assertThrows(TransientLlmException.class,
				() -> new OpenAiCompatClient(baseUrl(), "secret-key", "m", Duration.ofMillis(500), Duration.ofMillis(150)).chat(oneUserMessage(), Map.of()));
		assertThrows(TransientLlmException.class,
				() -> new OpenAiCompatClient("http://127.0.0.1:1/v1", "secret-key", "m", Duration.ofMillis(500), Duration.ofMillis(500)).chat(oneUserMessage(), Map.of()));
		reply(200, "");                                   // 200 但响应体为空：Dify 抛基类 InvokeError，不重试
		assertThrows(PermanentLlmException.class, this::chat);
		reply(200, "[]");                                 // 200 但不是 JSON 对象，同样不重试
		assertThrows(PermanentLlmException.class, this::chat);
	}
	@Test void apiKeyNeverAppearsInExceptions() {
		reply(401, "{\"error\":\"rejected token secret-key\"}");
		PermanentLlmException e = assertThrows(PermanentLlmException.class, this::chat);
		assertFalse(String.valueOf(e.getMessage()).contains("secret-key")); assertTrue(e.getMessage().contains("401"));
		assertTrue(e.getMessage().contains("rejected token ***"));
	}
	@Test void noProviderSpecificParamsAreAddedSilently() {
		reply(200, okBody("x"));
		client("/v1").chat(oneUserMessage(), Map.of("max_tokens", 1024, "top_p", 0.9));
		JsonNode body = tree(lastRequestBody());
		assertEquals(1024, body.get("max_tokens").intValue()); assertEquals(0.9, body.get("top_p").doubleValue(), 0.0);
		assertNull(body.get("thinking"));                     // 不得像旧骨架那样对 GLM 硬编码关闭思考
	}
	@Test void malformedBaseUrlNeverEchoesTheUrl() {
		// JDK 的 IllegalArgumentException 消息里带着整个 URI（实测：
		// "Illegal character in path at index 20: http://127.0.0.1:1/a b secret-key/chat/completions"），
		// 所以这条必须钉住：baseUrl 里可能被调用方塞了令牌，而调用方给的 URL 不该出现在异常里。
		PermanentLlmException e = assertThrows(PermanentLlmException.class,
				() -> new OpenAiCompatClient("http://127.0.0.1:1/a b secret-key", "k", "m").chat(oneUserMessage(), Map.of()));
		assertFalse(String.valueOf(e.getMessage()).contains("secret-key"));
		assertFalse(String.valueOf(e.getMessage()).contains("127.0.0.1"));
		assertFalse(String.valueOf(e.getCause() == null ? "" : e.getCause().getMessage()).contains("secret-key"));
	}
	@Test void nullMessagesAreRejectedAsPermanent() {
		PermanentLlmException e = assertThrows(PermanentLlmException.class, () -> client("/v1").chat(null, Map.of()));
		assertEquals("messages must not be null", e.getMessage());
	}
	@Test void trailingSlashInBaseUrlIsTolerated() {
		reply(200, okBody("x"));
		client("/v1/").chat(oneUserMessage(), Map.of());
		assertEquals("/v1/chat/completions", lastRequestPath());
	}

	/** 让下一次（及后续）请求以该状态码与响应体应答，无延迟。 */
	private static void reply(int status, String body) {
		pending = new Reply(status, 0, body);
	}

	/** 同 {@link #reply(int, String)}，但在应答前先睡 {@code delayMillis} 毫秒。 */
	private static void replyLater(int status, long delayMillis, String body) {
		pending = new Reply(status, delayMillis, body);
	}

	/** 200 的响应体：{@code choices[0].message.content} = content，{@code finish_reason} = {@code "stop"}。 */
	private static String okBody(String content) {
		ObjectNode message = JSON.createObjectNode().put("role", "assistant").put("content", content);
		ObjectNode choice = JSON.createObjectNode().put("finish_reason", "stop").set("message", message);
		ObjectNode root = JSON.createObjectNode();
		root.putArray("choices").add(choice);
		try {
			return JSON.writeValueAsString(root);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** 服务端地址：{@code http://127.0.0.1:<临时端口>}。 */
	private static String baseUrl() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	/** 指向本机假服务的客户端，密钥 {@code secret-key}、模型 {@code m}。 */
	private static OpenAiCompatClient client(String path) {
		return new OpenAiCompatClient(baseUrl() + path, API_KEY, "m");
	}

	/** 发一条 user 消息、不带额外参数；必须是实例方法，用例里的 {@code this::chat} 才不会歧义。 */
	private LlmClient.LlmResponse chat() {
		return client("/v1").chat(oneUserMessage(), Map.of());
	}

	private static List<LlmClient.Message> oneUserMessage() {
		return List.of(LlmClient.Message.user("u"));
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

	private static String lastRequestPath() {
		return lastPath;
	}

	private static String lastRequestBody() {
		return lastBody;
	}

	private static String lastAuthorizationHeader() {
		return lastAuthorization;
	}

	/** 假服务：记录请求（路径、请求体、Authorization），再按当前配方作答。 */
	private static void handle(HttpExchange exchange) {
		Reply reply = pending;                            // 每次请求开始时取一次快照
		try {
			lastPath = exchange.getRequestURI().getPath();
			lastBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			lastAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
			if (reply.delayMillis() > 0) {
				Thread.sleep(reply.delayMillis());
			}
			byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(reply.status(), bytes.length == 0 ? 0 : bytes.length);
			try (OutputStream out = exchange.getResponseBody()) {
				out.write(bytes);
			}
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		catch (IOException e) {
			// 客户端超时后会先断开，此时写回应必然失败，属于预期
		}
		finally {
			exchange.close();
		}
	}

}
