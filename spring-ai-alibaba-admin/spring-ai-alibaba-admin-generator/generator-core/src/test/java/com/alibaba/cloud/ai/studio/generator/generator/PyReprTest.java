package com.alibaba.cloud.ai.studio.generator.generator;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.alibaba.cloud.ai.studio.generator.generator.graph.PyRepr;
import com.alibaba.cloud.ai.studio.generator.jsonrepair.JsonRepair;

/**
 * {@link PyRepr}：Python {@code repr} 的等价物。期望值全部由控制者用真实 Python（本机 3.15.2、
 * unicodedata 17.0.0）实跑得到，一个字都不改；实现与期望值冲突时改实现。
 *
 * <p>
 * 输入一律按"码点 / 位模式"给：NBSP、零宽空格、U+2007 这类字符与普通空格肉眼无法分辨，
 * 浮点的十进制字面量也会带来"是否最近可表示"的疑问，所以字符串用例用 {@code int[]} 码点数组、
 * 浮点用例用 {@code long} 位模式（{@link Double#longBitsToDouble(long)}）构造。
 * 值的用例输入是 JSON 文本，走本模块的 {@link JsonRepair}（与原版同一条解析路径）。
 */
class PyReprTest {

	/** 用码点数组构造字符串（Python 的 str 是码点序列，代理对在 Java 里占两个 char）。 */
	private static String text(int[] codePoints) {
		return new String(codePoints, 0, codePoints.length);
	}

	private static Stream<Arguments> stringCases() {
		return Stream.of(
				Arguments.of(new int[] {0x61, 0x62, 0x63}, "'abc'"),
				Arguments.of(new int[] {0x69, 0x74, 0x27, 0x73}, "\"it's\""),
				Arguments.of(new int[] {0x73, 0x61, 0x79, 0x20, 0x22, 0x68, 0x69, 0x22}, "'say \"hi\"'"),
				Arguments.of(new int[] {0x69, 0x74, 0x27, 0x73, 0x20, 0x22, 0x78, 0x22}, "'it\\'s \"x\"'"),
				Arguments.of(new int[] {}, "''"),
				Arguments.of(new int[] {0x8282, 0x70B9}, "'节点'"),
				Arguments.of(new int[] {0x61, 0xA, 0x62}, "'a\\nb'"),
				Arguments.of(new int[] {0x61, 0x9, 0x62}, "'a\\tb'"),
				Arguments.of(new int[] {0x61, 0xD, 0x62}, "'a\\rb'"),
				Arguments.of(new int[] {0x61, 0x0, 0x62}, "'a\\x00b'"),
				Arguments.of(new int[] {0x61, 0x1B, 0x62}, "'a\\x1bb'"),
				Arguments.of(new int[] {0x7F}, "'\\x7f'"),
				Arguments.of(new int[] {0x80}, "'\\x80'"),
				Arguments.of(new int[] {0xA0}, "'\\xa0'"),
				Arguments.of(new int[] {0x2028}, "'\\u2028'"),
				Arguments.of(new int[] {0x200B}, "'\\u200b'"),
				Arguments.of(new int[] {0x61, 0x5C, 0x62}, "'a\\\\b'"),
				Arguments.of(new int[] {0x63, 0x61, 0x6E, 0x27, 0x74}, "\"can't\""),
				Arguments.of(new int[] {0x62, 0x6F, 0x74, 0x68, 0x27, 0x22}, "'both\\'\"'"),
				Arguments.of(new int[] {0xD800}, "'\\ud800'"),
				Arguments.of(new int[] {0x1F600}, "'😀'"),
				Arguments.of(new int[] {0x65, 0x6D, 0x6F, 0x6A, 0x69, 0x20, 0x1F600, 0x20, 0x78}, "'emoji 😀 x'"),
				Arguments.of(new int[] {0xA0, 0x78}, "'\\xa0x'"),
				Arguments.of(new int[] {0xFEFF}, "'\\ufeff'"),
				Arguments.of(new int[] {0xAD}, "'\\xad'"),
				Arguments.of(new int[] {0x61, 0x2000, 0x62}, "'a\\u2000b'")
		);
	}

