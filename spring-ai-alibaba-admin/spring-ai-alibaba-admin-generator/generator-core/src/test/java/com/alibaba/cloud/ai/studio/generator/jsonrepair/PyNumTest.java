package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigInteger;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * {@link PyNum}：Python 的 int() / float() 接受范围与装箱的测试。
 */
class PyNumTest {

	@Test
	void intAcceptsWhatPythonAccepts() {
		assertEquals(Integer.valueOf(5), PyNum.parseInt("+5"));
		// 下划线是数字分组符：Python 的 int("1_000") 是 1000（黄金语料 #249 的 82_461_110 → 82461110 同理）
		assertEquals(Integer.valueOf(1000), PyNum.parseInt("1_000"));
		assertEquals(Integer.valueOf(5), PyNum.parseInt(" 5 "));
		assertEquals(Integer.valueOf(-2147483648), PyNum.parseInt("-2147483648"));
		assertEquals(Long.valueOf(2147483648L), PyNum.parseInt("2147483648"));
		assertEquals(new BigInteger("123456789012345678901234567890"), PyNum.parseInt("123456789012345678901234567890"));
		for (String bad : new String[] { "", "+", "-", "1e3", "1.0", "0x10", "--1", "_1", "1__0" })
			assertThrows(NumberFormatException.class, () -> PyNum.parseInt(bad), bad);
	}

	@Test
	void floatAcceptsWhatPythonAccepts() {
		assertEquals(Double.valueOf(1.0e10), PyNum.parseFloat("1e10"));
		assertEquals(Double.valueOf(0.5), PyNum.parseFloat(".5"));
		assertEquals(Double.valueOf(5.0), PyNum.parseFloat("5."));
		assertEquals(Double.valueOf(-0.25), PyNum.parseFloat("-.25"));
		assertEquals(Double.valueOf(10000.0), PyNum.parseFloat("1_0e3")); // Python 的 float("1_0e3") 是 10e3 = 10000.0
		for (String bad : new String[] { "", ".", "e5", "1d", "0x1p3", "1.2.3", "+", "-", "1__0" })
			assertThrows(NumberFormatException.class, () -> PyNum.parseFloat(bad), bad);
	}

	// CPython 默认限制十进制字符串与整数互转最多 4300 位：超过时 int() 抛 ValueError，
	// 原版 parse_number 因此把数字原样作为字符串返回。实测（sys.get_int_max_str_digits() = 4300）：
	// 4300 位 → 整数，4301 位 → 字符串
	@Test
	void intsBeyondCpythonsDigitLimitStayStrings() {
		assertEquals(new BigInteger("1".repeat(4300)), PyNum.parseInt("1".repeat(4300)));
		assertThrows(NumberFormatException.class, () -> PyNum.parseInt("1".repeat(4301)));
		// 端到端：原版对 4301 位返回字符串
		assertEquals(List.of("1".repeat(4301)), JsonRepair.loads("[" + "1".repeat(4301) + "]", true));
	}

}
