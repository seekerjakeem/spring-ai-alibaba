/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.alibaba.cloud.ai.studio.generator.integration.admin;

/**
 * admin 接口调用失败：HTTP 状态不是 2xx、响应体不是合法 JSON、响应体里的 {@code code} 不是 200，
 * 或者请求本身抛出了 IO 异常 / 被中断。
 *
 * <p>
 * 消息里只有方法、路径、HTTP 状态码和响应里的 code / message，绝不含令牌、密码或请求体。
 */
public final class AdminApiException extends RuntimeException {

	public AdminApiException(String message) {
		super(message);
	}

	public AdminApiException(String message, Throwable cause) {
		super(message, cause);
	}

}