	private static Stream<Arguments> valueCases() {
		return Stream.of(
				Arguments.of("""
					{\"id\": \"n1\", \"node_type\": \"LLM\"}""", "{'id': 'n1', 'node_type': 'LLM'}"),
				Arguments.of("""
					{}""", "{}"),
				Arguments.of("""
					[]""", "[]"),
				Arguments.of("""
					{\"a\": [1, \"x\", null, true, {\"b\": 2}]}""", "{'a': [1, 'x', None, True, {'b': 2}]}"),
				Arguments.of("""
					\"plain\"""", "'plain'"),
				Arguments.of("""
					7""", "7"),
				Arguments.of("""
					-3""", "-3"),
				Arguments.of("""
					1.5""", "1.5"),
				Arguments.of("""
					3.0""", "3.0"),
				Arguments.of("""
					0.1""", "0.1"),
				Arguments.of("""
					123456789012345678901234567890""", "123456789012345678901234567890"),
				Arguments.of("""
					{\"id\": \"it's\"}""", "{'id': \"it's\"}"),
				Arguments.of("""
					{\"id\": \"say \\\"hi\\\"\"}""", "{'id': 'say \"hi\"'}"),
				Arguments.of("""
					[null, false]""", "[None, False]"),
				Arguments.of("""
					[true, [1, [2, []]]]""", "[True, [1, [2, []]]]"),
				Arguments.of("""
					{\"k\": {\"nested\": {\"deep\": [{\"x\": \"y\"}]}}}""", "{'k': {'nested': {'deep': [{'x': 'y'}]}}}"),
				Arguments.of("""
					\"\\u00e9\\u6807\"""", "'é标'"),
				Arguments.of("""
					[[[[1]]]]""", "[[[[1]]]]"),
				Arguments.of("""
					{\"\": \"\"}""", "{'': ''}")
		);
	}

