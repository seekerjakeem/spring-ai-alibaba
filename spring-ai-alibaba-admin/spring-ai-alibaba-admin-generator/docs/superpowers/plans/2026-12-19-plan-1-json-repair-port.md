# 实施计划 1：json-repair 0.60.1 移植（`JsonRepair`）

> **构建约定（2026-12-21 迁入 fork 后）**：本模块是 spring-ai-alibaba-admin 的子模块。文中所有 `mvn` 命令都在 fork 的 `spring-ai-alibaba-admin/` 目录下执行，并带 `-pl :spring-ai-alibaba-admin-generator-core`；源码路径 `generator-core/src/…` 相对该目录下的 `spring-ai-alibaba-admin-generator/`。本文件与设计稿位于 `spring-ai-alibaba-admin-generator/docs/superpowers/`。

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 用 Java 逐函数复刻 `json-repair 0.60.1` 的 `loads()`（无 schema、非 strict、非 stream_stable、不开日志的路径），对 2023 条黄金语料逐条复现原版输出。

**Architecture:** 一个 Java 类对应一个 Python 模块，一个 Java 方法对应一个 Python 函数（驼峰命名），通过 `JsonParser` 的包内可见字段共享游标状态；结果值用 Jackson 的 `Map` / `List` / 标量表示。正确性由"黄金语料回放"证明：原版库对每条输入的输出已记录在 `golden.json`。

**Tech Stack:** Java 17、Jackson 2.18.2、JUnit 5.11.4。

**Spec:** `docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md` §8（`JsonRepair.loads`）。

## Global Constraints

- 源码基线是 `docs/reference/json-repair-0.60.1/json_repair/`（与 Dify 锁定的 wheel 逐字节一致，已核对）。**不得参照其它版本的实现**，不得"顺手优化"原版行为——哪怕某条启发式看起来不合理。
- 只移植 `loads()` 走到的路径。**删去**：全部 schema 参数与分支（`schema`、`schema_repairer`、`path`、`*_schema`）、`strict` 为真时的分支、`stream_stable` 相关逻辑、`self.log(...)` 调用、`parse_with_schema`、`_resolve_schema_for_parse`、`_finalize_parsed_value`、`parse_object` 的 schema 配置解析、`_resolve_array_item_schema`、`_finalize_object`、`_resolve_object_property_schema`。**保留**其余控制流，语句顺序不变。
- Python → Java 对应约定（每个任务都遵守）：
  - `dict` → `LinkedHashMap<String,Object>`；`list` → `ArrayList<Object>`；`str` → `String`；`None` → `null`；`bool` → `Boolean`；`float` → `Double`；`int` → 能放进 int 用 `Integer`，否则能放进 long 用 `Long`，否则 `BigInteger`（与 Jackson 一致）。
  - **字符模型：按码点，不按 UTF-16 单元**（2026-12-21 修订）。Python 的 `str` 是码点序列，Java 的 `String` 是 UTF-16 单元序列；emoji、扩展区汉字（如 U+20000）、数学字母数字（如 U+1D400）这类非 BMP 字符在原版里是**一个**字符，在 Java 里占两个单元——`"𝐀".isalpha()` 为真、`"𝟏".isdigit()` 为真、`"😀"` 既非字母也非数字。所以：游标 `index` 是码点下标；`getCharAt(int offset)` 返回相对游标第 `offset` 个码点的 `String`（1 或 2 个 `char`，越界返回 `null`）；`scrollWhitespaces` / `skipToCharacter` 的返回值是码点偏移量；推进一个字符就是 `index++`，回滚按吃进的字符数减。追加字符用 `StringBuilder`。
  - Python 字符串方法语义一律走 `PyStr`：`isSpace`、`isDigit`、`isAlpha`、`isAlNum`（都按码点判断，传入 1 或 2 个 `char` 的字符串都行）、`slice`（Python 切片的负下标与钳制语义，**下标按码点计**）、`lower`、`upper`。
  - 解析过程中产生的字符串（如 `string_acc`、`attempted_object`、`body`）同样是 Python `str`：原版对它们按下标取字符、求长度、切片时也按码点计。按下标扫描这类字符串时用 `codePoints()` 按码点迭代；`s[-1]` / `s[:-1]` 只许用在"末尾字符确定是 ASCII"的分支里（如末尾的反斜杠、逗号、定界符），否则必须按码点取末尾——按 UTF-16 去尾会把非 BMP 字符切掉半个。
  - Python 真值判断一律走 `PyObj.truthy(Object)`：`null` 假；`Boolean` 取值；数值非零为真（`NaN` 为真）；`String`/`Map`/`List` 非空为真；其它对象为真。
  - `int()` / `float()` 语义走 `PyNum.parseInt(String)` / `PyNum.parseFloat(String)`，无法解析时抛 `NumberFormatException`（对应 Python 的 `ValueError`）。
  - `with self.context.enter(X):` → 先 `context.set(X)`，在 `finally` 里 `context.reset()`。
  - 输入文本 `self.json_str` 只能经 `JsonParser` 的这些成员访问（全部按码点计，2026-12-21 修订）：`int length()`（`len(self.json_str)`）、`String charAt(int i)`（`self.json_str[i]`，绝对下标）、`String getCharAt(int offset)`、`String slice(Integer start, Integer end)`（`self.json_str[start:end]`）、`int find(String target, int from)`（`self.json_str.find(target, from)`，找不到返回 `-1`）、`void replaceJsonStr(String s)`（`self.json_str = …`——`_split_object_on_duplicate_key`、`_repair_empty_object_result` 改写输入时必须走它，它会重建码点表；`jsonStr` 字段是私有的）。禁止在别处读取输入文本，禁止用 `String.length()` / `charAt` / `substring` / `indexOf` 计算与游标有关的下标。Python 的负下标回绕（`self.json_str[-1]`）原版从不依赖，移植一律按越界处理（`null`）。
- 每个移植的类和方法都要有 Javadoc 注明来源：`@see <python 文件名>:<起止行> <python 函数名>`。
- `jsonrepair` 包内每个源文件头部保留 json-repair 的 MIT 版权声明，声明文字逐字取自 `docs/reference/json-repair-0.60.1/json_repair-0.60.1.dist-info/licenses/LICENSE` 的版权行；另把该 LICENSE 的**全文**原样放在仓库根的 `generator-core/LICENSES/json-repair-0.60.1.txt`（MIT 要求随附许可全文）。
- 空字符安全：`getCharAt()` 越界返回 `null`，所以 `PyStr.isSpace` / `isDigit` / `isAlpha` / `isAlNum` 对 `null` 一律返回 `false`（Python 对"没有字符"的等价物是 `""`，各 `is…()` 为假）；判断字符是否属于 `STRING_DELIMITERS` 等集合时先判 `null`（Python 的 `None in [...]` 为假）。
- 不引入新的第三方依赖；不改 `com.alibaba.cloud.ai.studio.generator` 下的其它包。
- 构建与测试一律离线：`mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest=<类名> -Dsurefire.failIfNoSpecifiedTests=false`。
- 提交信息用 conventional commits，作用域 `jsonrepair`，结尾带 `Co-Authored-By: Claude Code <noreply@anthropic.com>`。
- 测试里的期望值都是用原版 0.60.1 实际跑出来的（`loads(input, skip_json_loads=True)` 对应 `JsonRepair.loads(input, true)`）。**实现与期望值不符时，先用原版复核期望值；确属期望值写错的，在报告里给出证据并按原版结果修期望值，不得凭猜测改任何一方。**

## 黄金语料回放（各任务共用的验收手段）

