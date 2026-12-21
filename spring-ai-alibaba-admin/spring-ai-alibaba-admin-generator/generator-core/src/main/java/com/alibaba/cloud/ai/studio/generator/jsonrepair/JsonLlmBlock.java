/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), json_repair/parse_string_helpers/parse_json_llm_block.py
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

/**
 * 解析用三个反引号围起来的 {@code ```json … ```} 代码块：命中时返回块里解析出的值，没有命中时返回 {@link Boolean#FALSE}。
 *
 * <p>
 * 命中围栏后会调用 {@link JsonParser#parseJson()}（数组、对象、字符串……的解析），对象解析尚未移植，
 * 所以含 {@code {"…}} 的围栏输入会抛出 {@link UnsupportedOperationException}，这是预期的。
 *
 * @see parse_json_llm_block.py:9-19 parse_json_llm_block
 */
final class JsonLlmBlock {

	private JsonLlmBlock() {
	}

	/**
	 * 找到游标处的 {@code ```json … ```} 块并解析其中的 JSON。
	 *
	 * <p>
	 * 返回约定与原版一致：命中时返回解析出的值；没有命中时返回 {@link Boolean#FALSE}（调用方用 {@code is not False} 判断）。
	 * 所以调用方要用 {@code ==} / {@code !=} 与 {@link Boolean#FALSE} 比较，不能用 {@code equals} 之类的方式判断真假值。
	 *
	 * @param parser 解析器
	 * @return 解析出的值；没有命中时为 {@link Boolean#FALSE}
	 * @see parse_json_llm_block.py:9-19 parse_json_llm_block
	 */
	static Object parse(JsonParser parser) {
		// 找 ```json … ``` 块
		if ("```json".equals(parser.slice(parser.index, parser.index + 7))) {
			int i = parser.skipToCharacter("`", 7);
			if ("```".equals(parser.slice(parser.index + i, parser.index + i + 3))) {
				// 跳过 ```json
				parser.index += 7;
				return parser.parseJson();
			}
		}
		return Boolean.FALSE;
	}

}
