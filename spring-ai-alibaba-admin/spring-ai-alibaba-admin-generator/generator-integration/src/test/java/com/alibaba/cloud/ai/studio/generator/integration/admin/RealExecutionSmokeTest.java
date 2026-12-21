package com.alibaba.cloud.ai.studio.generator.integration.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.UUID;

import com.alibaba.cloud.ai.studio.generator.integration.EngineValidationResult;
import com.alibaba.cloud.ai.studio.generator.integration.EngineValidator;
import com.fasterxml.jackson.databind.JsonNode;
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
				JsonNode result = AdminClientTest.poll(c, taskId);
				JsonNode data = result.get("data");

				assertEquals("success", data.get("task_status").asText(),
						() -> "task did not succeed: " + data.get("error_code") + " " + data.get("error_info"));
				for (JsonNode e : data.get("node_results")) {
					JsonNode node = e;
					assertEquals("success", node.get("node_status").asText(),
							() -> "node " + node.get("node_id") + " did not succeed: " + node.get("error_info"));
				}
				JsonNode results = data.get("task_results");
				assertEquals(1, results.size(), data::toString);
				// 变量引用必须真的被替换：End 节点输出的是传入的查询内容
				assertEquals("echo: hello-from-saagen", results.get(0).get("node_content").asText());
			}
			finally {
				c.deleteApp(appId);
			}
		}
	}

}
