/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.alibaba.cloud.ai.studio.generator.integration.admin;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * 本地 admin 后端的接口客户端：登录、建工作流应用、调试运行、查询结果、删除应用。
 *
 * <p>
 * 传输层只用 JDK 自带的 {@link HttpClient}；JSON 只用 Jackson，不新增依赖。
 * 这个类不记任何日志，异常消息里也不带令牌、密码、请求头或请求体。
 *
 * <p>
 * 是否调用成功要看响应体里的 {@code code}，不能只看 HTTP 状态码：例如查询一个不存在的任务时
 * HTTP 状态是 200，但 {@code code} 是 500。
 */
public final class AdminClient implements AutoCloseable {

	private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

	private static final ObjectMapper JACKSON = new ObjectMapper();

	private final HttpClient http;

	private final String baseUrl;

	/** 登录后保存的令牌；close() 时清掉 */
	private String token;

	public AdminClient(String baseUrl) {
		// 例如 "http://localhost:8080"，末尾不带斜杠（多写了也容忍）
		this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
		// 本机的代理设置会让访问 localhost 失败，所以显式绕过系统代理
		this.http = HttpClient.newBuilder()
			.proxy(ProxySelector.of(null))
			.connectTimeout(REQUEST_TIMEOUT)
			.build();
	}

	/** 登录并保存令牌。返回之前把传入的密码字符数组清零。 */
	public void login(String username, char[] password) {
		// 密码为 null 是调用方的编程错误，不是接口调用失败，所以用 IllegalArgumentException 报告；在清空密码数组之前判断
		if (password == null) {
			throw new IllegalArgumentException("password must not be null");
		}
		try {
			ObjectNode body = JACKSON.createObjectNode();
			body.put("username", username);
			body.put("password", new String(password));
			JsonNode response = send("POST", "/console/v1/auth/login", body, false, true);
			this.token = response.get("data").get("access_token").asText();
		}
		finally {
			Arrays.fill(password, '\0');
		}
	}

	/**
	 * 建一个 workflow 类型的应用，返回新应用的 appId。
	 * 请求体里的 config 是嵌套的 JSON 对象（不是字符串）：把传入的 configJson 解析后放进去。
	 */
	public String createWorkflowApp(String name, String configJson) {
		ObjectNode body = JACKSON.createObjectNode();
		body.put("name", name);
		body.put("type", "workflow");
		JsonNode config;
		try {
			config = JACKSON.readTree(configJson);
		}
		catch (JsonProcessingException e) {
			// 消息里不带配置内容：配置里可能有模型配置
			throw new AdminApiException("admin 接口调用失败：POST /console/v1/apps -> 配置不是合法的 JSON", e);
		}
		if (!config.isObject()) {
			throw new AdminApiException("admin 接口调用失败：POST /console/v1/apps -> 配置不是一个 JSON 对象");
		}
		body.set("config", config);
		// 实测：data 就是新应用的 appId（字符串）
		return send("POST", "/console/v1/apps", body, true, true).get("data").asText();
	}

	/** 调试运行，返回 taskId。inputs 里每个键值对生成一项 {"key": 键, "source": "sys", "value": 值} */
	public String runDebug(String appId, Map<String, String> inputs) {
		ObjectNode body = JACKSON.createObjectNode();
		body.put("app_id", appId);
		ArrayNode inputList = body.putArray("inputs");
		for (Map.Entry<String, String> entry : inputs.entrySet()) {
			ObjectNode item = inputList.addObject();
			item.put("key", entry.getKey());
			item.put("source", "sys");
			item.put("value", entry.getValue());
		}
		return send("POST", "/console/v1/apps/workflow/debug/run-task", body, true, true).get("data")
			.get("task_id")
			.asText();
	}

	/**
	 * 查询结果：返回整个响应体的 JSON 对象（包含 code、message、data），不在这里判断成败。
	 * 任务不存在时 HTTP 状态是 200 但 code 是 500，所以这里只检查传输层，不检查 code，由调用方判断。
	 */
	public JsonNode getTaskProcess(String taskId) {
		ObjectNode body = JACKSON.createObjectNode();
		body.put("task_id", taskId);
		return send("POST", "/console/v1/apps/workflow/debug/get-task-process", body, true, false);
	}

