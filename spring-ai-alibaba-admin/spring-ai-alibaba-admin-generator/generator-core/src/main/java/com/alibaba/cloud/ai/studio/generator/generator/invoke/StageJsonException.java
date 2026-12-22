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
package com.alibaba.cloud.ai.studio.generator.generator.invoke;

/**
 * 某个阶段的模型回复不是合法 JSON 时抛出的异常（未受检）。
 *
 * <p>
 * 对应 Dify 的 {@code _StageJSONError}。{@code stage} 是给人看的阶段名（{@code "Planner"}、{@code "Builder node2"}），
 * 异常消息固定为 {@code "<stage> JSON invalid: <detail>"}；Dify 的 {@code _run_stage} 把整条消息原样写成结果信封里的
 * {@code detail}，并把错误码映射为 {@code INVALID_JSON}。因为 {@code detail} 会输出给用户，它不得夹带被拒绝的回复原文。
 *
 * @see runner.py:282-291 _StageJSONError
 * @see runner.py:935-937 _run_stage（把异常翻译成信封条目）
 */
public final class StageJsonException extends RuntimeException {

	/** 出错的阶段名，例如 {@code "Planner"}、{@code "Builder node2"}。 */
	public final String stage;

	/**
	 * 构造异常；消息为 {@code stage + " JSON invalid: " + detail}。
	 * @param stage 阶段名
	 * @param detail 诊断说明
	 * @see runner.py:289-291 _StageJSONError.__init__
	 */
	public StageJsonException(String stage, String detail) {
		super(stage + " JSON invalid: " + detail);
		this.stage = stage;
	}

}
