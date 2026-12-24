package com.alibaba.cloud.ai.studio.generator.generator;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 测试里的 JSON 读写，全程走 Jackson（计划 4a 的测试辅助，各任务的测试共用）。
 *
 * <p>
 * 读出来的树就是流水线的内部形状：对象是保持键序的 {@link java.util.LinkedHashMap}，数组是 {@code ArrayList}，
 * 小整数是 {@code Integer}，小数是 {@code Double}——与流水线解析模型输出得到的是同一套类型，所以测试里手搭的
 * 期望值可以与实现产出的树按值相等比较。JSON 不合法时抛 {@link UncheckedIOException}，测试不必到处声明受检异常。
 */
public final class Json {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
	};

	private static final TypeReference<List<Object>> LIST_TYPE = new TypeReference<>() {
	};

	private Json() {
	}

	/** 把一段 JSON 文本读成通用的 JSON 树（对象 / 数组 / 标量）。 */
	public static Object read(String json) {
		try {
			return MAPPER.readValue(json, Object.class);
		}
		catch (IOException e) {
			throw new UncheckedIOException("invalid JSON: " + json, e);
		}
	}

	/** 把一段 JSON 对象文本读成保持键序的映射；不是对象时抛 {@link UncheckedIOException}。 */
	public static Map<String, Object> readMap(String json) {
		try {
			return MAPPER.readValue(json, MAP_TYPE);
		}
		catch (IOException e) {
			throw new UncheckedIOException("expected a JSON object: " + json, e);
		}
	}

	/** 把一段 JSON 数组文本读成列表；不是数组时抛 {@link UncheckedIOException}。 */
	public static List<Object> readList(String json) {
		try {
			return MAPPER.readValue(json, LIST_TYPE);
		}
		catch (IOException e) {
			throw new UncheckedIOException("expected a JSON array: " + json, e);
		}
	}

	/** 写成紧凑的 JSON 文本（无空白，保持键序）。 */
	public static String write(Object value) {
		try {
			return MAPPER.writeValueAsString(value);
		}
		catch (IOException e) {
			throw new UncheckedIOException("failed to write JSON value: " + value, e);
		}
	}

	/** 经 Jackson 往返的深拷贝：结果与入参按值相等，但不是同一个对象，且不共享任何可变的子容器。 */
	@SuppressWarnings("unchecked")
	public static <T> T copy(Object value) {
		try {
			return (T) MAPPER.readValue(MAPPER.writeValueAsBytes(value), Object.class);
		}
		catch (IOException e) {
			throw new UncheckedIOException("failed to copy JSON value: " + value, e);
		}
	}

}
