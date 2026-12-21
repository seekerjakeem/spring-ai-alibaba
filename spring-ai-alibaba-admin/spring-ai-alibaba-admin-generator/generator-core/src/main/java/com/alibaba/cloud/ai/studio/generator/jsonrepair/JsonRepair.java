/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), json_repair/json_repair.py
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;

/**
 * json-repair 的入口：{@link #loads(String)} 等价于 Python 的 {@code json_repair.loads()}。
 *
 * <p>
 * 输入是合法 JSON 时走快路径（严格解析），否则交给修复解析器 {@link JsonParser}。
 * 只移植 {@code loads()} 走到的路径：无 schema、非 strict、非 stream_stable、不开日志。
 *
 * @see json_repair.py:100-237 repair_json / loads
 */
public final class JsonRepair {

	/** Python 的 json.loads 不认、而 Jackson 开了 ALLOW_NON_NUMERIC_NUMBERS 之后会接受的记号。 */
	private static final String PLUS_INFINITY = "+Infinity";

	/** 快路径解析失败的哨兵。不能用 null 表示失败：合法的 JSON null 解析出来就是 null。 */
	private static final Object NOT_JSON = new Object();

	/**
	 * 快路径用的严格 mapper：开 FAIL_ON_TRAILING_TOKENS（值后面还有内容就不算合法 JSON）和
	 * ALLOW_NON_NUMERIC_NUMBERS（Python 接受 NaN / Infinity / -Infinity），其余保持默认。
	 */
	private static final ObjectMapper STRICT_MAPPER = JsonMapper.builder()
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
			.enable(JsonReadFeature.ALLOW_NON_NUMERIC_NUMBERS)
			.build();

	private JsonRepair() {
	}

	/**
	 * 解析 JSON 文本，格式有问题时尽量修复；等价于 Python 的 {@code json_repair.loads(json_str)}。
	 *
	 * <p>
	 * 返回 Jackson 通用树：对象是 Map，数组是 List，字符串是 String，另有 Boolean、Double、
	 * Integer / Long / BigInteger 与 null。
	 *
	 * @param json 待解析的文本
	 * @return 解析（或修复）后的值；输入里没有任何结构时是空串，输入是 JSON null 字面量时是 null
	 * @throws JsonRepairException 修复解析器失败（例如嵌套过深）
	 * @see json_repair.py:204-237 loads
	 */
	public static Object loads(String json) {
		return loads(json, false);
	}

	/**
	 * 同 {@link #loads(String)}；{@code skipJsonLoads} 为真时跳过快路径，直接走修复解析器
	 * （对应原版的 {@code skip_json_loads}）。
	 *
	 * @see json_repair.py:152-201 repair_json（去掉 schema / logging / 文件输入 / 返回字符串的分支）
	 */
	public static Object loads(String json, boolean skipJsonLoads) {
		// 合法 JSON 的快路径
		if (!skipJsonLoads) {
			Object parsed = tryParseStrict(json);
			if (parsed != NOT_JSON) {
				return parsed;
			}
		}
		// 快路径没成：交给更贵的修复解析器
		try {
			return new JsonParser(json).parse();
		}
		catch (RuntimeException | StackOverflowError e) {
			// 原版只把 RecursionError 换成 ValueError；这里统一包成 JsonRepairException，消息不带输入
			throw new JsonRepairException(e.getClass().getName(), e);
		}
	}

	/**
	 * 严格解析：输入是合法 JSON 时返回解析值（值的类型同 {@link #loads(String)}），否则返回 null。
	 * 任何异常都算不合法。
	 *
	 * <p>
	 * 合法的 JSON null 解析出来也是 null，在这个层面与"不合法"无法区分；{@link #loads} 内部用
	 * {@link #tryParseStrict(String)} 区分这两者。
	 *
	 * @see json_repair.py:155-175 parsed_json = json.loads(json_str)
	 */
	static Object parseStrict(String json) {
		Object parsed = tryParseStrict(json);
		return parsed == NOT_JSON ? null : parsed;
	}

	/**
	 * 严格解析；解析成功返回值，不合法返回哨兵 {@link #NOT_JSON}。
	 * @see json_repair.py:155-175 parsed_json = json.loads(json_str)（异常即视为不合法）
	 */
	private static Object tryParseStrict(String json) {
		if (hasPlusInfinityOutsideStrings(json)) {
			return NOT_JSON;
		}
		try {
			return STRICT_MAPPER.readValue(json, Object.class);
		}
		catch (Exception e) {
			return NOT_JSON;
		}
	}

	/**
	 * 字符串字面量之外是否出现 {@code +Infinity}（没有 Python 对应物，是给 Jackson 与 json.loads 的差异打的补丁）。
	 *
	 * <p>
	 * 这是 Jackson 与 Python 在接受范围上的差异：Jackson 接受它，而 Python 的 json.loads 只认
	 * NaN、Infinity、-Infinity（+NaN、-NaN 两边都拒绝）。不拦下来的话，本该走修复路径的输入会被快路径吞掉。
	 * 扫描时跳过 JSON 字符串字面量，并处理反斜杠转义。
	 */
	private static boolean hasPlusInfinityOutsideStrings(String json) {
		int n = json.length();
		boolean inString = false;
		for (int i = 0; i < n; i++) {
			char c = json.charAt(i);
			if (inString) {
				if (c == '\\') {
					i++; // 反斜杠转义了下一个字符
				}
				else if (c == '"') {
					inString = false;
				}
				continue;
			}
			if (c == '"') {
				inString = true;
			}
			else if (c == '+' && json.startsWith(PLUS_INFINITY, i)) {
				return true;
			}
		}
		return false;
	}

}