- 语料：`generator-core/src/test/resources/jsonrepair/golden.json`，2023 条记录（末尾 45 条是含非 BMP 字符的用例，`i` ≥ 1978，见生成脚本的 `ASTRAL` 列表；它们钉住码点模型——数字后接非 BMP 字母、裸值、裸键、非 BMP 字符之后的前瞻。新增用例一律追加在末尾，已有的 `i` 不变）：`{i, input, output | error | output_error, shape}`。`output` 是原版 `loads()` 结果经 `json.dumps(ensure_ascii=True, allow_nan=True)` 的文本；`shape` 是类型签名（`int` / `float` / `str` / `bool` / `null` / `dict{…}` / `list[…]`）。生成脚本 `generator-core/tools/gen_json_repair_golden.py`。
- 回放测试 `JsonRepairGoldenTest`（任务 1 建立，后续任务只换过滤条件）：系统属性 `golden.filter`（正则，**整体匹配** `input`，即 `Matcher.matches()` 语义）选择用例；未指定时**不过滤**（`GoldenCases.load(null)`）——不能写成默认 `".*"`：Java 的 `.` 不匹配换行，`".*"` 在整体匹配下会悄悄漏掉 163 条含换行的用例（`GoldenCasesTest` 钉住这一点）。
- **移植完成前，不带过滤式的默认构建必须保持绿色**：`GoldenCases.PORT_COMPLETE` 是一个 `public static final boolean`（任务 1 置 `false`，任务 5 置 `true`）。未指定 `golden.filter` 且该常量为 `false` 时，`JsonRepairGoldenTest` 用 `Assumptions.assumeTrue(GoldenCases.PORT_COMPLETE, "json-repair port not complete yet; pass -Dgolden.filter=<regex> to replay a subset")` 跳过；指定了过滤式时照常回放。断言：`JsonRepair.loads(input)` 序列化后的 JSON 树与 `output` 的 JSON 树相等（数值按值比较，`NaN` 与 `NaN` 视为相等）；`error` 非空的记录必须抛 `JsonRepairException`。
- 各任务必须通过的用例数（2026-12-21 改为按编号选择，见下）：任务 1 → 330；任务 2 → 26；任务 3 → 61；任务 4 → 122；任务 5 → 2023。
- **子集按编号选择，不按输入的字符形状用正则圈定**（2026-12-21 修订）。一个任务的黄金子集 = 原版对它们只走到该任务为止已移植的解析器的那些用例。这个集合是在原版上逐条插桩统计出来的：在每个解析器的入口（`parse_string`、`parse_array`、`parse_object`、`parse_number`、`parse_comment`、`parse_parenthesized`）记录调用，注意 `parse_number` 会转交给 `parse_string`。统计脚本的做法记在台账里；结果如下，回放时用 `-Dgolden.ids=<逗号分隔的编号>`：
  - 任务 3（数组、数字、括号、注释）：61 条，编号：58,86,94,141,142,158,160,166,167,171,172,173,195,201,237,256,261,412,416,417,419,420,421,422,432,435,437,439,455,576,582,585,586,587,801,827,884,897,966,1016,1018,1020,1021,1035,1036,1069,1075,1077,1078,1094,1428,1429,1430,1431,1432,1433,1980,1981,1989,1990,2010
  - 任务 4（再加字符串）：122 条，编号：58,86,94,141,142,143,144,145,148,156,158,160,164,166,167,169,171,172,173,174,175,176,181,192,195,201,202,207,215,223,237,247,256,261,267,412,415,416,417,418,419,420,421,422,423,425,429,432,433,434,435,436,437,438,439,455,576,577,578,580,581,582,583,585,586,587,797,800,801,807,825,827,828,829,884,889,890,891,892,893,897,966,986,988,1016,1018,1020,1021,1034,1035,1036,1061,1069,1075,1077,1078,1094,1428,1429,1430,1431,1432,1433,1978,1979,1980,1981,1984,1985,1986,1987,1988,1989,1990,1994,1995,2000,2008,2009,2010,2013,2021
  - 任务 5：全部 2023 条。
  - 任务 1、2 的子集仍用正则过滤式（`golden.filter`），它们早已通过，不变。
  - 教训：原先用"输入里有没有某类字符"的正则来圈定子集。任务 3 的旧过滤式圈出 40 条，其中一条需要字符串解析（`[1, 2, '...', 3]`），又漏掉了 21 条不需要字符串解析的；任务 4 的旧过滤式圈出 628 条，其中大量需要对象解析。字符形状相同的输入可能走到不同的解析器。
- **差分模糊测试**（任务 3 建立，此后每个任务收尾前都跑）：`generator-core/tools/fuzz_json_repair.py` 随机生成输入，原版与移植各跑一遍逐条比较；任务 3、4、5 各 20 万条，任务 6 收尾 50 万条，不一致必须为 0（或逐条说明为原版不可移植的行为并经控制者裁决）。字符池必须含非 BMP 字符——黄金语料原先的盲区正是这一类。

## Review Focus

1. Jackson 的严格解析与 Python `json.loads` 的接受范围不一致，会让本该走修复路径的输入走了快路径（或反之）：钉在任务 1 的 `StrictFastPathTest`（`{"a":1} x`、空白、`NaN`、`"\ud800"`、`01`、尾随逗号、原始换行、单引号，以及 Jackson 多接受的 `+Infinity`）。
2. Python 的 `str.isspace()` 比 Java 的 `Character.isWhitespace` 宽（含不换行空格 U+00A0、U+2007、U+202F）：钉在任务 1 的 `PyStrTest`。
3. Python `int()` 接受 `+5`、`1_000`，`float()` 接受 `5.`、`.5`、`1e3`；`Double.parseDouble` 还接受 `1d`、`0x1p3` 之类 Python 拒绝的写法：钉在任务 1 的 `PyNumTest`。
4. 修复路径里数值的 Java 类型必须与快路径一致（`Integer`/`Long`/`BigInteger`/`Double`），否则黄金比对时 `1` 与 `1L` 不相等：钉在任务 3 的 `ArrayParserTest.boxingMatchesTheFastPath`。
5. 非 BMP 字符是一个码点，不是一个 UTF-16 单元：`PyStr.isAlpha("𝐀")` 为真、`PyStr.isDigit("𝟏")` 为真、emoji 既非字母也非数字；`[123𝐀]` → `["123𝐀"]`、`[𝐀]` → `["𝐀"]`、`[123😀]` → `[123]`、`{𝐀: 1}` → `{"𝐀": 1}`；`getCharAt` / `slice` / `length` / `find` / `skipToCharacter` 的下标都是码点下标。钉在 `JsonParserHelpersTest`（任务 2 修复轮）、`PyStrTest.sliceCountsCodePoints`、`NumberParserTest.astralCharacterAfterDigitsFollowsTheCodePointModel`、语料末尾的 45 条非 BMP 用例，以及任务 4 的 `StringParserTest.nonBmpCharactersSurvive`（字符串正文按码点追加）。

---

### Task 1: 骨架、Python 语义工具与黄金语料回放框架

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/{JsonRepair,JsonRepairException,JsonParser,PyStr,PyNum,PyObj,ParserConstants,ContextValues,JsonContext,ObjectComparer}.java`
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/{JsonRepairTest,StrictFastPathTest,PyStrTest,PyNumTest,PyObjTest,JsonContextTest,ObjectComparerTest,JsonParserHelpersTest,GoldenCases,JsonRepairGoldenTest}.java`

**Interfaces:**
- Produces:
  - `public final class JsonRepair`：`public static Object loads(String json)`；`public static Object loads(String json, boolean skipJsonLoads)`；`static Object parseStrict(String json)`（包内可见；输入是合法 JSON 时返回解析值，否则返回 `null`——供测试钉住快路径边界）。失败一律抛 `JsonRepairException`（未受检）。
  - `final class JsonParser`：包内可见字段 `int index; final JsonContext context = new JsonContext(); final List<ContextValues> deferredContexts = new ArrayList<>();`（输入文本 `jsonStr` 与它的码点表是私有字段，按码点访问，2026-12-21 修订，见 Global Constraints）；方法 `Object parse()`, `Object parseJson()`, `int length()`, `String charAt(int i)`, `String getCharAt(int offset)`, `String slice(Integer start, Integer end)`, `int find(String target, int from)`, `void replaceJsonStr(String s)`, `void skipWhitespaces()`, `int scrollWhitespaces(int idx)`, `int skipToCharacter(String character, int idx)`（`character` 可含多个目标字符）, `Object parseString()`, `List<Object> parseArray()`, `List<Object> parseArray(char closingDelimiter)`, `Object parseObject()`, `Object parseParenthesized()`, `boolean parenthesizedIsExplicitTuple()`, `boolean topLevelParenthesizedCanStartValue()`, `Object parseNumber()`, `Object parseComment()`。本任务里 `parseString` / `parseArray` / `parseObject` / `parseNumber` / `parseComment` / `parseParenthesized` 各自 `throw new UnsupportedOperationException("not ported yet")`，由后续任务替换；两个 `parenthesized…` 判定方法本任务返回 `false`。
  - `PyStr`：`static boolean isSpace(String ch)`, `isDigit`, `isAlpha`, `isAlNum`, `static String slice(String s, Integer start, Integer end)`, `static String lower(String s)`, `static String upper(String s)`, `static String removeSuffix(String s, String suffix)`, `static boolean startsWith(String s, String prefix)`, `static boolean in(String ch, String... options)`。
  - `PyNum`：`static Object parseInt(String s)`, `static Object parseFloat(String s)`，无法解析时抛 `NumberFormatException`。
  - `PyObj`：`static boolean truthy(Object v)`, `static String pyType(Object v)`（`bool`/`int`/`float`/`str`/`dict`/`list`/`none`）。
  - `ParserConstants`：`static final List<String> STRING_DELIMITERS = List.of("\"", "'", "\u201c", "\u201d")`, `static final String NUMBER_CHARS = "0123456789-.eE/,_"; static final Object MISSING_VALUE = new Object();`
  - `enum ContextValues { OBJECT_KEY, OBJECT_VALUE, ARRAY }`
  - `final class JsonContext`：字段 `List<ContextValues> context`, `ContextValues current`, `boolean empty`；方法 `void set(ContextValues)`, `void reset()`, `void clear()`。
  - `ObjectComparer`：`static boolean isSameObject(Object a, Object b)`, `static boolean isStrictlyEmpty(Object v)`。
  - `GoldenCases`：`record GoldenCase(int i, String input, String error, String output, String outputError, String shape)`；`static List<GoldenCase> load(String filterRegex)`（读类路径 `/jsonrepair/golden.json`，按 `i` 升序，丢弃 `outputError` 非空的记录——当前语料里没有）。
- Consumes: 无。

- [ ] **Step 1: 写失败的测试**

