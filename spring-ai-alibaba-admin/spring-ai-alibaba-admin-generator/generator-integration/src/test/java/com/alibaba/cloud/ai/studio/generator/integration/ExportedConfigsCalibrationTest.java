package com.alibaba.cloud.ai.studio.generator.integration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

// 用 28 份从本地 admin 数据库导出的真实配置，校准"进程内调用 admin 发布校验"的判定。
// 已知结果由探针实跑得到；测试输出与之不一致时不要改这张表，停下来报告
class ExportedConfigsCalibrationTest {

	private static final Set<Integer> PASSES = Set.of(10000, 10001, 10002, 10004, 10005, 10006, 10007, 10010, 10011, 10013, 10014, 10015,
			10016, 10017, 10018, 10019, 10020, 10021, 10024, 10025, 10026, 10027);

	private static final Map<Integer, String> REJECTED = Map.of(10012, "[output] is empty", 10022, "[output] is empty",
			10023, "[output] is empty", 10008, "input param [encode] is empty or is illegal");

	// 顶层没有 nodes（它们是 agent 应用的配置）：预检拦下，不交给引擎
	private static final Set<Integer> STOPPED_BY_PRE_CHECK = Set.of(10003, 10009);

	@Test
	void everyExportedConfigGetsItsKnownVerdict() {
		EngineValidator validator = new EngineValidator();
		for (int id = 10000; id <= 10027; id++) {
			final int configId = id; // 循环变量不是 effectively final，lambda 只能引用这个副本
			EngineValidationResult result = validator.validate(exported(configId));
			if (PASSES.contains(configId)) {
				assertTrue(result.passed(), () -> "config " + configId + " should pass, but: " + result.errors());
			}
			else if (REJECTED.containsKey(configId)) {
				assertFalse(result.passed(), "config " + configId + " should be rejected");
				String expected = REJECTED.get(configId);
				assertTrue(result.errors().stream().anyMatch(e -> e.contains(expected)),
						() -> "config " + configId + " should report \"" + expected + "\", but reported: " + result.errors());
			}
			else {
				assertTrue(STOPPED_BY_PRE_CHECK.contains(configId), "config " + configId + " is not in any known group");
				assertFalse(result.passed(), "config " + configId + " should not pass");
				// 预检拦下：引擎没有被调用，所以 engineCrashed 必须为假
				assertFalse(result.engineCrashed(), () -> "config " + configId + " should be stopped before the engine is called, but: " + result.errors());
				assertTrue(result.errors().stream().anyMatch(e -> e.contains("缺少 nodes")),
						() -> "config " + configId + " should report \"缺少 nodes\", but: " + result.errors());
			}
		}
	}

	private static String exported(int id) {
		String path = "/admin-db-snapshot/" + id + ".json";
		try (InputStream in = ExportedConfigsCalibrationTest.class.getResourceAsStream(path)) {
			if (in == null) {
				throw new IllegalStateException("exported config not found on the classpath: " + path);
			}
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

}