	private static Stream<Arguments> floatCases() {
		return Stream.of(
				Arguments.of(4609434218613702656L, "1.5"),
				Arguments.of(4613937818241073152L, "3.0"),
				Arguments.of(4591870180066957722L, "0.1"),
				Arguments.of(4846369599423283200L, "1e+16"),
				Arguments.of(4846369599423283199L, "9999999999999998.0"),
				Arguments.of(4547007122018943789L, "0.0001"),
				Arguments.of(4532020583610935537L, "1e-05"),
				Arguments.of(5055640609639927018L, "1e+30"),
				Arguments.of(4862596447618666293L, "1.2345678901234568e+17"),
				Arguments.of(-9223372036854775808L, "-0.0"),
				Arguments.of(0L, "0.0"),
				Arguments.of(4638387860618067575L, "123.456"),
				Arguments.of(-4655461006805429125L, "-0.0025"),
				Arguments.of(4841369599423283201L, "4503599627370497.0"),
				Arguments.of(-1515327806380168237L, "-1.964378104491617e+207"),
				Arguments.of(1679032240149897645L, "1.947853284796032e-196"),
				Arguments.of(3965990417009928367L, "1.4589425303481773e-43"),
				Arguments.of(-8854973074710722858L, "-4.844603968656783e-284"),
				Arguments.of(2805716229160501689L, "3.8612677506825853e-121"),
				Arguments.of(7087997454906648531L, "6.824070690850823e+165"),
				Arguments.of(-2854603086063367651L, "-5.803937135462459e+117"),
				Arguments.of(3040321757281321350L, "1.895869363825478e-105"),
				Arguments.of(-3304777002651087979L, "-4.742856648954634e+87"),
				Arguments.of(-7276213768185687381L, "-1.6731256865068372e-178"),
				Arguments.of(3007861833748400488L, "1.2804486033369303e-107"),
				Arguments.of(8857490871021217776L, "1.3071332782623336e+284"),
				Arguments.of(-5564187284106084631L, "-4.5646569773925676e-64"),
				Arguments.of(-2940602457486317107L, "-1.0149567065277588e+112"),
				Arguments.of(7917816315390928135L, "2.003279809598579e+221"),
				Arguments.of(1827545108000334862L, "1.651572007247674e-186"),
				Arguments.of(-7103449205889694857L, "-5.8249312479415304e-167"),
				Arguments.of(-1231589018200314782L, "-1.8149781548976165e+226"),
				Arguments.of(-4922659405547019108L, "-3.3034913692470367e-21"),
				Arguments.of(-3337227685422168263L, "-3.087440225434428e+85"),
				Arguments.of(-6341364786322016842L, "-4.908788973793872e-116"),
				Arguments.of(-6495570232987094531L, "-2.5020247161074883e-126"),
				Arguments.of(8784047545767388249L, "1.6454469048760802e+279"),
				Arguments.of(-2374404719635740323L, "-7.267917744436765e+149"),
				Arguments.of(-2018833774954828638L, "-4.27597666876612e+173"),
				Arguments.of(-2767440344491006465L, "-3.9790335183187744e+123"),
				Arguments.of(4941981797625091669L, "2.531936080558787e+22"),
				Arguments.of(-864797683401275054L, "-5.660021277588132e+250"),
				Arguments.of(-2000044396399429525L, "-7.5225330643758485e+174"),
				Arguments.of(1358404586019697267L, "7.371791918312934e-218"),
				Arguments.of(551549339104374570L, "8.686886596526268e-272"),
				Arguments.of(-4273678188655806138L, "-7.954845405139802e+22"),
				Arguments.of(656450339205197993L, "8.739495182626824e-265"),
				Arguments.of(-506326633550384618L, "-5.445752516021307e+274"),
				Arguments.of(2022961265372208945L, "1.9207261883536794e-173"),
				Arguments.of(2209823812248915160L, "5.9728384990135734e-161"),
				Arguments.of(1485016363423692335L, "2.1168994945346008e-209"),
				Arguments.of(-332949448686335478L, "-2.037324905366505e+286"),
				Arguments.of(8681866015525022977L, "2.3823252430031163e+272"),
				Arguments.of(-705638755261746155L, "-2.5913741357791295e+261")
		);
	}

	@ParameterizedTest
	@MethodSource("stringCases")
	void reprOfStringsMatchesPython(int[] codePoints, String expected) {
		assertEquals(expected, PyRepr.repr(text(codePoints)));
	}

	@ParameterizedTest
	@MethodSource("valueCases")
	void reprOfValuesMatchesPython(String json, String expected) {
		assertEquals(expected, PyRepr.repr(JsonRepair.loads(json)));
	}

	@ParameterizedTest
	@MethodSource("floatCases")
	void reprOfFloatsMatchesPython(long bitPattern, String expected) {
		assertEquals(expected, PyRepr.reprFloat(Double.longBitsToDouble(bitPattern)));
	}

	/** Python 的浮点特殊值：{@code nan} / {@code inf} / {@code -inf} 小写，{@code -0.0} 带符号。 */
	@Test
	void reprOfSpecialFloatsMatchesPython() {
		assertEquals("nan", PyRepr.repr(Double.NaN));
		assertEquals("inf", PyRepr.repr(Double.POSITIVE_INFINITY));
		assertEquals("-inf", PyRepr.repr(Double.NEGATIVE_INFINITY));
		assertEquals("-0.0", PyRepr.repr(-0.0d));
		assertEquals("5e-324", PyRepr.repr(Double.MIN_VALUE));
		assertEquals("1.7976931348623157e+308", PyRepr.repr(Double.MAX_VALUE));
	}

	/** 列表的 {@code repr}：元素各自按 {@code repr} 渲染，{@code ", "} 分隔，空表是 {@code []}。 */
	@Test
	void listsLookLikePythonLists() {
		assertEquals("['true', 'false']", PyRepr.reprList(List.of("true", "false")));
		assertEquals("[]", PyRepr.reprList(List.of()));
	}
}
