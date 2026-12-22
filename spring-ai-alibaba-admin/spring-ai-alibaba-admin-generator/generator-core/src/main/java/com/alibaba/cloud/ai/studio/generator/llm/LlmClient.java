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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * LLM 调用抽象：非流式的 OpenAI 兼容 chat completion。
 *
 * <p>
 * 对应 Dify 的 {@code model_instance.invoke_llm}：流水线只需要"一组消息进、一段文本与用量出"这一条通路，
 * 所以这里把提供方抽象成接口，便于测试用脚本化假模型替换，也便于后续接别的协议。
 *
 * <p>
 * 本接口不携带任何提供方专属参数：请求体只由 {@code messages} 与调用方给的 {@code params} 组成，
 * 客户端不得偷偷追加（例如对 GLM 硬编码关闭思考）。
 */
public interface LlmClient {

	/**
	 * 单条消息：角色与内容。
	 *
	 * <p>
	 * Dify 侧是 {@code {"role": ..., "content": ...}} 的字典；这里用 record 承载，并提供 {@link #system(String)}、
	 * {@link #user(String)} 两个构造入口。
	 *
	 * <p>
	 * 这两个入口与 {@link #toMap()} 都是 {@code public}：下游的 {@code generator.invoke} 与流水线包在别的包里
	 * 构造消息，包内可见会让它们编译不过。
	 *
	 * @param role 角色，本流水线只用到 {@code "system"} 与 {@code "user"}
	 * @param content 消息正文
	 */
	record Message(String role, String content) {

		/**
		 * system 消息。
		 * @param content 消息正文
		 * @return 角色为 {@code "system"} 的消息
		 */
		public static Message system(String content) {
			return new Message("system", content);
		}

		/**
		 * user 消息。
		 * @param content 消息正文
		 * @return 角色为 {@code "user"} 的消息
		 */
		public static Message user(String content) {
			return new Message("user", content);
		}

		/**
		 * 转成请求体里的消息字典，键序为 {@code role}、{@code content}（与 Dify 发出的顺序一致）。
		 * @return 每次调用新建的 {@link LinkedHashMap}
		 */
		public Map<String, String> toMap() {
			Map<String, String> map = new LinkedHashMap<>();
			map.put("role", role);
			map.put("content", content);
			return map;
		}

	}

	/**
	 * 一次调用的结果：正文与 token 用量。
	 *
	 * <p>
	 * {@code text} 只取 {@code choices[0].message.content}，推理内容（{@code reasoning_content}）不参与解析；
	 * 用量缺失时为 0；{@code finishReason} 缺失时为 {@code null}。
	 *
	 * @param text 正文；模型没给内容时为空串
	 * @param promptTokens 输入 token 数；响应里没有 {@code usage} 时为 0
	 * @param completionTokens 输出 token 数；响应里没有 {@code usage} 时为 0
	 * @param finishReason 结束原因，例如 {@code "stop"}、{@code "length"}；缺失时为 {@code null}
	 */
	record LlmResponse(String text, long promptTokens, long completionTokens, String finishReason) {

		/**
		 * 没有结束原因的响应，{@code finishReason} 置 {@code null}。
		 * @param text 正文
		 * @param promptTokens 输入 token 数
		 * @param completionTokens 输出 token 数
		 */
		public LlmResponse(String text, long promptTokens, long completionTokens) {
			this(text, promptTokens, completionTokens, null);
		}

	}

	/**
	 * 本客户端的模型名。
	 * @return 模型标识
	 */
	String model();

	/**
	 * 发一次非流式 chat completion。
	 * @param messages 消息列表
	 * @param params 追加到请求体上的参数（温度、上限等）；{@code null} 视为没有额外参数
	 * @return 正文与用量
	 * @throws TransientLlmException 连接失败、超时、限流（429）或服务不可用（≥500）
	 * @throws PermanentLlmException 其它错误状态、响应体为空或不是 JSON 对象、以及中断
	 */
	LlmResponse chat(List<Message> messages, Map<String, Object> params);

}
