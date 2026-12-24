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
package com.alibaba.cloud.ai.studio.generator.generator.graph;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 变量名的界面标签：{@code snake_case} / {@code camelCase} 拆词、每词首字母大写、空格连接。
 *
 * <p>
 * Dify {@code _label_from_variable} 的逐字移植（{@code runner.py:3709-3714}）：
 *
 * <pre>
 * def _label_from_variable(var: str) -&gt; str:
 *     if not var:
 *         return ""
 *     snake = re.sub(r"(?&lt;!^)(?=[A-Z])", "_", var).lower()
 *     return " ".join(part.capitalize() for part in snake.split("_") if part)
 * </pre>
 *
 * <p>
 * 两点与 Python 对齐的细节：</p>
 * <ol>
 * <li>{@code (?&lt;!^)(?=[A-Z])} 是零宽断言——在每个<b>不在串首</b>的大写字母前插入下划线，所以
 * {@code docsURL} 拆成 {@code Docs U R L}（每个大写字母各自成词）。Java 里用
 * {@link Pattern#compile(String)} 的同一条正则加 {@link Matcher#replaceAll(String)} 复现。</li>
 * <li>Python 的 {@code str.capitalize()} 把首字母大写、<b>其余全部小写</b>；{@code str.lower()} 与区域无关，
 * 所以这里用 {@link Locale#ROOT}（用默认区域会在土耳其语等区域把 {@code I} 折错）。</li>
 * </ol>
 *
 * <p>
 * 输入是 ASCII 标识符；Python 那句正则只认 {@code A-Z}，这里不额外加 Unicode 处理。
 *
 * @see runner.py:3709-3714 _label_from_variable
 */
public final class VariableLabels {

	/** Python 正则的等价式：在每个不在串首的大写字母前插入下划线（前后都是零宽断言）。 */
	private static final Pattern CAMEL_BOUNDARY = Pattern.compile("(?<!^)(?=[A-Z])");

	private VariableLabels() {
	}

	/**
	 * 变量名对应的界面标签。
	 * @param variable 变量名（如 {@code docs_url}）；{@code null} 与空串都得到空串（Python 的 {@code if not var}）
	 * @return 每个词首字母大写的标签（如 {@code Docs Url}）
	 * @see runner.py:3709-3714 _label_from_variable
	 */
	public static String fromVariable(String variable) {
		if (variable == null || variable.isEmpty()) {
			return "";
		}
		String snake = CAMEL_BOUNDARY.matcher(variable).replaceAll("_").toLowerCase(Locale.ROOT);
		StringBuilder out = new StringBuilder();
		for (String part : snake.split("_")) {
			if (part.isEmpty()) {
				continue;
			}
			if (out.length() > 0) {
				out.append(' ');
			}
			out.append(Character.toUpperCase(part.charAt(0)));
			if (part.length() > 1) {
				out.append(part.substring(1).toLowerCase(Locale.ROOT));
			}
		}
		return out.toString();
	}

}
