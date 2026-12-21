package com.alibaba.cloud.ai.studio.generator.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

// 结构预检：在调用 admin 发布校验之前，把"会让引擎崩溃"的配置拦下来并给出明确错误。
// 规则全部来自实测，见 docs/superpowers/plans/2026-12-21-plan-v-real-engine-verification.md
class EngineValidatorTest {

	// 没有节点：已发布的空壳配置正是这种，引擎在校验时抛 NullPointerException
	@Test
	void emptyNodeListIsReportedBeforeTheEngineIsCalled() {
		EngineValidationResult r = new EngineValidator().validate("{\"nodes\": [], \"edges\": [], \"global_config\": {}}");
		assertFalse(r.passed());
		assertFalse(r.engineCrashed()); // 预检拦下了，没有交给引擎
		assertTrue(r.errors().stream().anyMatch(e -> e.contains("nodes")), r.errors()::toString);
	}

	// 不是合法的 JSON
	@Test
	void invalidJsonIsReported() {
		EngineValidationResult r = new EngineValidator().validate("{not json");
		assertFalse(r.passed());
		assertFalse(r.engineCrashed());
		assertTrue(r.errors().stream().anyMatch(e -> e.contains("JSON")), r.errors()::toString);
	}

	// 节点类型没有对应的处理器（AppCustom 是 admin 枚举里的合法类型，但没有处理器，引擎会空指针）
	@Test
	void nodeTypeWithoutProcessorIsReportedWithItsId() {
		String config = "{\"nodes\": [{\"id\": \"AppCustom_abcd\", \"type\": \"AppCustom\", \"config\": {}}], \"edges\": [], \"global_config\": {}}";
		EngineValidationResult r = new EngineValidator().validate(config);
		assertFalse(r.passed());
		assertFalse(r.engineCrashed());
		assertTrue(r.errors().stream().anyMatch(e -> e.contains("AppCustom_abcd")), r.errors()::toString);
	}

	// Judge、VariableAssign、VariableHandle 的 node_param 即使是空对象，引擎仍然崩溃——预检必须拦下这 3 种
	@Test
	void nodeTypesThatCrashOnAnEmptyNodeParamAreReported() {
		for (String type : new String[] { "Judge", "VariableAssign", "VariableHandle" }) {
			String config = "{\"nodes\": [{\"id\": \"" + type + "_abcd\", \"type\": \"" + type
					+ "\", \"config\": {\"node_param\": {}}}], \"edges\": [], \"global_config\": {}}";
			EngineValidationResult r = new EngineValidator().validate(config);
			assertFalse(r.passed(), type);
			assertFalse(r.engineCrashed(), type + " should have been stopped by the pre-check: " + r.errors());
			assertTrue(r.errors().stream().anyMatch(e -> e.contains(type + "_abcd")), () -> type + ": " + r.errors());
		}
	}

	// 其它类型给了空的 node_param 之后引擎不会崩溃，而是给出准确的字段级错误——交给引擎去报
	@Test
	void missingFieldsOfOtherTypesAreReportedByTheEngineItself() {
		String config = "{\"nodes\": [{\"id\": \"LLM_abcd\", \"type\": \"LLM\", \"config\": {\"node_param\": {}}}], \"edges\": [], \"global_config\": {}}";
		EngineValidationResult r = new EngineValidator().validate(config);
		assertFalse(r.passed());
		assertFalse(r.engineCrashed());
		assertTrue(r.errors().stream().anyMatch(e -> e.contains("LLM_abcd")), r.errors()::toString);
		assertTrue(r.errors().stream().anyMatch(e -> e.contains("modelConfig")), r.errors()::toString); // 引擎自己报的字段级错误
	}

	// 一份能通过的配置：Start → End，End 节点有输出
	@Test
	void minimalValidConfigPasses() {
		String config = "{\"nodes\": ["
				+ "{\"id\": \"Start_abcd\", \"type\": \"Start\", \"config\": {\"node_param\": {}, \"input_params\": [], \"output_params\": []}},"
				+ "{\"id\": \"End_abcd\", \"type\": \"End\", \"config\": {\"node_param\": {\"output_type\": \"text\", \"text_template\": \"done\"}}}"
				+ "], \"edges\": [{\"id\": \"Start_abcd-End_abcd\", \"source\": \"Start_abcd\", \"source_handle\": \"Start_abcd\", \"target\": \"End_abcd\", \"target_handle\": \"End_abcd\"}], \"global_config\": {}}";
		EngineValidationResult r = new EngineValidator().validate(config);
		assertTrue(r.passed(), r.errors()::toString);
		assertFalse(r.engineCrashed());
	}

