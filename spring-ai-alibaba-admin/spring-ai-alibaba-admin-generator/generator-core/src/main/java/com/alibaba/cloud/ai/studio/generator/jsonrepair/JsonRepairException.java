/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), json_repair/json_repair.py
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

/**
 * {@link JsonRepair} 解析失败时抛出的异常（未受检）。
 *
 * <p>
 * 对应原版 repair_json 向外抛出的异常：嵌套过深时的 ValueError，以及解析器内部没有捕获的错误。
 *
 * @see json_repair.py:174-175 except (json.JSONDecodeError, TypeError, ValueError)
 * @see json_repair.py:189-190 RecursionError
 */
public class JsonRepairException extends RuntimeException {

	/**
	 * @param message 异常说明
	 * @see json_repair.py:189-190 RecursionError
	 */
	public JsonRepairException(String message) {
		super(message);
	}

	/**
	 * @param message 异常说明
	 * @param cause 修复解析器抛出的原始异常
	 * @see json_repair.py:189-190 RecursionError（原版：raise ValueError(...) from exc）
	 */
	public JsonRepairException(String message, Throwable cause) {
		super(message, cause);
	}

}
