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

package com.alibaba.cloud.ai.studio.generator.integration;

import java.util.List;

/**
 * 一份 workflow 配置经过 {@link EngineValidator} 之后的判定。
 *
 * <p>
 * {@code engineCrashed} 为真表示 admin 引擎在校验时抛出了异常（而不是给出了字段级错误）；
 * 为假且 {@code passed} 为假时，错误要么来自结构预检，要么来自引擎自己的校验结果。
 */
public record EngineValidationResult(boolean passed, List<String> errors, boolean engineCrashed) {

	public EngineValidationResult {
		errors = List.copyOf(errors);
	}

}