	// 能通过结构预检、却解析不成 admin 工作流配置的输入：返回"未通过"和明确的错误，不把异常抛给调用者
	@Test
	void configsThatCannotBeParsedAreReportedNotThrown() {
		String start = "{\"id\": \"Start_abcd\", \"type\": \"Start\", \"config\": {\"node_param\": {}}}";
		String[] configs = {
				// global_config 是字符串
				"{\"nodes\": [" + start + "], \"edges\": [], \"global_config\": \"oops\"}",
				// 节点的 config 是字符串（预检报"缺少 node_param"，不会走到解析，所以这条不需要出现在这里）
				// 节点的 node_param 是字符串（同理，预检会拦下）
				// 节点的 input_params 是字符串
				"{\"nodes\": [{\"id\": \"Start_abcd\", \"type\": \"Start\", \"config\": {\"node_param\": {}, \"input_params\": \"oops\"}}], \"edges\": []}" };
		for (String config : configs) {
			EngineValidationResult r = new EngineValidator().validate(config);
			assertFalse(r.passed(), config);
			assertFalse(r.engineCrashed(), "a parse failure is not an engine crash: " + r.errors());
			assertEquals(1, r.errors().size(), config);
			assertTrue(r.errors().get(0).startsWith("配置无法解析成 admin 的工作流配置："), () -> config + " -> " + r.errors());
		}
	}

	// 解析失败的错误信息指出出错的字段，但不回显配置里的值
	@Test
	void parseErrorsLocateTheFieldWithoutEchoingTheConfig() {
		String config = "{\"nodes\": [{\"id\": \"Start_abcd\", \"type\": \"Start\", \"config\": {\"node_param\": {}, \"input_params\": \"SECRET-MARKER-VALUE\"}}], \"edges\": []}";
		EngineValidationResult r = new EngineValidator().validate(config);
		assertFalse(r.passed());
		String error = r.errors().get(0);
		assertTrue(error.endsWith("出错字段：nodes[0].config.input_params"), () -> "should end with the field path: " + error);
		assertFalse(error.contains("SECRET-MARKER-VALUE"), "must not echo config values: " + error);
		// 去掉了开头的异常类名前缀：前缀之后的部分不以 Java 类名加 ": " 开头
		String body = error.substring("配置无法解析成 admin 的工作流配置：".length());
		assertFalse(body.matches("[\\w.$]+: .*"), "must not start with an exception class name: " + body);
	}

	// 解析失败的信息不能带出配置里的值：字段是字符串而 admin 期望对象时，解析器会把值写进消息，这里要去掉
	@Test
	void parseErrorsDoNotEchoAStringValueGivenWhereAnObjectIsExpected() {
		String config = "{\"nodes\": [{\"id\": \"Start_abcd\", \"type\": \"Start\", \"config\": {\"node_param\": {}}}], \"edges\": [], \"global_config\": \"SECRET-MARKER-VALUE\"}";
		EngineValidationResult r = new EngineValidator().validate(config);
		assertFalse(r.passed());
		assertFalse(r.engineCrashed());
		assertEquals(1, r.errors().size());
		String error = r.errors().get(0);
		assertFalse(error.contains("SECRET-MARKER-VALUE"), "must not echo config values: " + error);
		assertTrue(error.contains("'(值已省略)'"), () -> "the value is replaced by a placeholder: " + error);
		assertTrue(error.endsWith("出错字段：global_config"), () -> error);
	}

	// 没有 edges：解析会成功、随后引擎崩溃，所以由预检拦下，不交给引擎
	@Test
	void missingEdgesIsStoppedByThePreCheck() {
		String node = "{\"id\": \"Start_abcd\", \"type\": \"Start\", \"config\": {\"node_param\": {}}}";
		for (String config : new String[] {
				"{\"nodes\": [" + node + "]}",                        // 没有 edges 字段
				"{\"nodes\": [" + node + "], \"edges\": null}",     // edges 为 null
				"{\"nodes\": [" + node + "], \"edges\": {}}",       // edges 是对象
				"{\"nodes\": [" + node + "], \"edges\": \"oops\"}", // edges 是字符串
				"{\"nodes\": [" + node + "], \"edges\": 5}",         // edges 是数字
		}) {
			EngineValidationResult r = new EngineValidator().validate(config);
			assertFalse(r.passed(), config);
			assertFalse(r.engineCrashed(), "must be stopped before the engine is called: " + r.errors());
			assertTrue(r.errors().stream().anyMatch(e -> e.contains("缺少 edges")), () -> config + " -> " + r.errors());
		}
	}

	// 节点没有 id：同样由预检拦下；validate(null) 返回"未通过"而不是抛异常
	@Test
	void nodeWithoutIdAndNullInputAreReported() {
		String noId = "{\"nodes\": [{\"type\": \"Start\", \"config\": {\"node_param\": {}}}], \"edges\": []}";
		EngineValidationResult r = new EngineValidator().validate(noId);
		assertFalse(r.passed());
		assertFalse(r.engineCrashed());
		assertTrue(r.errors().stream().anyMatch(e -> e.contains("缺少 id")), r.errors()::toString);

		EngineValidationResult n = new EngineValidator().validate(null);
		assertFalse(n.passed());
		assertFalse(n.engineCrashed());
		assertTrue(n.errors().stream().anyMatch(e -> e.contains("配置为空")), n.errors()::toString);
	}

}
