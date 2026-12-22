package com.alibaba.cloud.ai.studio.generator.generator.response;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.alibaba.cloud.ai.studio.generator.generator.text.PyText;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 响应解析的行为锚点：期望值是原版 {@code parse_workflow_generator_response}（配真 json_repair 0.60.1）
 * 实跑得到的，一个字都不改；实现与期望值冲突时修实现。
 */
class ResponseParserTest {

	/** Jackson 2.17.3 的 readTree(String) 抛受检异常，统一在 json() 里包成 UncheckedIOException。 */
	private static final ObjectMapper JSON = new ObjectMapper();

	private static JsonNode parse(String text) {
		return JSON.valueToTree(ResponseParser.parse(text));
	}

	private static JsonNode json(String text) {
		try {
			return JSON.readTree(text);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	@Test void leadingPairedEnvelopeIsRemoved() {
		assertEquals(json("{\"a\": 1}"), parse("<think><!--dify-deepseek-reasoning-->{\"config\": {}}</think>\n{\"a\": 1}"));
		assertEquals(json("{\"nodes\": []}"), parse("<think>plan: {\"x\": 1}</think>\n\n```json\n{\"nodes\": []}\n```"));
		assertEquals(json("{\"k\": \"v\"}"), parse("<think>first</think><think>second</think>{\"k\": \"v\"}"));
		assertEquals(json("{\"k\": \"v\"}"), parse("  <THINK kind=\"x\">y</THINK>\n{\"k\": \"v\"}"));
	}
	@Test void unclosedEnvelopeMeansThereIsNoAnswer() {
		assertEquals(json("\"\""), parse("<think><!--dify-deepseek-reasoning-->{\"a\": 1}"));
		assertEquals(json("\"\""), parse("<think>unclosed {\"a\": 1}"));
		assertEquals(json("\"\""), parse("<think>\n\n</think>\n\n"));
		assertEquals(json("\"\""), parse("<think>a</think>   "));
	}
	@Test void tagsInsideTheAnswerArePreserved() {
		assertEquals(json("{\"title\": \"<think>Announcement label</think>\", \"n\": 1}"), parse("{\"title\": \"<think>Announcement label</think>\", \"n\": 1}"));
		assertEquals(json("{\"a\": 1}"), parse("<thinkish>{\"a\": 1}</thinkish>"));          // 不是 think 开标签，整段照常修复
		assertEquals(json("{\"a\": 1}"), parse("<think>a</think>{\"a\": 1}<think>b</think>"));
	}
	@Test void dirtyAnswersGoThroughJsonRepair() {
		assertEquals(json("{\"a\": [1, 2], \"b\": {\"c\": true}}"), parse("```json\n{\"a\": [1, 2], \"b\": {\"c\": true}}\n```"));
		assertEquals(json("{\"a\": 1}"), parse("Here you go:\n{\"a\": 1}\nHope it helps."));
		assertEquals(json("{\"a\": 1}"), parse("{'a': 1}"));
		assertEquals(json("[1, 2]"), parse("[1, 2]"));
		assertEquals(json("\"\""), parse("")); assertEquals(json("\"\""), parse("   ")); assertEquals(json("null"), parse("null"));
	}
	@Test void nonBreakingSpaceBeforeEnvelopeIsStrippedLikePython() {
		assertEquals(json("{\"a\": 1}"), parse(" <think>x</think> {\"a\": 1}"));
		assertEquals(json("{\"a\": 1}"), parse("<think> x</think> {\"a\": 1}"));
	}
	@Test void injectedLoaderSeesOnlyTheAnswer() {
		List<String> seen = new ArrayList<>();
		Object result = ResponseParser.parse("<think>r</think> {\"a\": 1}", t -> { seen.add(t); return Map.of("a", 1); });
		assertEquals(List.of("{\"a\": 1}"), seen); assertEquals(json("{\"a\": 1}"), JSON.valueToTree(result));
	}
	@Test void pyTextStripsPythonWhitespace() {
		assertEquals("x", PyText.strip("   x\t\n")); assertEquals("x ", PyText.lstrip(" x ")); assertEquals(" x", PyText.rstrip(" x "));
		assertEquals("", PyText.strip("   ")); assertEquals("", PyText.strip(""));
	}
}