`PyStrTest`：
```java
@Test void spaceMatchesPythonIsspace() {
    for (String ch : new String[]{" ", "\t", "\n", "\r", "\u000b", "\u000c", "\u001c", "\u001f", "\u0085", "\u00a0", "\u1680", "\u2000", "\u2007", "\u2028", "\u2029", "\u202f", "\u205f", "\u3000"})
        assertTrue(PyStr.isSpace(ch), "U+" + Integer.toHexString(ch.charAt(0)));
    for (String ch : new String[]{"\u200b", "\ufeff", "a", "0"})
        assertFalse(PyStr.isSpace(ch), "U+" + Integer.toHexString(ch.charAt(0)));
}
@Test void sliceMatchesPythonSemantics() {
    assertEquals("bc", PyStr.slice("abcd", 1, 3));
    assertEquals("c", PyStr.slice("abcd", -2, -1));
    assertEquals("cd", PyStr.slice("abcd", 2, 9));
    assertEquals("", PyStr.slice("abcd", 3, 1));
    assertEquals("d", PyStr.slice("abcd", -1, null));
    assertEquals("ab", PyStr.slice("abcd", null, 2));
    assertEquals("", PyStr.slice("", -5, 5));
}
```
`PyNumTest`：
```java
@Test void intAcceptsWhatPythonAccepts() {
    assertEquals(Integer.valueOf(5), PyNum.parseInt("+5"));
    assertEquals(Integer.valueOf(1000), PyNum.parseInt("1_000"));        // 1_000 就是一千
    assertEquals(Integer.valueOf(5), PyNum.parseInt(" 5 "));
    assertEquals(Integer.valueOf(-2147483648), PyNum.parseInt("-2147483648"));
    assertEquals(Long.valueOf(2147483648L), PyNum.parseInt("2147483648"));
    assertEquals(new java.math.BigInteger("123456789012345678901234567890"), PyNum.parseInt("123456789012345678901234567890"));
    for (String bad : new String[]{"", "+", "-", "1e3", "1.0", "0x10", "--1", "_1", "1__0"})
        assertThrows(NumberFormatException.class, () -> PyNum.parseInt(bad), bad);
}
@Test void floatAcceptsWhatPythonAccepts() {
    assertEquals(Double.valueOf(1.0e10), PyNum.parseFloat("1e10"));
    assertEquals(Double.valueOf(0.5), PyNum.parseFloat(".5"));
    assertEquals(Double.valueOf(5.0), PyNum.parseFloat("5."));
    assertEquals(Double.valueOf(-0.25), PyNum.parseFloat("-.25"));
    assertEquals(Double.valueOf(10000.0), PyNum.parseFloat("1_0e3"));   // 1_0e3 = 10e3
    for (String bad : new String[]{"", ".", "e5", "1d", "0x1p3", "1.2.3", "+", "-", "1__0"})
        assertThrows(NumberFormatException.class, () -> PyNum.parseFloat(bad), bad);
}
```
`PyObjTest`：
```java
@Test void truthinessMatchesPython() {
    assertFalse(PyObj.truthy(null)); assertFalse(PyObj.truthy(Boolean.FALSE)); assertFalse(PyObj.truthy(Integer.valueOf(0)));
    assertFalse(PyObj.truthy("")); assertFalse(PyObj.truthy(new LinkedHashMap<>())); assertFalse(PyObj.truthy(new ArrayList<>()));
    assertTrue(PyObj.truthy(Boolean.TRUE)); assertTrue(PyObj.truthy(Integer.valueOf(1))); assertTrue(PyObj.truthy(Double.NaN));
    assertTrue(PyObj.truthy("0")); assertTrue(PyObj.truthy(Map.of("a", 1))); assertTrue(PyObj.truthy(List.of(0)));
}
@Test void pyTypeMirrorsPythonTypes() {
    assertEquals("none", PyObj.pyType(null)); assertEquals("bool", PyObj.pyType(Boolean.TRUE)); assertEquals("int", PyObj.pyType(1L));
    assertEquals("int", PyObj.pyType(new java.math.BigInteger("1"))); assertEquals("float", PyObj.pyType(Double.valueOf(1)));
    assertEquals("str", PyObj.pyType("")); assertEquals("dict", PyObj.pyType(Map.of())); assertEquals("list", PyObj.pyType(List.of()));
}
```
`ObjectComparerTest`：
```java
@Test void sameObjectMeansSameTypeShapeNotSameValues() {
    assertTrue(ObjectComparer.isSameObject(Map.of("a", 1), Map.of("a", 2)));
    assertFalse(ObjectComparer.isSameObject(Map.of("a", 1), Map.of("b", 1)));
    assertFalse(ObjectComparer.isSameObject(Map.of("a", 1), Map.of("a", 1, "b", 2)));
    assertFalse(ObjectComparer.isSameObject(List.of(1), List.of(1, 2)));
    assertFalse(ObjectComparer.isSameObject(List.of(1), List.of("1")));
    assertTrue(ObjectComparer.isSameObject(1, 2));
    assertFalse(ObjectComparer.isSameObject(1, 1.0));
    assertFalse(ObjectComparer.isSameObject(Boolean.TRUE, 1));
    assertTrue(ObjectComparer.isSameObject(null, null));
    assertFalse(ObjectComparer.isSameObject(null, ""));
}
@Test void strictlyEmptyCoversStringListDictOnly() {
    assertTrue(ObjectComparer.isStrictlyEmpty("")); assertTrue(ObjectComparer.isStrictlyEmpty(new ArrayList<>())); assertTrue(ObjectComparer.isStrictlyEmpty(new LinkedHashMap<>()));
    assertFalse(ObjectComparer.isStrictlyEmpty(null)); assertFalse(ObjectComparer.isStrictlyEmpty(Integer.valueOf(0))); assertFalse(ObjectComparer.isStrictlyEmpty(Boolean.FALSE));
}
```
`JsonContextTest`：
```java
@Test void setResetClearMatchPython() {
    JsonContext c = new JsonContext();
    assertTrue(c.empty); assertNull(c.current);
    c.set(ContextValues.ARRAY); c.set(ContextValues.OBJECT_VALUE);
    assertEquals(List.of(ContextValues.ARRAY, ContextValues.OBJECT_VALUE), c.context);
    assertEquals(ContextValues.OBJECT_VALUE, c.current); assertFalse(c.empty);
    c.reset(); assertEquals(List.of(ContextValues.ARRAY), c.context); assertEquals(ContextValues.ARRAY, c.current);
    c.reset(); assertTrue(c.empty); assertNull(c.current);
    c.set(ContextValues.OBJECT_KEY); c.clear(); assertTrue(c.empty); assertNull(c.current); assertTrue(c.context.isEmpty());
}
```
`JsonParserHelpersTest`：
```java
@Test void charHelpersMatchPython() {
    JsonParser p = new JsonParser("a b{\nc");              // a(0) 空格(1) b(2) {(3) 换行(4) c(5)
    assertEquals("a", p.getCharAt(0)); assertNull(p.getCharAt(-1)); assertEquals("c", p.getCharAt(5));
    assertEquals(2, p.scrollWhitespaces(1)); assertEquals(0, p.index);   // 偏移 1 处是空格，跳到偏移 2；scroll 不移动 index
    p.index = 3; p.skipWhitespaces(); assertEquals(3, p.index);
    p.index = 1; p.skipWhitespaces(); assertEquals(2, p.index);
    assertEquals(3, p.skipToCharacter("c", 0));                           // b → c 的距离
    assertEquals(4, p.skipToCharacter("z", 0));                           // 找不到 → 到末尾的距离
    JsonParser q = new JsonParser("a\\\"b\"c");                            // a \ " b " c
    assertEquals(4, q.skipToCharacter("\"", 0));                          // 被转义的引号不算
    assertEquals(3, q.skipToCharacter("b", 0));
    JsonParser r = new JsonParser("a\"bc");
    assertEquals(1, r.skipToCharacter("'\"", 0));                         // 多个目标字符
}
```
`StrictFastPathTest`：
```java
@Test void validJsonIsAccepted() {
    assertEquals(Map.of("key", "value"), JsonRepair.parseStrict("{\"key\": \"value\"}"));
    assertEquals(Integer.valueOf(30), JsonRepair.parseStrict("30"));
    assertEquals(Long.valueOf(2147483648L), JsonRepair.parseStrict("2147483648"));
    assertEquals(new java.math.BigInteger("123456789012345678901"), JsonRepair.parseStrict("123456789012345678901"));
    assertEquals(Double.valueOf(1.5), JsonRepair.parseStrict("1.5"));
    assertEquals(Double.NaN, (Double) JsonRepair.parseStrict("NaN"));
    assertEquals(Double.NEGATIVE_INFINITY, (Double) JsonRepair.parseStrict("-Infinity"));
    assertEquals("\ud800", JsonRepair.parseStrict("\"\\ud800\""));
    assertEquals(Map.of("a", "last"), JsonRepair.parseStrict("{\"a\": \"first\", \"a\": \"last\"}"));
}
@Test void whatPythonRejectsIsRejectedSoTheRepairParserRuns() {
    for (String bad : new String[]{"{\"a\":1} x", "", "  ", "01", "{\"a\":1,}", "\"a\nb\"", "{'a': 1}", "[1,2,]\n trailing", "{\"a\": 1}{", "+Infinity", "{\"a\": +Infinity}", "\"+Infinity\" x"})
        assertNull(JsonRepair.parseStrict(bad), bad);
}
```
`JsonRepairTest`：
```java
@Test void repairPathReturnsEmptyStringForInputWithoutStructure() {
    for (String s : new String[]{"", "   \n\t ", "just words", "True", "f8"})
        assertEquals("", JsonRepair.loads(s), s);
}
@Test void validJsonNullStaysNull() { assertNull(JsonRepair.loads("null")); assertNull(JsonRepair.loads(" null ")); }
@Test void invalidFallsThroughToRepair() {
    assertEquals(Map.of("a", 1), JsonRepair.loads("{\"a\":1} x"));
    assertEquals("", JsonRepair.loads("01"));
    assertEquals("", JsonRepair.loads("\"a\nb\""));
    assertEquals(Map.of("a", 1), JsonRepair.loads("{\"a\":1,}"));
}
```
`JsonRepairGoldenTest`（全量框架，本任务只要求过滤子集通过）：
```java
public class JsonRepairGoldenTest {
    static Stream<GoldenCases.GoldenCase> cases() {
        return GoldenCases.load(System.getProperty("golden.filter", ".*")).stream();
    }
    @ParameterizedTest(name = "golden #{0}") @MethodSource("cases")
    void matchesOriginalLibrary(GoldenCases.GoldenCase c) {
        if (c.error() != null) {
            assertThrows(JsonRepairException.class, () -> JsonRepair.loads(c.input()), "expected error: " + c.error());
            return;
        }
        assertJsonTreesEqual(c.output(), JsonRepair.loads(c.input()), c);
    }
    // assertJsonTreesEqual：用 ObjectMapper（NON_NULL + ALLOW_NON_NUMERIC_NUMBERS）把 actual 写成文本再读成树，
    // 与 c.output() 的树比较；数值节点按值比较（转 BigDecimal 后 compareTo），DoubleNode 的 NaN 与 NaN、
    // 无穷与同号无穷相等；不等则 fail，消息带 c.i()、c.shape()、input 的前 120 个字符。
}
```
注意 `invalidFallsThroughToRepair` 里 `{"a":1,}`、`{"a":1} x` 的结果来自修复路径的对象解析（任务 5 移植）：本任务里这一个测试方法先标 `@Disabled("对象解析在任务 5 移植")`，其余两条断言挪进 `repairPathReturnsEmptyStringForInputWithoutStructure` 之后的新方法 `repairPathSkipsDanglingTokens`（`01`、`"a\nb"` → `""`），任务 5 再启用。

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='PyStrTest,PyNumTest,PyObjTest,ObjectComparerTest,JsonContextTest,JsonParserHelpersTest,StrictFastPathTest,JsonRepairTest,JsonRepairGoldenTest' -Dsurefire.failIfNoSpecifiedTests=false -Dgolden.filter='^[^{}\[\]"'\''\u201c\u201d()0-9#:/.\-]*$'`
Expected: 编译失败（类不存在）。

