/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair)
 */
/**
 * json-repair 的 Java 移植：把格式有问题的 JSON 文本尽量修复成合法的 JSON 值。
 *
 * <h2>移植来源</h2>
 * <p>
 * 上游是 Python 库 <b>json-repair 0.60.1</b>（仓库地址 <a href="https://github.com/mangiucugna/json_repair">
 * https://github.com/mangiucugna/json_repair</a>）。本模块是它 {@code loads()} 路径的 Java 移植：
 * 逐函数照搬控制流与语句顺序，入口是 {@link com.alibaba.cloud.ai.studio.generator.jsonrepair.JsonRepair#loads}，
 * 与 Python 的 {@code json_repair.loads()} 对应。
 *
 * <h2>许可</h2>
 * <p>
 * 上游与移植都用 MIT 许可：许可全文在 {@code generator-core/LICENSES/json-repair-0.60.1.txt}，
 * 各源文件头部保留原作者的版权声明（{@code Copyright (c) 2023 Stefano Baccianella}）。
 *
 * <h2>移植范围</h2>
 * <p>
 * 只做 {@code loads()} 走到的路径。以下部分<b>不含</b>在本移植里：
 * <ul>
 * <li>schema 引导与 schema 修复（{@code schema} / {@code schema_repair_mode}，上游的 {@code SchemaRepairer}）；</li>
 * <li>{@code strict} 模式（上游在重复键、缺分隔符、空键值等处改抛 {@code ValueError} 的分支）；</li>
 * <li>{@code stream_stable} 模式（流式累积的 JSON 修复结果保持稳定的分支）；</li>
 * <li>修复日志（{@code logging=True} 返回的日志列表，以及所有 {@code self.log(...)}）；</li>
 * <li>文件输入（{@code json_fd} / {@code chunk_length} / {@code load()} / {@code from_file()} 与 {@code StringFileWrapper}）；</li>
 * <li>自定义序列化参数（{@code ensure_ascii} 等 {@code json.dumps} 参数）；</li>
 * <li>{@code repair_json} 的字符串返回形式（返回 JSON 文本的那条分支）。</li>
 * </ul>
 *
 * <h2>正确性的验证方式</h2>
 * <ul>
 * <li><b>黄金语料回放</b>：{@code src/test/resources/jsonrepair/golden.json} 记录原版 0.60.1 对 2023 条输入的
 * 实际输出（类型签名与 JSON 文本），{@code JsonRepairGoldenTest} 逐条回放并比较（浮点与整数按值、且区分种类）。</li>
 * <li><b>上游用例改写</b>：上游测试集里可以搬运的 85 个函数逐个改写成本模块的具名测试
 * （{@code UpstreamCasesTest}，按来源文件分 {@code @Nested} 内部类）；清单由
 * {@code tools/upstream_test_inventory.py} 生成，不在清单里的函数都依赖上面"不含"的东西。</li>
 * <li><b>差分模糊测试</b>：{@code tools/fuzz_json_repair.py} 生成随机输入，把同一批输入分别交给原版与移植
 * （Java 一侧走 {@code FuzzRunner}），比较结果的类型签名与值。</li>
 * </ul>
 *
 * <h2>与原版的已知差异</h2>
 * <ol>
 * <li><b>代理项转义</b>：输入里把一对代理项写成两个转义（如 {@code "😀"}）时，原版得到两个独立的码点
 * （Python 的字符串允许孤立代理项），而 Java 的 {@code String} 无法表示两个相邻的孤立代理项，只能得到码点
 * U+1F600（😀）。这是两边字符串模型的差异，不是解析逻辑的差异。</li>
 * <li><b>递归深度限制不同</b>：原版受 CPython 的递归上限约束（默认 1000 帧，约合 331 个裸 {@code [} 或 142 层
 * {@code {a: [} 嵌套），超过就抛 {@code RecursionError}（{@code repair_json} 把它换成
 * {@code ValueError}："Input nesting exceeds the supported parser recursion depth."），移植的深度取决于
 * Java 的栈大小，深到一定程度会抛 {@link StackOverflowError}，被统一包成
 * {@link com.alibaba.cloud.ai.studio.generator.jsonrepair.JsonRepairException}。两边的"多深算深"不同，
 * 但两边都会在足够深时失败。</li>
 * <li><b>字符判定表</b>：字母 / 数字 / 字母数字的判定用一张按 Python 判定结果生成的表
 * （{@link com.alibaba.cloud.ai.studio.generator.jsonrepair.PyCharTables}，由 {@code tools/gen_py_char_tables.py} 生成），
 * 它反映生成表时所用的 Python 的 Unicode 版本；原版的行为同样取决于运行它的 Python 的 Unicode 版本，
 * 所以两边的差异只可能来自 Python 版本本身。</li>
 * <li><b>超长十进制整数</b>：CPython 默认限制十进制字符串与整数的互转最多 4300 位，原版对 4301 位及以上的数字
 * 会落到"原样返回文本"的分支。移植按同样的行为处理（见 {@code PyNum.parseInt}）：4300 位返回整数，
 * 4301 位返回字符串。</li>
 * </ol>
 *
 * <h2>怎么重建验证材料</h2>
 * <ul>
 * <li>{@code tools/gen_json_repair_golden.py}：跑原版生成黄金语料；</li>
 * <li>{@code tools/gen_py_char_tables.py}：按 Python 的判定结果生成字符判定表；</li>
 * <li>{@code tools/upstream_test_inventory.py}：列出上游测试集里可以搬运的用例清单；</li>
 * <li>{@code tools/fuzz_json_repair.py}：差分模糊测试。</li>
 * </ul>
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;
