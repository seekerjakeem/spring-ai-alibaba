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
package com.alibaba.cloud.ai.studio.generator.generator.prompts;

/**
 * runner.py:580-590 {@code _reply_language_instruction} 的逐字移植：显式会话语言 → 追加在 system
 * 提示词之后的文案；{@code null} / 空串（Python 的 falsy）→ {@code ""}，不改独立生成。
 *
 * <p>
 * 逐字节对照（控制者补充 A 节，落盘后与 {@code python3 -I} + {@code ast} 取出的 {@code repr} 复核）：
 * 整段以 {@code \n\n} 起，正文各句以<b>单个空格</b>相连。补充 A 曾预期 {@code Keep JSON keys, …} 那句
 * 前面有一个换行——与现行源码不符：{@code ast} 实测该处是 {@code "(BCP-47: …). Keep"}（一个空格），
 * 按"以 Dify 源码为准"的裁决逐字节照抄，并由
 * {@code DifyPromptTemplatesTest} 的字节钉子断言 {@code "(BCP-47: zh-Hans). Keep JSON keys"}。
 */
public final class ReplyLanguage {

	private ReplyLanguage() {
	}

	/**
	 * 会话回复语言的追加文案（runner.py:584-590 的跨行连接；{@code {reply_language}} 一次插值）。
	 * @param replyLanguage 会话语言（BCP-47）；{@code null} / 空串返回 {@code ""}
	 * @return 追加文案；无语言时为空串
	 */
	public static String instruction(String replyLanguage) {
		if (replyLanguage == null || replyLanguage.isEmpty()) {
			return "";
		}
		return "\n\nWrite human-facing plan title, description, app_name, node labels, purposes, "
				+ "input labels, and generated node title/desc in the session reply language (BCP-47: " + replyLanguage
				+ "). Keep JSON keys, enums, identifiers, variable names, selectors, and code unchanged. "
				+ "Preserve user-supplied literal values, names, URLs, credentials, and business data. "
				+ "This presentation language does not override a requested language for workflow output.";
	}

}