- [ ] **Step 3: 实现**

- 黄金回放的跳过闸门：`GoldenCases.PORT_COMPLETE = false`；`JsonRepairGoldenTest` 在没有 `golden.filter` 且闸门为假时 `assumeTrue` 跳过（见上文"黄金语料回放"）。**`assumeTrue` 必须写在测试方法里**（放进 `@MethodSource` 工厂会让 JUnit 只中止参数化容器，摘要是 `Tests run: 0, Skipped: 0`，成了静默通过）。过滤式按 `Matcher.matches()` 整体匹配。
- `JsonParser`（移植 `json_parser.py:46-94` 的 `__init__`/`parse`、`:108-204` 的 `_parse_top_level`/`_next_top_level_value_is_comma_separated`/`parse_json`、`:232-291` 的取字符与空白辅助、`:293-309` 的委托与 `parse_parenthesized`）。构造器 `JsonParser(String jsonStr)`。`_parse_top_level` 里的 `self.context.clear(); self.deferred_contexts.clear()` 原样保留；`parse_json` 开头对 `deferredContexts` 的处理（`:159-164`）原样保留。`_parse_top_level` 里的真值判断（`if j:`、`if not json[-1]:`）用 `PyObj.truthy`；`ObjectComparer.is_same_object` 照用。
- `JsonRepair`：移植 `json_repair.py:152-190`。`parseStrict` 用 Jackson（`JsonReadFeature.ALLOW_NON_NUMERIC_NUMBERS` 开、`DeserializationFeature.FAIL_ON_TRAILING_TOKENS` 开、其余默认，`readValue(json, Object.class)`），抛任何异常即返回 `null`。**有一处 Jackson 与 Python 不一致，必须补上**：Jackson 接受 `+Infinity`，而 Python `json.loads` 拒绝它（只认 `NaN`、`Infinity`、`-Infinity`）。做法：`parseStrict` 在交给 Jackson 之前先做一次字符串外的扫描——跳过 JSON 字符串字面量（处理反斜杠转义），在字符串之外遇到 9 个字符的 `+Infinity` 即返回 `null`。`loads(json, skipJsonLoads)` 在 `skipJsonLoads` 为假时先试严格解析，**合法即返回（包括合法的 JSON `null`——必须用私有哨兵把"合法的 null"与"不是合法 JSON"区分开，不能拿 `null` 当失败标记）**；否则 `new JsonParser(json).parse()`。`parseStrict` 对外仍以 `null` 表示"不是合法 JSON"（它的入参不会是合法的 `null` 字面量以外的 `null` 结果——测试只拿它判断合法性）。修复解析器抛出的任何异常或 `StackOverflowError` 包成 `JsonRepairException`（消息只含异常类名，不含输入）。
- `PyStr.isSpace`：`Character.getType(cp)` 为 `SPACE_SEPARATOR`/`LINE_SEPARATOR`/`PARAGRAPH_SEPARATOR`，或 `cp` 在 `\u0009-\u000D`、`\u001C-\u001F`，或 `cp == \u0085`。`isDigit` 用 `Character.isDigit`，`isAlpha` 用 `Character.isLetter`，`isAlNum` 用 `Character.isLetter || Character.isDigit`（与 Python 在生僻字符上有差异，已知并接受，写进 Javadoc）。`lower`/`upper` 用 `Locale.ROOT`。
- `PyNum.parseInt`：先 `strip()`，去掉数字之间的单个下划线（`(?<=\d)_(?=\d)`），必须整体匹配 `[+-]?\d+`，再按范围装箱为 `Integer`/`Long`/`BigInteger`。`PyNum.parseFloat`：同样去下划线后必须整体匹配 `[+-]?(\d+(\.\d*)?|\.\d+)([eE][+-]?\d+)?`，再用 `Double.parseDouble`。不匹配一律抛 `NumberFormatException`。

- [ ] **Step 4: 运行测试确认通过**

Run: 同 Step 2。
Expected: 全部通过；带过滤式时 `JsonRepairGoldenTest` 通过 330 条（含 2 条非 BMP 的顶层用例）；不带过滤式的全量构建里黄金回放类显示为跳过 1。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/jsonrepair generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/jsonrepair
git commit -m "feat(admin): add parser skeleton, Python-semantics helpers and golden replay harness"
```

---

### Task 2: 数字、注释与布尔/null

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/{NumberParser,CommentParser,BooleanOrNullParser}.java`
- Modify: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/JsonParser.java`（`parseNumber`、`parseComment` 接到实现）
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/{NumberParserTest,CommentParserTest,BooleanOrNullParserTest}.java`

**Interfaces:**
- Consumes: 任务 1。
- Produces: `NumberParser.parse(JsonParser self) -> Object`；`CommentParser.parse(JsonParser self) -> Object`；`BooleanOrNullParser.parse(JsonParser parser) -> Object`（`Boolean`、`null` 或 `""`）。

- [ ] **Step 1: 写失败的测试**

