/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), json_repair/parse_string.py
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import java.util.ArrayList;
import java.util.List;

/**
 * 字符串解析过程中的可变状态：定界符、累积的字符串内容、以及各类"修复中"的标记。
 * 由 {@link StringParser#prepareStringEntry(JsonParser)} 在快速路径未命中时创建，交给后面的扫描循环使用。
 *
 * @see parse_string.py:20-30 StringParseState
 */
final class StringParseState {

	/** 键或值缺少引号（{@code missing_quotes}）。 */
	boolean missingQuotes = false;

	/** 定界符被重复了一次，如 {@code ""a""}（{@code doubled_quotes}）。 */
	boolean doubledQuotes = false;

	/** 左定界符（{@code lstring_delimiter}）。 */
	String lstringDelimiter = "\"";

	/** 右定界符（{@code rstring_delimiter}）。末尾可能挂上低位的弯引号哨兵，见 {@link StringParser#pushLowSmartQuoteSpan}。 */
	String rstringDelimiter = "\"";

	/**
	 * 累积的字符串内容（{@code string_acc}）。原版是 str，这里用 {@link StringBuilder}，因为扫描循环会逐个字符追加。
	 * {@code string_acc[-1]} 这类"看最后一个字符"的操作按码点进行，见 {@link StringParser#lastChar(StringBuilder)}。
	 */
	StringBuilder stringAcc = new StringBuilder();

	/** 遇到过与左定界符不配对的右定界符（{@code unmatched_delimiter}）。 */
	boolean unmatchedDelimiter = false;

	/** 有一个尚未处理的行内容器（{@code pending_inline_container}）。 */
	boolean pendingInlineContainer = false;

	/** 行内容器的栈（{@code inline_container_stack}）。 */
	List<String> inlineContainerStack = new ArrayList<>();

}
