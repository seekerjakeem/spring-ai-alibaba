package com.alibaba.cloud.ai.studio.generator;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * 分层约束的机械检查：{@code generator-core} 是纯 Java，不得依赖 admin 引擎与 Spring。
 *
 * <p>
 * 理由：core 层是对 Dify 生成逻辑的逐函数移植，忠实度是它的全部意义。一旦 import 了 admin 或 Spring 的类，
 * 就可能顺着手用它们的写法，把移植带偏；也会把 admin 的技术栈拖进一个本该秒级构建的模块。
 *
 * <p>
 * 规则：{@code src/main/java} 下每个源文件的每一条 import 都必须满足其一——
 * 是 Java 标准库（{@code java.}）、本模块自己的包（{@code com.alibaba.cloud.ai.studio.generator}）、
 * 或在允许清单里（目前只有 Jackson）。测试源不受此限制：测试可以用 JUnit。
 */
class GeneratorLayeringTest {

	/** 允许引入的第三方包前缀。新增任何一项都必须在设计文档里写明理由。 */
	private static final List<String> ALLOWED = List.of("com.fasterxml.jackson.");

	private static final Pattern IMPORT = Pattern.compile("^import\\s+(?:static\\s+)?([\\w.]+)");

	@Test
	void coreDoesNotImportAdminOrSpring() throws IOException {
		Path root = moduleRoot().resolve("src/main/java");
		assertTrue(Files.isDirectory(root), "source root not found: " + root);

		List<String> violations = new ArrayList<>();
		int imports = 0;
		List<Path> sources;
		try (Stream<Path> s = Files.walk(root)) {
			sources = s.filter(p -> p.toString().endsWith(".java")).toList();
		}
		assertFalse(sources.isEmpty(), "no Java sources under " + root);
		for (Path file : sources) {
			for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
				String trimmed = line.strip();
				if (trimmed.startsWith("import ")) {
					Matcher m = IMPORT.matcher(trimmed);
					assertTrue(m.find(), "unparsed import in " + file + ": " + trimmed);
					imports++;
					String name = m.group(1);
					boolean ok = name.startsWith("java.") || name.startsWith("com.alibaba.cloud.ai.studio.generator")
							|| ALLOWED.stream().anyMatch(name::startsWith);
					if (!ok) {
						violations.add(moduleRoot().relativize(file) + ": " + name);
					}
				}
			}
		}
		assertTrue(imports > 0, "no import statements found under " + root);
		assertTrue(violations.isEmpty(), "generator-core must not depend on admin or Spring; offending imports:\n  "
				+ String.join("\n  ", violations));
	}

	// surefire 的工作目录是模块目录；从类路径位置往上找，以免依赖具体的工作目录
	private static Path moduleRoot() {
		Path p = Paths.get(GeneratorLayeringTest.class.getProtectionDomain().getCodeSource().getLocation().getPath()).toAbsolutePath();
		while (p != null && !Files.isDirectory(p.resolve("src/main/java"))) {
			p = p.getParent();
		}
		if (p == null) {
			throw new IllegalStateException("module root with src/main/java not found above the test classes");
		}
		return p;
	}

}