`NumberParserTest`（直接调 `JsonParser.parseNumber()`，对应原版 `JSONParser(s).parse_number()`）：
```java
private static Object num(String s) { return new JsonParser(s).parseNumber(); }
@Test void intsAndFloatsAreBoxedLikeTheFastPath() {
    assertEquals(Integer.valueOf(123), num("123"));
    assertEquals(Integer.valueOf(-5), num("-5"));
    assertEquals(Long.valueOf(2147483648L), num("2147483648"));
    assertEquals(Double.valueOf(1.5), num("1.5"));
    assertEquals(Double.valueOf(100000.0), num("1e5"));
}
@Test void odditiesFollowTheUpstream() {
    assertEquals("1,5", num("1,5"));                        // 含逗号：原样返回字符串
    assertEquals(Integer.valueOf(1), num("1/"));            // 末尾的非法字符被回滚一个，再按整数解析
    assertEquals(Integer.valueOf(5), num("5-"));            // 悬空的符号同理
    assertEquals(Integer.valueOf(1), num("1e"));
    assertEquals(Integer.valueOf(1000), num("1_000"));      // 数字间的单个下划线被忽略
    assertEquals(Integer.valueOf(7), num("007"));
    assertEquals(Double.valueOf(-0.5), num("-.5"));
    assertEquals(new java.math.BigInteger("123456789012345678901234567890"), num("123456789012345678901234567890"));
}
```
`CommentParserTest`（整体入口，走修复路径）：
```java
@Test void commentsAreSkipped() {
    for (String s : new String[]{"# just a comment", "// just a comment", "/* block */", "/* pre */ \"after\""})
        assertEquals("", JsonRepair.loads(s, true), s);
}
```
`BooleanOrNullParserTest`：
```java
@Test void literalsAreRecognisedCaseInsensitively() {
    assertEquals(Boolean.TRUE, new JsonParser("True").parseString());        // 任务 4 之前先 @Disabled
}
```
（本任务只放一条直接的辅助断言：）
```java
@Test void helperParsesLiterals() {
    assertEquals(Boolean.TRUE, BooleanOrNullParser.parse(new JsonParser("True")));
    assertEquals(Boolean.FALSE, BooleanOrNullParser.parse(new JsonParser("FALSE")));
    assertNull(BooleanOrNullParser.parse(new JsonParser("null")));
    JsonParser partial = new JsonParser("nix");
    assertEquals("", BooleanOrNullParser.parse(partial));               // 不完整则回滚并返回空串
    assertEquals(0, partial.index);                                        // 游标已回滚到起点
    assertThrows(IllegalStateException.class, () -> BooleanOrNullParser.parse(new JsonParser("x")));
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='NumberParserTest,CommentParserTest,BooleanOrNullParserTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 失败（类不存在 / 占位异常）。

- [ ] **Step 3: 实现**

- `NumberParser` ← `parse_number.py:6`（`NUMBER_CHARS`）与 `:13-38`。`is_array` 时逗号不并入数字；`self.index -= len(number_str)` 的回滚；`if (self.get_char_at() or "").isalpha()` 用 `PyStr.isAlpha`；回滚后 `return self.parse_string()`（字符串解析尚未移植时抛占位异常，属预期）。`int()`/`float()` 分别用 `PyNum`，`NumberFormatException` 时返回 `number_str`。
- `CommentParser` ← `parse_comment.py:10-77`。`termination_characters` 按上下文追加 `]`、`}`、`:`；`self.context.empty` 分支里的 `continue` 与 `return self.parse_json()` 原样。
- `BooleanOrNullParser` ← `parse_boolean_or_null.py:7-28`。`char` 不在 `t/f/n` 时原版抛 `KeyError`；Java 抛 `IllegalStateException`。

- [ ] **Step 4: 运行测试与黄金子集确认通过**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='NumberParserTest,CommentParserTest,BooleanOrNullParserTest,JsonRepairGoldenTest' -Dsurefire.failIfNoSpecifiedTests=false -Dgolden.filter='^[\s0-9eE+\-.*/_]*$'`
Expected: 单测全过；黄金子集 26 条全过。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/jsonrepair generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/jsonrepair
git commit -m "feat(admin): port number, comment and boolean/null parsing"
```

**任务 2 修复轮 1（2026-12-21，审查后；说明与全部测试代码见 `.superpowers/sdd/2026-12-19-plan-1-json-repair-port/task-2-fix-1-brief.md`）**

审查结论是规格符合、质量通过，另有两处必须修，控制者裁决如下：

1. `BooleanOrNullParserTest.helperParsesLiterals` 里的 `assertEquals(0, new JsonParser("nix").index)` 读的是一个新建的解析器，断言是空的（计划里原先就这么写）。改成同一个实例上的断言。
2. 审查追到的根因在任务 1 的字符模型：`getCharAt` 只返回一个 UTF-16 单元，非 BMP 字符被拆成两半，`PyStr.isAlpha` 判断的是半个代理项。实跑对比：`[123𝐀]` 原版得 `["123𝐀"]`、移植得 `123`；`[𝐀]` 原版得 `["𝐀"]`、移植得 `[]`。后面约 2000 行字符串 / 对象解析都要基于这套接口来写，所以现在就改成码点模型（Global Constraints"字符模型"一条），不记为已知差异。

改动：`JsonParser` 持有输入的码点序列（`jsonStr.codePoints().toArray()`），`jsonStr` 改为私有；新增 `length` / `charAt` / `slice` / `find` / `replaceJsonStr`；`PyStr.slice` 改按码点计下标；黄金语料末尾追加 45 条非 BMP 用例（任务 1 子集 328 → 330）。控制者在派发前把说明里的 65 个预期值逐条对着原版跑过一遍。

期望值（原版实跑）：
- `new JsonParser("😀x y")`（4 个码点）：`length()` 4；`getCharAt(0…5)` 依次是 `"😀"`、`"x"`、`" "`、`"y"`、`null`、`null`；`scrollWhitespaces(0/1/2)` = 0 / 1 / 3；`skipToCharacter("y", 0)` 3、`("z", 0)` 4、`("\"\\", 0)` 4、`("x", 1)` 1；`skipWhitespaces()` 后 `index` 0。
- `new JsonParser(" 😀 x")`：`scrollWhitespaces(0/1/2)` = 1 / 1 / 3；`skipToCharacter("x", 1)` 3；`skipWhitespaces()` 后 `index` 1。
- `new JsonParser("😀\\x\\\"y")`（😀、反斜杠、x、反斜杠、引号、y）：`length()` 6；`skipToCharacter("y", 0)` 5、`("z", 0)` 6、`("\"\\", 0)` 6（引号被转义）、`("x", 1)` 6（x 被转义）。
- `new JsonParser("a😀b𠀀c")`（5 个码点，UTF-16 长度 7）：`length()` 5；`getCharAt(4)` `"c"`；`skipToCharacter("y", 0)` 5；`slice(1, 3)` `"😀b"`、`slice(-2, null)` `"𠀀c"`、`slice(2, null)` `"b𠀀c"`、`slice(null, 2)` `"a😀"`、`slice(4, 2)` `""`、`slice(0, 99)` 全文、`slice(-99, 2)` `"a😀"`。`PyStr.slice` 对同一个字符串是同一组结果，另有 `PyStr.slice(s, null, 1)` = `"a"`。
- `find`（`new JsonParser("\"😀x\\\"y\"z")`，8 个码点）：`find("\"", 0/1/5/7/99)` = 0 / 4 / 6 / -1 / -1；`find("y\"", 0)` 5；`find("x\"y", 0)` -1；`find("😀", 0)` 1；`find("x", 0)` 2。
- `replaceJsonStr("x 𝐀")` 之前 `index` 为 3：之后 `index` 仍是 3、`length()` 3、`charAt(0)` `"x"`、`charAt(2)` `"𝐀"`、`charAt(3)` 与 `getCharAt(0)` 为 `null`、`slice(0, 2)` `"x "`。
- `parse_number` 直接调用（`ARRAY` 与 `OBJECT_VALUE` 上下文结果相同）：`"123𝐀"`、`"123𠀀"`、`"1.5𝐀"`、`"123𝐀x"`、`"-2𝐀"` 回滚后交给 `parse_string`（此时是占位异常），抛异常时 `index` 为 0；`"1_𝐀"` 同样交给 `parse_string`，但 `index` 是 1（原版按 `number_str` 的长度回滚，下划线不计入）；`"123𝟏"`、`"123😀"` → `Integer 123`，`index` 3；`"12𝟏x"` → `Integer 12`，`index` 2；`"1,5𝐀"` 在 `ARRAY` 下 `Integer 1`、`index` 1，在 `OBJECT_VALUE` 下交给 `parse_string`、`index` 0。

验收：聚焦测试全过；黄金子集任务 1 过滤式 330 条、任务 2 过滤式 26 条；全量构建 `Failures: 0, Errors: 0`，跳过 3 个。修复前的代码上，`NumberParserTest` 新增的用例必须在行为上失败（期望抛占位异常却返回了数字）。

---

### Task 3: 数组与括号

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/{ArrayParser,ParenthesizedParser}.java`
- Modify: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/JsonParser.java`（`parseArray()` / `parseArray(char)` / `parseParenthesized` 及两个判定方法接到实现）
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/{ArrayParserTest,ParenthesizedParserTest}.java`

**Interfaces:**
- Consumes: 任务 1、2。
- Produces: `ArrayParser.parse(JsonParser self, char closingDelimiter) -> List<Object>`；`ParenthesizedParser.isExplicitTuple(JsonParser) -> boolean`；`ParenthesizedParser.topLevelCanStartValue(JsonParser) -> boolean`。

- [ ] **Step 0: 差分模糊测试工具不在本任务里**（2026-12-21 调整）：它单独成为下面的"任务 3b"。本任务只做数组与括号的解析。

- [ ] **Step 1: 写失败的测试**

