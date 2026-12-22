package com.alibaba.cloud.ai.studio.generator.generator.invoke;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * {@link ParamClamp} 的行为锚点：期望值移植自 Dify {@code test_runner.py} 的 {@code test_clamp_for_planner_*} 与
 * {@code test_planner_token_budget.py}（原版 {@code _clamp_for_planner} 实跑），一个字都不改；实现与期望值冲突时修实现。
 */
class ParamClampTest {

	@Test void plannerClampLowersHighTemperatureAndKeepsTheRest() {
		Map<String, Object> in = new LinkedHashMap<>(Map.of("temperature", 0.9, "max_tokens", 1024));
		Map<String, Object> out = ParamClamp.clampForPlanner(in, null);
		assertEquals(0.2, (Double) out.get("temperature")); assertEquals(1024, out.get("max_tokens")); assertEquals(0.9, in.get("temperature"));
	}
	@Test void plannerClampPreservesLowTemperature() {
		assertEquals(0.3, ParamClamp.clampForPlanner(Map.of("temperature", 0.3), null).get("temperature"));
	}
	@Test void plannerClampInjectsDefaults() {
		assertEquals(0.2, ParamClamp.clampForPlanner(Map.of(), null).get("temperature"));
		assertEquals(16384, ParamClamp.clampForPlanner(Map.of(), null).get("max_tokens"));
	}
	@ParameterizedTest @CsvSource({"8192.0,8192", "384000.0,16384", "1024.0,1024", "0.5,16384"})
	void injectedBudgetRespectsTheModelMaximum(double maximum, int expected) {
		assertEquals(expected, ParamClamp.clampForPlanner(Map.of("temperature", 0.7), maximum).get("max_tokens"));
	}
	@Test void explicitBudgetAndOtherChoicesArePreserved() {
		Map<String, Object> out = ParamClamp.clampForPlanner(Map.of("max_tokens", 1024, "thinking", true, "reasoning_effort", "high"), 4096.0);
		assertEquals(1024, out.get("max_tokens")); assertEquals(true, out.get("thinking")); assertEquals("high", out.get("reasoning_effort"));
		assertEquals(0.2, out.get("temperature"));
	}
	@Test void nonNumericTemperatureIsLeftAlone() {
		assertEquals("high", ParamClamp.clampForPlanner(Map.of("temperature", "high"), null).get("temperature"));
	}
	@Test void toolRouterClampIsFixed() {
		Map<String, Object> in = Map.of("temperature", 0.9, "max_tokens", 1024);
		Map<String, Object> out = ParamClamp.clampForToolRouter(in);
		assertEquals(0.1, (Double) out.get("temperature")); assertEquals(256, out.get("max_tokens")); assertEquals(1024, in.get("max_tokens"));
	}
	/** Python 的 bool 是 int 的子类：True 会被钳成 0.2，False 原样保留。 */
	@Test void booleanTemperatureCountsAsNumericLikePython() {
		assertEquals(0.2, (Double) ParamClamp.clampForPlanner(Map.of("temperature", Boolean.TRUE), null).get("temperature"));
		assertEquals(Boolean.FALSE, ParamClamp.clampForPlanner(Map.of("temperature", Boolean.FALSE), null).get("temperature"));
	}

}
