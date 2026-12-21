/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), json_repair/utils/json_context.py
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

/**
 * 解析时所处的上下文种类：对象键、对象值，或数组。
 *
 * @see json_context.py:6-9 ContextValues
 */
enum ContextValues {
	OBJECT_KEY, OBJECT_VALUE, ARRAY
}