`ArrayParserTest`（整体入口，走修复路径）：
```java
private static Object repair(String s) { return JsonRepair.loads(s, true); }
@Test void arraysOfNumbersCloseThemselves() {
    assertEquals(List.of(Integer.valueOf(1), Integer.valueOf(2), Integer.valueOf(3)), repair("[1, 2, 3"));
    assertEquals(List.of(Integer.valueOf(1), Integer.valueOf(2), Integer.valueOf(3)), repair("[1, 2, 3,]"));
    assertEquals(List.of(Integer.valueOf(1), Integer.valueOf(2)), repair("[1 2]"));
    assertEquals(new ArrayList<>(), repair("[]"));
    assertEquals(new ArrayList<>(), repair("[ ]"));
    assertEquals(new ArrayList<>(), repair("[,]"));
}
@Test void strayItemsAreSkipped() {
    assertEquals(List.of(Integer.valueOf(1), Integer.valueOf(3)), repair("[1, , 3]"));
}
@Test void boxingMatchesTheFastPath() {
    List<?> list = (List<?>) repair("[1, 2147483648, 1.5]");
    assertEquals(Integer.valueOf(1), list.get(0)); assertEquals(Long.valueOf(2147483648L), list.get(1)); assertEquals(Double.valueOf(1.5), list.get(2));
}
// 非 BMP 字符在数组里按码点跳过，不影响数字（𝟏 U+1D7CF 是数字但不在 NUMBER_CHARS 里；😀 既非字母也非数字）
@Test void nonBmpCharactersAreSkippedAsOneCodePoint() {
    assertEquals(List.of(Integer.valueOf(123)), repair("[123𝟏]"));
    assertEquals(List.of(Integer.valueOf(123)), repair("[123😀]"));
    assertEquals(new ArrayList<>(), repair("[𝟏]"));
    assertEquals(new ArrayList<>(), repair("[😀]"));
    assertEquals(new ArrayList<>(), repair("[😀"));
}
```
`ParenthesizedParserTest`：
```java
@Test void tuplesBecomeArrays() {
    assertEquals(List.of(Integer.valueOf(1), Integer.valueOf(2)), repair("(1, 2)"));
    assertEquals(List.of(Integer.valueOf(1), Integer.valueOf(2), Integer.valueOf(3)), repair("(1, 2, 3)"));
    assertEquals(new ArrayList<>(), repair("()"));
}
@Test void groupedValueUnwraps() {
    assertEquals(Integer.valueOf(1), repair("(1)"));
}
// (a) 里的 a 在数组上下文里交给字符串解析（原版插桩确认）：任务 4 移植后启用
@Test @Disabled("字符串解析在任务 4 移植")
void groupedBareWordUnwraps() {
    assertEquals("", repair("(a)"));
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='ArrayParserTest,ParenthesizedParserTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 失败（占位异常）。

- [ ] **Step 3: 实现**

- `ArrayParser` ← `parse_array.py:41-112`。字符串分支（`:63-80`）里的 `self.skip_to_character(char, i)`、`scroll_whitespaces`、"后跟冒号则当对象解析"的判断原样保留；`self.parse_string()` / `self.parse_object()` 调 `JsonParser` 的对应方法（尚未移植时抛占位异常，属预期）。`ObjectComparer.is_strictly_empty(value)` 与 `value == "..."` 的判断、`:100-103` 的空白与逗号跳跃、缺失右定界符时 `index += 1` 都原样。
- `ParenthesizedParser` ← `parser_parenthesized.py:9-79` 与 `:82-168`。`JsonParser.parseParenthesized` ← `json_parser.py:299-309`：`explicit_tuple or len(values) != 1` 时返回数组，否则返回 `values[0]`。码点模型（2026-12-21 修订）：`len(parser.json_str)` → `self.length()`；`parser.json_str[parser.index + idx : parser.index + idx + 4]` → `self.slice(...)`（`parser_parenthesized.py:16`、`:107-108`、`:113`）。

- [ ] **Step 4: 运行测试与黄金子集确认通过**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='ArrayParserTest,ParenthesizedParserTest,JsonRepairGoldenTest' -Dsurefire.failIfNoSpecifiedTests=false -Dgolden.ids='58,86,94,141,142,158,160,166,167,171,172,173,195,201,237,256,261,412,416,417,419,420,421,422,432,435,437,439,455,576,582,585,586,587,801,827,884,897,966,1016,1018,1020,1021,1035,1036,1069,1075,1077,1078,1094,1428,1429,1430,1431,1432,1433,1980,1981,1989,1990,2010'`
Expected: 单测全过（`groupedBareWordUnwraps` 仍为 `@Disabled`）；黄金子集 **61 条全过**（含 5 条非 BMP 用例；数组与元组里的数字第一次经黄金语料覆盖到 `NumberParser`——任务 2 的 26 条子集在顶层根本不会走到 `parse_number`）。实现之前这 61 条里有 51 条失败、10 条通过（后者的输入不需要解析数组，例如只有一个 `[`）。两个测试类共 7 个用例：6 个通过、1 个跳过（`groupedBareWordUnwraps`）。差分模糊测试在任务 3b 里做。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/jsonrepair generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/jsonrepair
git commit -m "feat(admin): port array and parenthesized parsing"
```

---

### 任务 3b：差分模糊测试工具

2026-12-21 从任务 3 中拆出：任务 3 只做解析，本任务只做工具。放在任务 3 之后、任务 4 之前；从任务 4 起，每个任务收尾前都用它跑一次。

**Files:**
- Create: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/FuzzRunner.java`（测试源集里的批处理入口，不是测试）与 `generator-core/tools/fuzz_json_repair.py`（差分模糊测试）

**Interfaces:**
- Consumes: `JsonRepair.loads(input, true)`、`PyObj` 的类型判断。
- Produces: `FuzzRunner.main(String[] args)`（`args[0]` 输入文件、`args[1]` 输出文件）；脚本 `tools/fuzz_json_repair.py <json_repair 包的上级目录> <迭代次数> <随机种子> <工作目录>`。

- [ ] **Step 1: `FuzzRunner`**。输入文件每行是一条 `json.dumps(input, ensure_ascii=True)`（纯 ASCII）；逐行用 Jackson 还原成 `String`，调 `JsonRepair.loads(input, true)`；每行输出一条制表符分隔的结果：`V<TAB>shape<TAB>json`（`shape` 与黄金语料的 `shape()` 同一格式；`json` 由 Jackson 写出，非 ASCII 一律转义成 `\uXXXX`，`NaN` / `Infinity` 原样输出），或 `E<TAB>异常简名`。移植抛 `UnsupportedOperationException` 的记为 `E<TAB>UnsupportedOperationException`。
- [ ] **Step 2: `fuzz_json_repair.py`**。按下面的字符池随机拼输入（长度 0–40；三成概率从黄金语料里随机取一条输入截断或拼接），去重后写成输入文件；运行 `FuzzRunner`；与原版 `loads(input, skip_json_loads=True)` 逐条比较（类型与值都相同才算一致，`NaN` 与 `NaN` 视为相等；移植抛 `UnsupportedOperationException` 的记为"尚未移植"，不计入不一致）。输出一行摘要 `generated=… unique=… not_ported=… mismatches=…`，前 50 条不一致写入 `<工作目录>/mismatches.txt`。
- 字符池必须包含：结构字符 `{}[],:`、引号、反斜杠、`#` / `//` / `/*`、空白（空格、换行、制表、`\u00a0`、`\u2028`）、ASCII 字母数字与 `-.eE+_/`、BMP 非 ASCII（`é`、`中`、`¹`、`²`、`٣`）、**非 BMP**（`𝐀` U+1D400、`𝟏` U+1D7CF、`𠀀` U+20000、`😀` U+1F600）、控制字符（`\u0000`、`\u001f`）。
- [ ] **Step 3: 运行方式**。脚本优先用 `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q exec:java -Dexec.mainClass=com.alibaba.cloud.ai.studio.generator.jsonrepair.FuzzRunner -Dexec.classpathScope=test -Dexec.args="<输入文件> <输出文件>"`；exec 插件离线不可用时改用 `java -cp <classes>:<test-classes>:<jackson 的三个 jar>` 直接运行。**实际使用的方式和类路径的取法写进脚本开头的注释**，并在报告里给出证据。
- [ ] **Step 4: 本任务的验收**。任务 3 完成后能完整解析的输入只占一部分：子集之外的大多数输入还会抛 `UnsupportedOperationException`，它们都记为"尚未移植"。本任务只要求工具能跑通并给出摘要：跑 2 万条，摘要行的四个数字之和等于去重后的输入数；`mismatches.txt` 为空或其中的每一条都已逐条用原版复核过。从任务 4 起，不一致必须为 0。
- [ ] **Step 5: 提交** `git commit -m "feat(admin): add a differential fuzz tool for the json-repair port"`。

---

### Task 4a + 4b: 字符串

2026-12-21 拆成两步（任务约 940 行原版代码，两个大函数占了近三分之一，一次做完出错的风险太高）：

- **任务 4a：入口部分。** 常量与状态类、五个定界符辅助函数、快速解析带引号的字符串、入口函数、代码块围栏的处理、布尔值与空值的识别（已在任务 2 移植）。完成后，简单带引号的字符串直接从入口返回结果。验收：黄金子集里**只走入口、不进入扫描循环的 86 条**全部通过（编号见下），这些用例是在原版上统计"是否进入 `_scan_string_body`"得到的。
- **任务 4b：扫描部分。** 其余的判定函数、主扫描循环 `_scan_string_body`、收尾函数 `_finalize_string_result`，以及 `object_value_context.py` 的两个函数。完成后字符串解析全部结束。验收：黄金子集 122 条全部通过（即 4a 的 86 条加需要扫描循环的 36 条）。

任务 4a 的黄金子集（86 条）：`58,86,94,141,142,143,144,145,156,158,160,164,166,167,171,172,173,175,195,201,215,223,237,247,256,261,412,415,416,417,418,419,420,421,422,432,435,437,439,455,576,581,582,585,586,587,797,800,801,825,827,828,829,884,889,890,891,892,893,897,966,1016,1018,1020,1021,1034,1035,1036,1061,1069,1075,1077,1078,1094,1428,1429,1430,1431,1432,1433,1980,1981,1989,1990,2000,2010`

