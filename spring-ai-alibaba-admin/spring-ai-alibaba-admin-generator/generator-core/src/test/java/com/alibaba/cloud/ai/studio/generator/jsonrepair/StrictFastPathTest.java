package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigInteger;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * 快路径边界：{@code JsonRepair.parseStrict} 的接受范围必须与 Python 的 json.loads 一致，
 * 否则本该走修复路径的输入会被快路径吞掉（或反之）。
 *
 * <p>
 * 注意合法的 JSON null 解析出来也是 null，与"不是合法 JSON"在 parseStrict 这一层面无法区分；
 * loads 对 null 字面量的处理见 {@link JsonRepairTest}。
 */
class StrictFastPathTest {

	@Test
	void validJsonIsAccepted() {
		assertEquals(Map.of("key", "value"), JsonRepair.parseStrict("{\"key\": \"value\"}"));
		assertEquals(Integer.valueOf(30), JsonRepair.parseStrict("30"));
		assertEquals(Long.valueOf(2147483648L), JsonRepair.parseStrict("2147483648"));
		assertEquals(new BigInteger("123456789012345678901"), JsonRepair.parseStrict("123456789012345678901"));
		assertEquals(Double.valueOf(1.5), JsonRepair.parseStrict("1.5"));
		assertEquals(Double.NaN, (Double) JsonRepair.parseStrict("NaN"));
		assertEquals(Double.NEGATIVE_INFINITY, (Double) JsonRepair.parseStrict("-Infinity"));
		assertEquals("\ud800", JsonRepair.parseStrict("\"\\ud800\""));
		assertEquals(Map.of("a", "last"), JsonRepair.parseStrict("{\"a\": \"first\", \"a\": \"last\"}"));
	}

	@Test
	void whatPythonRejectsIsRejectedSoTheRepairParserRuns() {
		for (String bad : new String[] { "{\"a\":1} x", "", "  ", "01", "{\"a\":1,}", "\"a\nb\"", "{'a': 1}", "[1,2,]\n trailing", "{\"a\": 1}{", "+Infinity", "{\"a\": +Infinity}", "\"+Infinity\" x" })
			assertNull(JsonRepair.parseStrict(bad), bad);
	}

}