	/** 删除应用。应用编号先做 URL 编码再拼进地址：编号里有空格之类的字符时，请求也能正常发出 */
	public void deleteApp(String appId) {
		if (appId == null) {
			// 调用方的编程错误，不是接口调用失败，所以不用 AdminApiException
			throw new IllegalArgumentException("appId must not be null");
		}
		send("DELETE", "/console/v1/apps/" + URLEncoder.encode(appId, StandardCharsets.UTF_8), null, true, true);
	}

	@Override
	public void close() {
		// 只需要清掉保存的令牌；HttpClient 不需要关闭
		this.token = null;
	}

	/**
	 * 发一次请求并统一处理响应。
	 *
	 * <ul>
	 * <li>HTTP 状态不是 2xx → 抛 {@link AdminApiException}；</li>
	 * <li>响应体不是合法 JSON → 抛 {@link AdminApiException}；</li>
	 * <li>{@code checkCode} 为真且响应体里的 code 不是 200 → 抛 {@link AdminApiException}；</li>
	 * <li>请求本身抛出 IOException 或 InterruptedException → 包装成 {@link AdminApiException}
	 * （InterruptedException 时重新设置线程的中断标志）。</li>
	 * </ul>
	 */
	private JsonNode send(String method, String path, ObjectNode body, boolean authenticated, boolean checkCode) {
		HttpRequest.Builder builder = HttpRequest.newBuilder()
			.uri(URI.create(baseUrl + path))
			.timeout(REQUEST_TIMEOUT)
			.header("Content-Type", "application/json");
		if (authenticated) {
			// 没有登录时也照常发出去：后端返回 401，调用方得到统一的 AdminApiException
			builder.header("Authorization", "Bearer " + (token == null ? "" : token));
		}
		HttpRequest request = (body == null ? builder.method(method, HttpRequest.BodyPublishers.noBody())
				: builder.method(method, HttpRequest.BodyPublishers.ofString(body.toString()))).build();

		HttpResponse<String> response;
		try {
			response = http.send(request, HttpResponse.BodyHandlers.ofString());
		}
		catch (IOException e) {
			// 只带异常的简单类名：IO 异常的消息里可能带有 URL，但不带请求头和请求体
			throw new AdminApiException(
					"admin 接口调用失败：" + method + " " + path + " -> 请求没有完成（" + e.getClass().getSimpleName() + "）", e);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new AdminApiException("admin 接口调用失败：" + method + " " + path + " -> 请求被中断", e);
		}

		int status = response.statusCode();
		String raw = response.body();
		JsonNode parsed = null;
		boolean validJson = raw != null && !raw.isBlank();
		if (validJson) {
			try {
				parsed = JACKSON.readTree(raw);
			}
			catch (JsonProcessingException e) {
				validJson = false;
			}
		}
		if (status < 200 || status >= 300) {
			throw failure(method, path, status, validJson ? parsed : null, !validJson);
		}
		if (!validJson || !parsed.isObject()) {
			throw new AdminApiException(
					"admin 接口调用失败：" + method + " " + path + " -> HTTP " + status + ", 响应体不是合法的 JSON 对象");
		}
		if (checkCode && parsed.path("code").asInt(-1) != 200) {
			throw failure(method, path, status, parsed, false);
		}
		return parsed;
	}

	/** 非 2xx 或 code 不是 200 时拼出异常消息：只有方法、路径、HTTP 状态码和响应里的 code / message */
	private static AdminApiException failure(String method, String path, int status, JsonNode body, boolean bodyNotJson) {
		String code = "<无>";
		String message = "<无>";
		if (body != null) {
			JsonNode codeNode = body.get("code");
			JsonNode messageNode = body.get("message");
			if (codeNode != null && !codeNode.isNull()) {
				code = codeNode.asText();
			}
			if (messageNode != null && !messageNode.isNull()) {
				message = messageNode.asText();
			}
		}
		String reason = bodyNotJson ? "（响应体不是合法的 JSON）" : "";
		return new AdminApiException("admin 接口调用失败：" + method + " " + path + " -> HTTP " + status + ", code=" + code
				+ ", message=" + message + reason);
	}

}
