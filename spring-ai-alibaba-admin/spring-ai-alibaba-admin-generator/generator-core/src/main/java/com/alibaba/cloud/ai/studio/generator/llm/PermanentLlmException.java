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
package com.alibaba.cloud.ai.studio.generator.llm;

/**
 * 永久错误：Dify 不重试的那几类，重试只会白费配额。
 *
 * <p>
 * 对应 Dify 插件 SDK 的 {@code InvokeError} 基类（鉴权失败、请求非法等），以及核心侧"响应体不是合法 JSON 对象"
 * 这一支。本模块里进这一类的是：其它 ≥400 的错误状态（400、401、403、404、408、409、422、425 等）、
 * 200 但响应体为空/不是 JSON/不是 JSON 对象、以及被中断；见 {@code docs/reference/dify-plugins/README.md}
 * 与设计文档 §8。
 *
 * @see LlmException 基类与错误分类的说明
 */
public class PermanentLlmException extends LlmException {

	/**
	 * 构造异常。
	 * @param message 诊断说明；不得含密钥
	 */
	public PermanentLlmException(String message) {
		super(message);
	}

	/**
	 * 构造异常，保留根因。
	 * @param message 诊断说明；不得含密钥
	 * @param cause 根因
	 */
	public PermanentLlmException(String message, Throwable cause) {
		super(message, cause);
	}

}
