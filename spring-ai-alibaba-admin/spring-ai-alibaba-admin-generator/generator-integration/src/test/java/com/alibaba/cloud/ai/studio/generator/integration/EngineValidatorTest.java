package com.alibaba.cloud.ai.studio.generator.integration;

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

}