下面"Step 1"到"Step 5"是任务 4 整体的要求；拆分后，任务 4a 只做其中入口部分的函数，任务 4b 做其余的。两个任务各自的说明里有具体的函数清单和验收命令。

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/{StringParser,StringParseState,JsonLlmBlock}.java`
- Modify: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/JsonParser.java`（`parseString()` 接到 `StringParser`）；`generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/BooleanOrNullParserTest.java`、`ParenthesizedParserTest.java`（去掉 `@Disabled`）
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/StringParserTest.java`

**Interfaces:**
- Produces: `StringParser.parse(JsonParser self) -> Object`；包内可见的静态辅助方法与 Python 同名（驼峰），供测试与审查对照。`JsonLlmBlock.parse(JsonParser parser) -> Object`（命中围栏时返回解析值，否则返回 `Boolean.FALSE`——与原版一致）。
- Consumes: 任务 1–3。原版的 `parse_string.py` 里**没有**对 `parse_object()` 的调用（2026-12-21 核对源码确认），所以字符串解析不依赖对象解析。

- [ ] **Step 1: 写失败的测试**

```java
private static Object repair(String s) { return JsonRepair.loads(s, true); }
@Test void quotedStringsInsideContainers() {
    assertEquals(List.of("a", "b"), repair("[\"a\", \"b\"]"));
    assertEquals(List.of("it's", "x"), repair("['it\\'s', 'x']"));
    assertEquals(List.of("a", "b"), repair("['a', 'b'"));            // 未闭合
    assertEquals(List.of("a", "b"), repair("['a', 'b',"));           // 尾随逗号
    assertEquals(List.of("a", "b"), repair("[\"a\" \"b\"]"));        // 漏了逗号
    assertEquals(List.of("a"), repair("[\"a"));                      // 截断
    assertEquals(List.of("123abc"), repair("[123abc]"));             // 数字后接字母 → 字符串
}
@Test void smartQuotesActAsDelimiters() {
    assertEquals(List.of("a", "b"), repair("[\u201ca\u201d, \u201cb\u201d]"));
}
@Test void escapesAreNormalized() {
    assertEquals(List.of("line\nbreak\ttab\"quote\\slash\\/)"), repair("[\"line\\nbreak\\ttab\\\"quote\\\\slash\\/)]"));   // 原版保留 "\/" 的反斜杠
    assertEquals(List.of("a\nb"), repair("[\"a\nb\"]"));              // 原始换行保留
    assertEquals(List.of("\ud800"), repair("[\"\\ud800\"]"));        // 孤立代理项
}
@Test void nonBmpCharactersSurvive() {
    assertEquals(List.of("中文 é 😀"), repair("[\"中文 é 😀\"]"));
    assertEquals(List.of("𝐀", "𝟏", "😀", "𠀀"), repair("[\"𝐀\", \"𝟏\", \"😀\", \"𠀀\"]"));
    assertEquals(List.of("123𝐀"), repair("[123𝐀]")); // 数字后接非 BMP 字母 → 字符串
    assertEquals(List.of("𝐀"), repair("[𝐀]"));       // 裸值
    assertEquals(List.of("𝐀\n𠀀"), repair("[𝐀\n𠀀]"));
}
@Test void codeFenceIsUnwrapped() {
    assertEquals(Map.of("a", 1), repair("```json\n{\"a\": 1}\n```"));   // 任务 5 之前先 @Disabled
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='StringParserTest,BooleanOrNullParserTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 失败（占位异常）。

- [ ] **Step 3: 实现**

逐函数翻译，**不得遗漏任何一个**（清单即验收表，审查按它抽查）：

| Java 方法 | Python 位置 |
|---|---|
| 常量 `NO_DIRECT_RESULT`、`INLINE_CONTAINER_CLOSING_DELIMITERS`、`INLINE_CONTAINER_OPENERS`、`LOW_SMART_QUOTE_SENTINEL`；类 `StringParseState` | `parse_string.py:14-30` |
| `outerRstringDelimiter`、`activeRstringDelimiter`、`inLowSmartQuoteSpan`、`pushLowSmartQuoteSpan`、`popLowSmartQuoteSpan` | `:32-50` |
| `tryParseSimpleQuotedString` | `:52-100` |
| `appendLiteralChar` | `:102-110` |
| `prepareStringEntry` | `:112-199` |
| `normalizeEscapeSequence` | `:201-243` |
| `braceBeforeCodeFenceBelongsToString` | `:245-273` |
| `matchingStringDelimiter`、`bareKeyIsFollowedByColon` | `:275-295` |
| `postFenceContainerStartsNextMember` | `:297-310` |
| `startsNestedInlineContainer`、`skipInlineContainer` | `:312-371` |
| `scrollCommentPrefixedMemberStart` | `:373-409` |
| `quotedObjectMemberFollows`、`objectMemberStartsAt` | `:411-443` |
| `handleRightDelimiterCandidate` | `:445-567` |
| `scanStringBody` | `:569-766` |
| `finalizeStringResult` | `:768-795` |
| `parse`、`onlyWhitespaceUntil` | `:797-812` |
| `classifyObjectValueComma`（返回 `"container"`/`"member"`/`"string"`）、`updateInlineContainerStack`（返回两个布尔） | `parse_string_helpers/object_value_context.py:12-83` |
| `JsonLlmBlock.parse` | `parse_json_llm_block.py:9-19` |

正则表达式逐个从 Python 翻成 `java.util.regex`，注意：Python 的 `re.DOTALL` → `Pattern.DOTALL`；Python 的 `\s`、`\d`、`\w` 默认 Unicode，Java 需 `Pattern.UNICODE_CHARACTER_CLASS`；Python 允许不定宽的后行断言而 Java 不允许——遇到时在报告里列出并给出等价改写。

码点模型相关的对应（2026-12-21 修订，见 Global Constraints）：`json_str.find('"', start)` → `self.find("\"", start)`；`json_str[start:end]` → `self.slice(start, end)`；`len(json_str)` → `self.length()`；`len(next_chars) == num_chars` → 切片的码点数（`codePointCount`）；`state.string_acc += char` → `append(ch)`（`ch` 是完整码点的 `String`）；`chr(int(next_chars, 16))` → `appendCodePoint`（孤立代理项的码点也原样追加，语料里 `{"e": "\ud835"}` 这类用例钉住了它）；`string_acc[:-1]`（`:209`、`:214`、`:225`、`:234`、`:239`）都发生在末尾是反斜杠的分支里，可以按 `char` 去尾，但要在注释里写明依据；`char.isalnum()` / `isalpha()` 一律 `PyStr`。语料里有 23 条非 BMP 用例落在本任务的过滤式内（`[123𝐀]` → `["123𝐀"]`、`[𝐀]` → `["𝐀"]`、`[𝐀\n𠀀]` → `["𝐀\n𠀀"]`）。

- [ ] **Step 4: 运行测试与黄金子集确认通过**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='StringParserTest,BooleanOrNullParserTest,JsonRepairGoldenTest' -Dsurefire.failIfNoSpecifiedTests=false -Dgolden.ids='58,86,94,141,142,143,144,145,148,156,158,160,164,166,167,169,171,172,173,174,175,176,181,192,195,201,202,207,215,223,237,247,256,261,267,412,415,416,417,418,419,420,421,422,423,425,429,432,433,434,435,436,437,438,439,455,576,577,578,580,581,582,583,585,586,587,797,800,801,807,825,827,828,829,884,889,890,891,892,893,897,966,986,988,1016,1018,1020,1021,1034,1035,1036,1061,1069,1075,1077,1078,1094,1428,1429,1430,1431,1432,1433,1978,1979,1980,1981,1984,1985,1986,1987,1988,1989,1990,1994,1995,2000,2008,2009,2010,2013,2021'`
Expected: 单测全过（`codeFenceIsUnwrapped` 仍为 `@Disabled`）；黄金子集 **122 条全过**（其中 19 条含非 BMP 字符；子集按原版实际走到的解析器统计，见上文"子集按编号选择"）。差分模糊测试在任务 3b 建立之后，每个任务收尾前都跑一次，不一致必须为 0。

- [ ] **Step 4b: 重写异常包装的用例**

`JsonRepairTest.parserFailuresAreWrappedWithoutLeakingTheInput` 到本任务为止靠的是"占位方法抛异常"，任务 5 移植对象解析后就不再成立，所以现在换成真正会失败的输入。把它改成真正会失败的输入：`"[".repeat(20000)`（超深嵌套 → `StackOverflowError` → 必须被包成 `JsonRepairException`，异常信息里不含输入）。原版对这种输入抛 `ValueError("Input nesting exceeds the supported parser recursion depth.")`，行为等价。

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='JsonRepairTest' -Dsurefire.failIfNoSpecifiedTests=false`。Expected: 全过。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/jsonrepair generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/jsonrepair
git commit -m "feat(admin): port string parsing with smart quotes, escapes and inline containers"
```

---

### Task 5: 对象

**Files:**
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/ObjectParser.java`
- Modify: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/JsonParser.java`（`parseObject()` 接到 `ObjectParser`）；`generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/{JsonRepairTest,StringParserTest}.java`（去掉 `@Disabled`，把 `{"a":1} x`、`{"a":1,}` 两条断言并入 `invalidFallsThroughToRepair`）
- Test: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/ObjectParserTest.java`

**Interfaces:**
- Produces: `ObjectParser.parse(JsonParser self) -> Object`。
- Consumes: 任务 1–4。

- [ ] **Step 1: 写失败的测试**

```java
private static Object repair(String s) { return JsonRepair.loads(s, true); }
@Test void objectsRepairTheirShape() {
    assertEquals(Map.of("a", 1), repair("{a: 1}"));
    assertEquals(Map.of("a", 1), repair("{'a': 1}"));
    assertEquals(Map.of("a", 1, "b", 2), repair("{\"a\": 1, \"b\": 2,}"));
    assertEquals(Map.of("key", ""), repair("{\"key\": \"\""));
    assertEquals(Map.of("a", ""), repair("{\"a\": }"));
    assertEquals(Map.of("a", "b"), repair("{\"a\": \"b"));
    assertEquals(Map.of("a", "y"), repair("{'a': 'x', 'a': 'y'}"));
}
@Test void proseAndNeighbours() {
    assertEquals(Map.of("k", "v"), repair("trailing prose {\"k\": \"v\"}"));
    assertEquals(new ArrayList<>(), repair("{,}"));
    assertEquals(List.of(Map.of("a", 1), Map.of("b", 2)), repair("{\"a\": 1} {\"b\": 2"));
    assertEquals(Map.of("list", List.of(1, 2, 3), "end", Boolean.TRUE), repair("{\"list\": [1,2,3] \"end\": true}"));
}
// 非 BMP 字符做键、做值：按码点处理
@Test void nonBmpKeysAndValues() {
    assertEquals(Map.of("k", "1𝐀"), repair("{\"k\": 1𝐀}"));
    assertEquals(Map.of("𝐀", 1), repair("{𝐀: 1}"));
    assertEquals(Map.of("k", ""), repair("{\"k\": 😀}"));
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='ObjectParserTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 失败（占位异常）。

- [ ] **Step 3: 实现**

逐函数翻译 `parse_object.py`（验收表）：

| Java 方法 | Python 位置 |
|---|---|
| `stripCommentsForEmptyObjectClassification` | `:35-79` |
| `classifyEmptyObjectRepair`（返回 `"keep"`/`"object"`/`"array"` 与可选的规范化文本） | `:82-129` |
| `mergeObjectArrayContinuation` | `:132-178` |
| `parseObjectKey`（返回键与回滚下标） | `:181-208` |
| `shouldSplitDuplicateObject`、`splitObjectOnDuplicateKey` | `:211-224` |
| `parseObjectValue` | `:271-293` |
| `repairEmptyObjectResult`（返回"是否修复"与修复值） | `:296-342` |
| `completeObjectParse` | `:345-376` |
| `parse` | `:379-485` |

`classifyEmptyObjectRepair` 里 `schema_repairer` 非空才有的 `"schema_set_object"` 分支删去。`splitObjectOnDuplicateKey` 改写 `self.json_str` 的那一行要逐字对应。

码点模型相关的对应（2026-12-21 修订）：`attempted_object = self.json_str[start_index - 1 : self.index + 1]` → `self.slice(start_index - 1, self.index + 1)`；`_split_object_on_duplicate_key`、`_repair_empty_object_result` 改写输入一律 `self.replaceJsonStr(...)`（切片用 `self.slice`，不能读 `jsonStr`）；`_strip_comments_for_empty_object_classification` 对 `body` 按下标扫描时用 `codePoints()` 按码点迭代（`body[index]`、`body[index + 1]`、`body[index : index + 2]`、`len(body)` 都按码点）；`body.lstrip()` 按 Python 的 `str.isspace()` 语义去掉开头空白，不能用 `String.strip()`（后者不认 U+00A0、U+2007、U+202F）。语料里带花括号或冒号的非 BMP 用例（`{"k": 1𝐀}` → `{"k": "1𝐀"}`、`{𝐀: 1}` → `{"𝐀": 1}`、`{"k": 😀}` → `{"k": ""}`）在本任务才轮到回放。

- [ ] **Step 4: 运行测试与全量黄金语料确认通过**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='ObjectParserTest,JsonRepairTest,StringParserTest,JsonRepairGoldenTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 单测全过；**`JsonRepairGoldenTest` 2023 条全过**。

- [ ] **Step 4b: 放开黄金回放的闸门**

把 `GoldenCases.PORT_COMPLETE` 改为 `true`。此后不带过滤式的默认构建必须回放全部 2023 条。差分模糊测试 20 万条，不一致 0。

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='JsonRepairGoldenTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: `Tests run: 2023, Failures: 0, Errors: 0, Skipped: 0`。

- [ ] **Step 5: 提交**

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/jsonrepair generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/jsonrepair
git commit -m "feat(admin): port object parsing; golden corpus fully green"
```

---

### Task 6: 官方用例具名测试与收尾

**Files:**
- Create: `generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/UpstreamCasesTest.java`
- Create: `generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/package-info.java`

**Interfaces:**
- Consumes: 任务 1–5 的 `JsonRepair.loads` / `JsonRepair.parseStrict`。
- Produces: 无新接口。

- [ ] **Step 1: 写测试**

从 `docs/reference/json-repair-0.60.1/tests/` 的 `test_json_repair.py`、`test_parse_string.py`、`test_parse_object.py`、`test_parse_array.py`、`test_parse_comment.py`、`test_parse_number.py`、`test_type_inference.py` 里挑出**全部**不依赖 schema、不依赖文件、不依赖 strict、不依赖 monkeypatch 的测试函数，把每个函数改写成一个同名驼峰的 `@Test`，把对应的 Python 断言逐条改写为 JUnit 断言（`repair_json(x)` 返回字符串时比较字符串；`loads(...)` / `return_objects=True` 时比较 `JsonRepair.loads` 的结果）。`UpstreamCasesTest` 按来源文件分嵌套类（`@Nested class ParseString` 等）。无法直接搬的用例（依赖 monkeypatch、文件、schema、strict）在类 Javadoc 里列出并说明原因。

- [ ] **Step 2: 运行确认通过**

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test -Dtest='UpstreamCasesTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: 全过。任何一条失败都意味着前面的移植有偏差——不得修改期望值来凑通过，只能修实现（回到对应任务修正后重跑）。

- [ ] **Step 3: 补一处保真细节并做全量回归**

CPython 默认限制十进制字符串与整数互转最多 4300 位：超过时 `int(number_str)` 抛 `ValueError`，原版 `parse_number` 因此把超过 4300 位的数字**原样作为字符串返回**。`PyNum.parseInt` 目前会返回 `BigInteger`。改成：去掉符号后位数超过 4300 → 抛 `NumberFormatException`。在 `PyNumTest` 加用例 `intsBeyondCpythonsDigitLimitStayStrings`：
    ```java
    assertEquals(new java.math.BigInteger("1".repeat(4300)), PyNum.parseInt("1".repeat(4300)));
    assertThrows(NumberFormatException.class, () -> PyNum.parseInt("1".repeat(4301)));
    ```
    以及一条端到端断言（原版实跑结果：裸数字 4300 位 → `int`，4301 位 → 原样字符串）：`assertEquals(List.of("1".repeat(4301)), JsonRepair.loads("[" + "1".repeat(4301) + "]", true))`。

Run: `mvn -o -pl :spring-ai-alibaba-admin-generator-core -q test`
Expected: 全过（含工程里原有的 20 个测试）。

- [ ] **Step 4: 写 `package-info.java` 并提交**

`package-info.java` 写明移植来源（json-repair 0.60.1，上游仓库地址）、许可（MIT）、移植范围（只移植 `loads()` 路径，无 schema / strict / stream_stable / 日志）、正确性的验证方式（2023 条黄金语料 + 上游测试集 + 差分模糊测试）。

```bash
git add generator-core/src/main/java/com/alibaba/cloud/ai/studio/generator/jsonrepair generator-core/src/test/java/com/alibaba/cloud/ai/studio/generator/jsonrepair
git commit -m "test(admin): port the upstream test suite as named cases; document the port scope"
```

---

## 修订记录

**2026-12-21（任务 2 审查后）**

- 字符模型改为按码点（Global Constraints"字符模型"一条、任务 1 的 `JsonParser` 接口、任务 2 修复轮 1）。起因：审查发现 `getCharAt` 只返回一个 UTF-16 单元，非 BMP 字符被拆成两半，`[123𝐀]` 原版得 `["123𝐀"]`、移植得 `123`。
- 黄金语料末尾追加 45 条非 BMP 用例（1978 → 2023）。
- **2026-12-21 再修订（任务 3 派发前核对时发现）**：用正则按输入的字符形状圈定子集不可靠。改为在原版上逐条插桩统计每个解析器的入口，按编号回放（`-Dgolden.ids`）。各任务的用例数：330 / 26 / 61 / 122 / 2023。原先是 330 / 26 / 39 / 628 / 2023。
- 任务 3 的验收修正：原定 41 条里有 6 条（`[true, false, null]`、`[true, false, null, ...]`、`[1, 2notanumber]`、`[foo, [bar]`、`[foo, xbar]`、`[true]`）和单测 `(a)` 都要走 `parse_string`，任务 3 不可能通过。原因是原过滤式只排除了引号和花括号，我误以为这样就没有字符串解析。现在过滤式加了"全文没有字母"的前瞻，共 39 条；`(a)` 挪到任务 4 启用。用原版插桩逐条核对过：任务 3 的 39 条只走到 `parse_array` / `parse_number` / `parse_parenthesized`，任务 4 的 628 条没有走到 `parse_object`。
- 新增差分模糊测试（任务 3 建立，此后每个任务收尾前必跑）。
- 教训：过滤式圈的是"字符"，不是"解析路径"。以后每个任务的黄金子集在派发前都用原版插桩核对它走到哪些解析器。

