package com.alibaba.cloud.ai.studio.generator.integration.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.UUID;

import com.alibaba.cloud.ai.studio.generator.integration.EngineValidationResult;
import com.alibaba.cloud.ai.studio.generator.integration.EngineValidator;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

// 真实执行：一份配置先通过引擎校验，再导入 admin 真实运行。
// 与 AdminClientTest 同包，共用它的 client()、poll()、resource()；没设置 SAAGEN_ADMIN_URL 时跳过。
class RealExecutionSmokeTest {

	// 真实执行：一份配置先通过引擎校验，再导入 admin 真实运行
	@Test
	void minimalWorkflowRunsEndToEnd() throws Exception {
		String config = AdminClientTest.resource("/minimal-workflow.json");

		// 第一层：进程内的引擎校验必须通过
		EngineValidationResult validation = new EngineValidator().validate(config);
		assertTrue(validation.passed(), () -> "must pass engine validation first: " + validation.errors());

		// 第二层：导入 admin 真实运行
		try (AdminClient c = AdminClientTest.client()) {
			String appId = c.createWorkflowApp("saagen-test-" + UUID.randomUUID(), config);
			try {
				String taskId = c.runDebug(appId, Map.of("query", "hello-from-saagen"));
				JsonObject result = AdminClientTest.poll(c, taskId);
				JsonObject data = result.get("data").getAsJsonObject();

				assertEquals("success", data.get("task_status").getAsString(),
						() -> "task did not succeed: " + data.get("error_code") + " " + data.get("error_info"));
				for (JsonElement e : data.getAsJsonArray("node_results")) {
					JsonObject node = e.getAsJsonObject();
					assertEquals("success", node.get("node_status").getAsString(),
							() -> "node " + node.get("node_id") + " did not succeed: " + node.get("error_info"));
				}
				JsonArray results = data.getAsJsonArray("task_results");
				assertEquals(1, results.size(), data::toString);
				// 变量引用必须真的被替换：End 节点输出的是传入的查询内容
				assertEquals("echo: hello-from-saagen", results.get(0).getAsJsonObject().get("node_content").getAsString());
			}
			finally {
				c.deleteApp(appId);
			}
		}
	}

}
