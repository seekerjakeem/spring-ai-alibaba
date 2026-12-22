/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), json_repair/parse_object.py
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 对象解析：原版把各解析方法拆在单独的文件里，这是 {@code parse_object} 那一个。
 *
 * <p>
 * 只移植 {@code loads()} 走到的路径：schema、strict 与日志相关的分支都已删去，其余控制流与语句顺序照原版。
 * 原版里只与 schema 有关的 {@code _finalize_object} 与 {@code _resolve_object_property_schema} 不移植：
 * 没有 schema 时前者直接返回 {@code obj}，后者不被调用。
 *
 * <p>
 * 这是整个移植里唯一会改写输入的地方（{@link #splitObjectOnDuplicateKey} 与 {@link #repairEmptyObjectResult}），
 * 一律通过 {@link JsonParser#replaceJsonStr(String)}，它同时更新文本与码点表，并且不移动游标。
 *
 * @see parse_object.py:35-485 parse_object
 */
final class ObjectParser {

	private ObjectParser() {
	}

	/**
	 * 去掉 body 里的注释（'#'、'//' 行注释与 '/'*'…'*'/' 块注释），引号里的内容原样保留。
	 * 按下标逐码点扫描 body：{@code body[index]}、{@code len(body)}、{@code body[index : index + 2]} 都按码点计。
	 * @param body 已经取出来的那段文本（不是输入）
	 * @return 去掉注释后的文本
	 * @see parse_object.py:35-79 _strip_comments_for_empty_object_classification
	 */
	static String stripCommentsForEmptyObjectClassification(String body) {
		int[] chars = body.codePoints().toArray();
		int length = chars.length;
		StringBuilder stripped = new StringBuilder();
		String inQuote = null;
		int backslashes = 0;
		int index = 0;
		while (index < length) {
			String char_ = at(chars, index);
			String nextChar = index + 1 < length ? at(chars, index + 1) : "";

			if ("\\".equals(char_)) {
				backslashes++;
				stripped.append(char_);
				index++;
				continue;
			}
			if (inQuote != null) {
				stripped.append(char_);
				if (inQuote.equals(char_) && backslashes % 2 == 0) {
					inQuote = null;
				}
				backslashes = 0;
				index++;
				continue;
			}
			if (ParserConstants.isStringDelimiter(char_) && backslashes % 2 == 0) {
				inQuote = char_;
				stripped.append(char_);
				backslashes = 0;
				index++;
				continue;
			}
			backslashes = 0;

			if ("#".equals(char_) || ("/".equals(char_) && "/".equals(nextChar))) {
				index += "/".equals(char_) ? 2 : 1;
				while (index < length && !PyStr.in(at(chars, index), "\n", "\r")) {
					index++;
				}
				continue;
			}
			if ("/".equals(char_) && "*".equals(nextChar)) {
				index += 2;
				while (index < length - 1 && !"*/".equals(new String(chars, index, 2))) {
					index++;
				}
				index = Math.min(index + 2, length);
				continue;
			}

			stripped.append(char_);
			index++;
		}

		return stripped.toString();
	}

	/** {@code body[index]}：码点数组 index 处的字符，即一个完整码点的字符串。 */
	private static String at(int[] chars, int index) {
		return new String(Character.toChars(chars[index]));
	}

	/**
	 * 解析出的对象为空但花括号里还有内容时，判断该怎么修复：保持为空对象（"keep"）、
	 * 改写输入后按对象重新解析（"object"），还是按数组重新解析（"array"）。
	 *
	 * <p>
	 * 这里对 {@code attempted_object}、{@code body} 的操作都是对**已经取出来的那段文本**做的，不是对输入做的。
	 * 只在有 schema 修复器时才会出现的 "schema_set_object" 分支删去。
	 *
	 * @param self 解析器（原版的 self）
	 * @param startIndex 进入 parse_object 时的游标（指向 '{' 的后一个位置）
	 * @return 分类与规范化后的对象文本；分类不是 "object" 时文本为 null
	 * @see parse_object.py:82-129 _classify_empty_object_repair
	 */
	static Classification classifyEmptyObjectRepair(JsonParser self, int startIndex) {
		String attemptedObject = self.slice(startIndex - 1, self.index + 1);
		String body = PyStr.slice(attemptedObject, 1, null);
		body = PyStr.removeSuffix(body, "}");
		body = lstrip(body);
		if (body.isEmpty()) {
			return new Classification("keep", null);
		}
		if ((body.startsWith("\\\"") && body.contains("\\\":")) || (body.startsWith("\\'") && body.contains("\\':"))) {
			String normalizedObject = attemptedObject.replace("\\\"", "\"").replace("\\'", "'");
			return new Classification("object", normalizedObject);
		}
		body = lstrip(stripCommentsForEmptyObjectClassification(body));
		if (body.isEmpty()) {
			return new Classification("keep", null);
		}

		String inQuote = null;
		int backslashes = 0;
		for (String char_ : codePointsOf(body)) {
			if ("\\".equals(char_)) {
				backslashes++;
				continue;
			}
			if (inQuote != null) {
				if (inQuote.equals(char_) && backslashes % 2 == 0) {
					inQuote = null;
				}
			}
			else if (ParserConstants.isStringDelimiter(char_) && backslashes % 2 == 0) {
				inQuote = char_;
			}
			else if (":".equals(char_) && backslashes % 2 == 0) {
				return new Classification("keep", null);
			}
			backslashes = 0;
		}
		return new Classification("array", null);
	}

	/** {@link #classifyEmptyObjectRepair} 的返回值：原版是 {@code tuple[str, str | None]}。 */
	record Classification(String repair, String normalizedObject) {
	}

	/** {@code for char in body}：按码点逐个取出 body 的字符。 */
	private static List<String> codePointsOf(String s) {
		int[] codePoints = s.codePoints().toArray();
		List<String> chars = new ArrayList<>(codePoints.length);
		for (int codePoint : codePoints) {
			chars.add(new String(Character.toChars(codePoint)));
		}
		return chars;
	}

	/**
	 * {@code str.lstrip()}：去掉开头的空白，按码点；空白判断用 Python 的 {@code isspace()}（{@link PyStr#isSpace(String)}）。
	 * 不用 {@link String#strip()}：它不认 U+00A0、U+2007、U+202F 这些 Python 认为是空白的字符。
	 */
	private static String lstrip(String s) {
		int[] codePoints = s.codePoints().toArray();
		int i = 0;
		while (i < codePoints.length && PyStr.isSpace(at(codePoints, i))) {
			i++;
		}
		return new String(codePoints, i, codePoints.length - i);
	}

	/**
	 * 对象键位置上遇到 '[' 时，尝试把后面的数组并入上一个键对应的列表（表格型数据的续行）。
	 * 会修改已经解析好的值：把上一个键对应的列表末尾的非列表元素取出来，再按固定长度重新分组放回去。
	 * @param self 解析器（原版的 self）
	 * @param obj 正在解析的对象
	 * @return 是否并入（并入时游标已经越过这段数组）
	 * @see parse_object.py:132-178 _merge_object_array_continuation
	 */
	static boolean mergeObjectArrayContinuation(JsonParser self, Map<String, Object> obj) {
		String prevKey = obj.isEmpty() ? null : lastKey(obj);
		// self.strict 恒为假，原版条件里的 self.strict 删去。
		// 原版写的是 `not prev_key`：空字符串在 Python 里是假值，所以"上一个键是空字符串"时也不做并入
		if (prevKey == null || prevKey.isEmpty() || !(obj.get(prevKey) instanceof List)) {
			return false;
		}

		self.index++;
		Object newArray = self.parseArray();
		if (newArray instanceof List<?> newList) {
			Object prevValue = obj.get(prevKey);
			if (prevValue instanceof List<?>) {
				@SuppressWarnings("unchecked")
				List<Object> prevValueList = (List<Object>) prevValue;
				List<Integer> listLengths = new ArrayList<>();
				for (Object item : prevValueList) {
					if (item instanceof List<?> itemAsList) {
						listLengths.add(itemAsList.size());
					}
				}
				Integer expectedLen = (!listLengths.isEmpty() && allEqual(listLengths)) ? listLengths.get(0) : null;
				if (expectedLen != null && expectedLen != 0) {
					List<Object> tail = new ArrayList<>();
					while (!prevValueList.isEmpty() && !(prevValueList.get(prevValueList.size() - 1) instanceof List)) {
						tail.add(prevValueList.remove(prevValueList.size() - 1));
					}
					if (!tail.isEmpty()) {
						Collections.reverse(tail);
						if (tail.size() % expectedLen == 0) {
							// 把末尾那些不在内层数组里的值按 expectedLen 分组成行
							for (int i = 0; i < tail.size(); i += expectedLen) {
								prevValueList.add(new ArrayList<>(tail.subList(i, i + expectedLen)));
							}
						}
						else {
							prevValueList.addAll(tail);
						}
					}
					if (!newList.isEmpty()) {
						if (allLists(newList)) {
							prevValueList.addAll(newList);
						}
						else {
							prevValueList.add(newList);
						}
					}
				}
				else {
					prevValueList
						.addAll(newList.size() == 1 && newList.get(0) instanceof List ? (List<?>) newList.get(0) : newList);
				}
			}
		}

		self.skipWhitespaces();
		if (",".equals(self.getCharAt())) {
			self.index++;
		}
		self.skipWhitespaces();
		return true;
	}

	/** {@code list(obj.keys())[-1] if obj else None}：obj 非空时最后一个键。 */
	private static String lastKey(Map<String, Object> obj) {
		String last = null;
		for (String key : obj.keySet()) {
			last = key;
		}
		return last;
	}

	/** {@code all(length == list_lengths[0] for length in list_lengths)}，list_lengths 非空。 */
	private static boolean allEqual(List<Integer> listLengths) {
		for (int length : listLengths) {
			if (length != listLengths.get(0)) {
				return false;
			}
		}
		return true;
	}

	/** {@code all(isinstance(item, list) for item in new_array)}。 */
	private static boolean allLists(List<?> list) {
		for (Object item : list) {
			if (!(item instanceof List)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * 解析对象的一个键；在 OBJECT_KEY 上下文里解析，返回键与回退下标（重复键拆分对象时把游标退回的位置）。
	 * @param self 解析器（原版的 self）
	 * @param obj 正在解析的对象
	 * @return 键与回退下标（原版是 {@code tuple[str, int]}）
	 * @see parse_object.py:181-208 _parse_object_key
	 */
	static KeyResult parseObjectKey(JsonParser self, Map<String, Object> obj) {
		String key = "";
		int rollbackIndex = self.index;
		self.context.set(ContextValues.OBJECT_KEY);
		try {
			while (self.getCharAt() != null) {
				rollbackIndex = self.index;
				if ("[".equals(self.getCharAt()) && key.isEmpty() && mergeObjectArrayContinuation(self, obj)) {
					continue;
				}

				String rawKey = (String) self.parseString();
				key = rawKey;
				if (key.isEmpty()) {
					self.skipWhitespaces();
				}
				// strict 下空键报错的分支删去
				if (!key.isEmpty() || PyStr.in(self.getCharAt(), ":", "}")) {
					break;
				}
			}
		}
		finally {
			self.context.reset();
		}
		return new KeyResult(key, rollbackIndex);
	}

	/** {@link #parseObjectKey} 的返回值：原版是 {@code tuple[str, int]}。 */
	record KeyResult(String key, int rollbackIndex) {
	}

	/**
	 * 解析对象时遇到重复键：判断是否该在这里把对象拆开（把当前这个键留给下一个对象）。
	 * 只有当重复键前面是逗号、后面紧跟 ':'、并且键是以引号开头时才不拆（保留"重复键覆盖"的行为）。
	 * @param self 解析器（原版的 self）
	 * @param rollbackIndex 当前键的起始下标（parse_object_key 返回的回退下标）
	 * @return 是否拆分
	 * @see parse_object.py:211-219 _should_split_duplicate_object
	 */
	static boolean shouldSplitDuplicateObject(JsonParser self, int rollbackIndex) {
		int lookbackIdx = rollbackIndex - self.index - 1;
		String prevNonWhitespace = self.getCharAt(lookbackIdx);
		while (prevNonWhitespace != null && PyStr.isSpace(prevNonWhitespace)) {
			lookbackIdx--;
			prevNonWhitespace = self.getCharAt(lookbackIdx);
		}
		String keyStartChar = self.getCharAt(rollbackIndex - self.index);
		String nextNonWhitespace = self.getCharAt(self.scrollWhitespaces(0));
		return !(ParserConstants.isStringDelimiter(keyStartChar) && ",".equals(prevNonWhitespace)
				&& ":".equals(nextNonWhitespace));
	}

	/**
	 * 在重复键处把对象拆开：把游标退到回退下标的前一位，并把输入里游标后一个位置的字符改写成 '{'
	 * （整个移植里唯一改写输入的两处之一，通过 {@link JsonParser#replaceJsonStr(String)}）。
	 * @param self 解析器（原版的 self）
	 * @param rollbackIndex 当前键的起始下标
	 * @see parse_object.py:222-224 _split_object_on_duplicate_key
	 */
	static void splitObjectOnDuplicateKey(JsonParser self, int rollbackIndex) {
		self.index = rollbackIndex - 1;
		self.replaceJsonStr(self.slice(null, self.index + 1) + "{" + self.slice(self.index + 1, null));
	}

	/**
	 * 解析对象的一个值：在 OBJECT_VALUE 上下文里解析；值的位置上是逗号或右花括号时当作缺值，返回空串
	 * （原版在这里记日志）。
	 * @param self 解析器（原版的 self）
	 * @return 解析出的值
	 * @see parse_object.py:271-293 _parse_object_value
	 */
	static Object parseObjectValue(JsonParser self) {
		self.context.set(ContextValues.OBJECT_VALUE);
		try {
			self.skipWhitespaces();
			String char_ = self.getCharAt();
			if (PyStr.in(char_, ",", "}")) {
				return "";
			}
			return self.parseJson();
		}
		finally {
			self.context.reset();
		}
	}

	/**
	 * 解析出的对象为空、但花括号里还有内容时的修复：按分类改写输入后按对象重新解析，或按数组重新解析。
	 * 重新解析在 OBJECT_KEY 上下文里进行，并把该上下文延迟到下一次 parse_json 才生效。
	 * @param self 解析器（原版的 self）
	 * @param obj 解析出的对象（为空）
	 * @param startIndex 进入 parse_object 时的游标
	 * @return 是否已修复；已修复时带上修复后的值（原版是 {@code tuple[bool, JSONReturnType]}）
	 * @see parse_object.py:296-342 _repair_empty_object_result
	 */
	static RepairResult repairEmptyObjectResult(JsonParser self, Map<String, Object> obj, int startIndex) {
		if (!obj.isEmpty() || self.index - startIndex <= 2) {
			return new RepairResult(false, null);
		}

		// strict 下报错的分支删去
		Classification classification = classifyEmptyObjectRepair(self, startIndex);
		String emptyObjectRepair = classification.repair();
		String normalizedObject = classification.normalizedObject();
		if ("object".equals(emptyObjectRepair) && normalizedObject != null) {
			int endIndex = self.index + 1;
			self.replaceJsonStr(self.slice(null, startIndex - 1) + normalizedObject + self.slice(endIndex, null));
			self.index = startIndex;
			self.context.set(ContextValues.OBJECT_KEY);
			Object repairedValue;
			try {
				repairedValue = self.parseObject();
			}
			finally {
				self.context.reset();
			}
			self.deferredContexts.add(ContextValues.OBJECT_KEY);
			return new RepairResult(true, repairedValue);
		}
		// "schema_set_object" 分支只在有 schema 修复器时才可能出现，删去
		if ("array".equals(emptyObjectRepair)) {
			self.index = startIndex;
			self.context.set(ContextValues.OBJECT_KEY);
			Object repairedArray;
			try {
				repairedArray = self.parseArray();
			}
			finally {
				self.context.reset();
			}
			self.deferredContexts.add(ContextValues.OBJECT_KEY);
			return new RepairResult(true, repairedArray);
		}
		return new RepairResult(false, null);
	}

	/** {@link #repairEmptyObjectResult} 的返回值：原版是 {@code tuple[bool, JSONReturnType]}。 */
	record RepairResult(boolean repaired, Object value) {
	}

	/**
	 * 对象解析的收尾：还在别的上下文里时（外层还没结束）只处理多余的 '}' 然后返回；
	 * 上下文栈已空时，若 '}' 后面是逗号和字符串定界符，把后面紧跟的对象的键值对并入当前对象
	 * （原版在这里记日志）。
	 * @param self 解析器（原版的 self）
	 * @param obj 解析出的对象
	 * @return 解析出的对象；最后一行原版调用 _finalize_object，没有 schema 时直接返回 obj
	 * @see parse_object.py:345-376 _complete_object_parse
	 */
	static Object completeObjectParse(JsonParser self, Map<String, Object> obj) {
		if (!self.context.empty) {
			// self.context.current not in [OBJECT_KEY, OBJECT_VALUE]（栈非空时 current 不为 null）
			if ("}".equals(self.getCharAt()) && self.context.current != ContextValues.OBJECT_KEY
					&& self.context.current != ContextValues.OBJECT_VALUE) {
				self.index++;
			}
			return obj;
		}

		self.skipWhitespaces();
		if (",".equals(self.getCharAt())) {
			self.index++;
			self.skipWhitespaces();
			// self.strict 恒为假，原版条件里的 not self.strict 删去
			if (ParserConstants.isStringDelimiter(self.getCharAt())) {
				Object additionalObj = self.parseObject();
				if (additionalObj instanceof Map<?, ?> additionalMap) {
					for (Map.Entry<?, ?> entry : additionalMap.entrySet()) {
						obj.put((String) entry.getKey(), entry.getValue());
					}
				}
			}
		}

		return obj;
	}

	/**
	 * 解析对象值；原版的 schema、path 参数只服务于 schema 路径，删去。
	 * @param self 解析器（原版的 self）
	 * @return 解析出的对象；花括号里的内容不像对象时会返回按数组解析的列表
	 * @see parse_object.py:379-485 parse_object
	 */
	static Object parse(JsonParser self) {
		// <object> ::= '{' [ <member> *(', ' <member>) ] '}' ; A sequence of 'members'
		Map<String, Object> obj = new LinkedHashMap<>();
		int startIndex = self.index;
		boolean parsingObjectValue = self.context.current == ContextValues.OBJECT_VALUE;

		// 循环条件 (self.get_char_at() or "}") != "}"：到末尾（null）时当作 "}"。
		// 循环体内会移动游标，且中间有 continue，所以每轮开始时重新取当前字符
		while (true) {
			String ch = self.getCharAt();
			if (ch == null || "}".equals(ch)) {
				break;
			}
			self.skipWhitespaces();

			if (":".equals(self.getCharAt())) {
				// 对象里键前面出现了 ':'：忽略（原版在这里记日志）
				self.index++;
			}

			KeyResult keyResult = parseObjectKey(self, obj);
			String key = keyResult.key();
			int rollbackIndex = keyResult.rollbackIndex();
			if (self.context.context.contains(ContextValues.ARRAY) && obj.containsKey(key)) {
				// strict 下重复键报错的分支删去
				if (!parsingObjectValue) {
					if (shouldSplitDuplicateObject(self, rollbackIndex)) {
						// 数组里的对象出现重复键：在这里关闭对象并把游标退回（原版在这里记日志）
						splitObjectOnDuplicateKey(self, rollbackIndex);
						break;
					}
					// 重复键前面是正常的逗号分隔：保留重复键覆盖的行为（原版在这里记日志）
				}
			}

			self.skipWhitespaces();
			// (self.get_char_at() or "}") == "}"：到末尾（null）时当作 "}"
			String afterKey = self.getCharAt();
			if (afterKey == null || "}".equals(afterKey)) {
				continue;
			}

			self.skipWhitespaces();
			// strict 下缺 ':' 报错的分支删去；缺 ':' 时原版只记日志，然后照常跳过一位
			self.index++;

			Object value = parseObjectValue(self);

			// strict 下空值报错的分支删去；没有 schema 时无条件写入
			obj.put(key, value);

			if (PyStr.in(self.getCharAt(), ",", "'", "\"")) {
				self.index++;
			}
			if ("]".equals(self.getCharAt()) && self.context.context.contains(ContextValues.ARRAY)) {
				// 数组里的对象遇到了 ']'：关闭对象并把游标退回一位（原版在这里记日志）
				self.index--;
				break;
			}
			self.skipWhitespaces();
		}

		self.index++;

		RepairResult repairResult = repairEmptyObjectResult(self, obj, startIndex);
		if (repairResult.repaired()) {
			return repairResult.value();
		}

		return completeObjectParse(self, obj);
	}

}
