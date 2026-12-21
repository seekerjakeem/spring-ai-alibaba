"""Generate PyCharTables.java: Python's own verdicts of str.isdigit / isalpha / isalnum for every code point.

The json-repair port must answer "is this character a digit / a letter / alphanumeric" exactly as
Python does, because the original's behaviour depends on it. Java's Character.isDigit / isLetter do
not agree with Python (e.g. U+00B2, U+2460, U+2167), so the verdicts are recorded instead of
approximated.

Usage (from anywhere; writes the Java source to standard output):
    python3 -I tools/gen_py_char_tables.py > src/main/java/com/alibaba/cloud/ai/studio/generator/jsonrepair/PyCharTables.java

The table reflects the Unicode version of the Python that runs this script (the original library's
behaviour likewise depends on the Python it runs under).
"""

NAME = "PyCharTables"
PACKAGE = "com.alibaba.cloud.ai.studio.generator.jsonrepair"


def true_ranges(predicate):
    """Merge the code points for which predicate is true into inclusive ranges (surrogates excluded)."""
    ranges, start = [], None
    for cp in range(0x110000):
        if 0xD800 <= cp <= 0xDFFF:
            continue
        value = False
        try:
            value = predicate(chr(cp))
        except ValueError:
            pass
        if value and start is None:
            start = cp
        elif not value and start is not None:
            ranges.append((start, cp - 1))
            start = None
    if start is not None:
        ranges.append((start, 0x10FFFF))
    return ranges


def emit(name, ranges):
    cells = [f"{{0x{s:X}, 0x{e:X}}}" for s, e in ranges]
    rows = [", ".join(cells[i:i + 4]) for i in range(0, len(cells), 4)]
    body = ",\n\t\t\t".join(rows)
    return (f"\t/** Unicode 码点区间（含两端）：Python 的 str.{name}() 对其中的每个码点都返回真 */\n"
            f"\tstatic final int[][] {name.upper()} = {{\n\t\t\t" + body + "\n\t};\n")


HEADER = f"""/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair): Python 内置 str.isdigit / isalpha / isalnum 的判定表
 */
package {PACKAGE};

/**
 * Python 的 {{@code str.isdigit()}}、{{@code str.isalpha()}}、{{@code str.isalnum()}} 对每个 Unicode 码点的判定结果，
 * 以区间表的形式存放，供 {{@link PyStr}} 查询。
 *
 * <p>
 * 为什么用表而不是 {{@code Character}} 的判断：Java 的 {{@code Character.isDigit / isLetter}} 与 Python 并不等价。
 * 例如上标数字 U+00B2、带圈数字 U+2460 在 Python 里是数字，在 {{@code Character.isDigit}} 里不是；
 * 罗马数字 U+2167、分数 U+00BC 在 Python 里属于"字母数字"，在 {{@code Character.isLetter || isDigit}} 里不是。
 * 原版的行为由 Python 的判定决定，所以这里直接记录 Python 的结果：对每个码点调用一次这三个方法，把结果为真的码点
 * 合并成区间。
 *
 * <p>
 * 由 {{@code tools/gen_py_char_tables.py}} 生成。表反映的是生成它的那个 Python 所用的 Unicode 版本
 * （原版库的行为同样取决于运行它的 Python）。
 */
final class {NAME} {{

	private {NAME}() {{
	}}

"""


def main():
    import sys
    print(HEADER, end="")
    print(emit("isdigit", true_ranges(str.isdigit)), end="")
    print(emit("isalpha", true_ranges(str.isalpha)), end="")
    print(emit("isalnum", true_ranges(str.isalnum)), end="}")
    sys.stderr.write("unicode " + __import__("unicodedata").unidata_version + "\n")


if __name__ == "__main__":
    main()
