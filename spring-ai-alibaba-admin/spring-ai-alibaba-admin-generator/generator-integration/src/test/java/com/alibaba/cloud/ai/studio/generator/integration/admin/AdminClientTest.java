package com.alibaba.cloud.ai.studio.generator.integration.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

// admin 接口客户端：登录、建应用、调试运行、查询结果、删除应用。
// 需要运行中的 admin 后端和登录密码，所以从环境变量读取配置；没设置 SAAGEN_ADMIN_URL 时整个测试方法跳过，
// 这样默认构建不需要任何服务，也不会失败。
class AdminClientTest {

	// 建一个测试应用，运行一次调试，确认"任务不存在"时能识别出来，最后删除应用
	@Test
	void createsRunsAndDeletesATestApp() throws Exception {
		try (AdminClient c = client()) {
			// 任务不存在：HTTP 是 200，但响应体里的 code 是 500。客户端把整个响应体返回，由调用方判断
			JsonNode missing = c.getTaskProcess("no-such-task");
			assertEquals(500, missing.get("code").asInt());

			String appId = c.createWorkflowApp("saagen-test-" + UUID.randomUUID(), resource("/minimal-workflow.json"));
			try {
				String taskId = c.runDebug(appId, Map.of("query", "hello"));
				assertNotNull(taskId);
				JsonNode result = poll(c, taskId);
				assertEquals("success", result.get("data").get("task_status").asText());
			}
			finally {
				c.deleteApp(appId);
			}
		}
	}

	// 密码错误：抛出 AdminApiException，消息里说明是登录接口返回了 401，且不含密码
	@Test
	void wrongPasswordIsReportedWithoutLeakingIt() {
		Assumptions.assumeTrue(System.getenv("SAAGEN_ADMIN_URL") != null, "set SAAGEN_ADMIN_URL");
		AdminClient client = new AdminClient(System.getenv("SAAGEN_ADMIN_URL"));
		String wrong = "definitely-wrong-" + UUID.randomUUID();
		AdminApiException e = assertThrows(AdminApiException.class,
				() -> client.login(System.getenv().getOrDefault("SAAGEN_ADMIN_USERNAME", "saa"), wrong.toCharArray()));
		assertTrue(e.getMessage().contains("401"), e.getMessage());
		assertFalse(e.getMessage().contains(wrong), "the password must not appear in the message: " + e.getMessage());
	}

	// 没有登录就调用：抛出 AdminApiException（状态码 401）
	@Test
	void callingWithoutLoginIsReported() {
		Assumptions.assumeTrue(System.getenv("SAAGEN_ADMIN_URL") != null, "set SAAGEN_ADMIN_URL");
		AdminClient client = new AdminClient(System.getenv("SAAGEN_ADMIN_URL"));
		AdminApiException e = assertThrows(AdminApiException.class, () -> client.deleteApp("no-such-app"));
		assertTrue(e.getMessage().contains("401"), e.getMessage());
	}

	// 应用编号先做 URL 编码再拼接地址，所以含有非法字符的编号也能正常发出请求，不再抛 IllegalArgumentException。
	// 修复前：deleteApp("no such id") 在客户端就抛出 IllegalArgumentException
	@Test
	void anAppIdWithIllegalCharactersIsSentToTheBackend() {
		try (AdminClient c = client()) {
			// 带空格的编号：编码后地址合法，admin 对不存在的应用执行删除时直接返回成功
			c.deleteApp("no such id");

			// 带斜杠的编号：编码后是 a%2F..%2Fb，admin 对这个地址返回 HTTP 400（响应体不是 JSON），
			// 客户端把它包装成统一的 AdminApiException
			AdminApiException e = assertThrows(AdminApiException.class, () -> c.deleteApp("a/../b"));
			assertTrue(e.getMessage().contains("400"), e.getMessage());
		}
	}

	// 密码为 null：是调用方的编程错误，用 IllegalArgumentException 报告，而不是 NullPointerException
	@Test
	void aNullPasswordIsRejected() {
		AdminClient client = new AdminClient("http://localhost:8080");
		assertThrows(IllegalArgumentException.class, () -> client.login("saa", null));
	}

	// 应用编号为 null：同样是调用方的编程错误。不会发出任何请求，所以不需要后端
	@Test
	void aNullAppIdIsRejected() {
		AdminClient client = new AdminClient("http://localhost:8080");
		assertThrows(IllegalArgumentException.class, () -> client.deleteApp(null));
	}

	// 需要后端的测试统一从这里拿客户端：没设置环境变量就跳过（不是失败）。
	// 没有声明 private，是为了让同一包里的 RealExecutionSmokeTest 也能用。
	static AdminClient client() {
		Assumptions.assumeTrue(System.getenv("SAAGEN_ADMIN_URL") != null,
				"set SAAGEN_ADMIN_URL to run tests against a local admin backend");
		String password = System.getenv("SAAGEN_ADMIN_PASSWORD");
		Assumptions.assumeTrue(password != null, "set SAAGEN_ADMIN_PASSWORD to run tests against a local admin backend");
		AdminClient client = new AdminClient(System.getenv("SAAGEN_ADMIN_URL"));
		client.login(System.getenv().getOrDefault("SAAGEN_ADMIN_USERNAME", "saa"), password.toCharArray());
		return client;
	}

	// 轮询：task_status 不是 "executing" 就返回；最多等 60 秒
	static JsonNode poll(AdminClient client, String taskId) throws InterruptedException {
		JsonNode result = null;
		for (int i = 0; i < 60; i++) {
			result = client.getTaskProcess(taskId);
			JsonNode data = result.get("data");
			if (data != null && data.isObject() && !"executing".equals(data.get("task_status").asText())) {
				return result;
			}
			Thread.sleep(1000);
		}
		fail("the debug task did not finish within 60 seconds; last response: " + (result == null ? "none" : result.get("message")));
		return null;
	}

	static String resource(String path) throws Exception {
		try (InputStream in = AdminClientTest.class.getResourceAsStream(path)) {
			if (in == null) {
				throw new IllegalStateException("test resource not found: " + path);
			}
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

}
