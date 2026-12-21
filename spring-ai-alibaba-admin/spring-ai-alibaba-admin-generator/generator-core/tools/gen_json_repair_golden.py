"""Generate golden cases for the Java port of json-repair 0.60.1.

Runs the ORIGINAL Python library and records, for every input, the repaired
value (as JSON text plus a type shape) or the raised error. The Java test
``JsonRepairGoldenTest`` replays the same inputs and must match exactly.

Usage (isolated mode; paths are passed as arguments, nothing is imported
from the current directory):

    python3 -I tools/gen_json_repair_golden.py <json_repair_pkg_dir> <tests_dir> <out_json>

<json_repair_pkg_dir>  directory that CONTAINS the ``json_repair`` package
<tests_dir>            ``tests`` directory of the json-repair repo at v0.60.1
<out_json>             output file, e.g. src/test/resources/jsonrepair/golden.json
"""

import ast
import json
import math
import os
import sys


def shape(value):
    """Compact type signature so int/float/bool/None stay distinguishable."""
    if value is None:
        return "null"
    if isinstance(value, bool):
        return "bool"
    if isinstance(value, int):
        return "int"
    if isinstance(value, float):
        return "float"
    if isinstance(value, str):
        return "str"
    if isinstance(value, dict):
        return "dict{" + ",".join(f"{shape(k)}:{shape(v)}" for k, v in value.items()) + "}"
    if isinstance(value, (list, tuple)):
        return "list[" + ",".join(shape(v) for v in value) + "]"
    return "other:" + type(value).__name__


def constants_from_tests(tests_dir):
    """Every string literal in the official test modules (inputs and expected
    values alike -- a valid expected value is a harmless extra case)."""
    out = []
    for name in sorted(os.listdir(tests_dir)):
        if not name.endswith(".py"):
            continue
        path = os.path.join(tests_dir, name)
        with open(path, encoding="utf-8") as handle:
            try:
                tree = ast.parse(handle.read())
            except SyntaxError:
                continue
        for node in ast.walk(tree):
            if isinstance(node, ast.Constant) and isinstance(node.value, str) and node.value:
                out.append(node.value)
    return out


def file_inputs(tests_dir):
    out = []
    for name in sorted(os.listdir(tests_dir)):
        path = os.path.join(tests_dir, name)
        if os.path.isfile(path) and not name.endswith((".py", ".pyc")):
            with open(path, encoding="utf-8", errors="replace") as handle:
                out.append(handle.read())
    return out


SEEDS = [
    '{"name": "John", "age": 30, "city": "New York", "tags": ["a", "b"], '
    '"nested": {"x": 1.5, "y": null, "z": true}}',
    '{"nodes": [{"id": "node1", "label": "Start", "node_type": "start", "purpose": "collect it\'s input"}], '
    '"edges": [{"source": "node1", "target": "node2"}]}',
    "{'a': \"it's a \\\"test\\\"\", 'b': [1, 2, {'c': None}], 'd': {'e': [True, False]}}",
    '[1, 2, 3, {"k": "v"}, ["x", "y"], 4.5e3, -0.25, 123456789012345678901234567890]',
    '{"t": "中文 \\u00e9 \\ud83d\\ude00", "n": "\\n\\t\\\\", "e": ""}',
    '```json\n{"a": [1, 2], "b": {"c": true}}\n```',
    'Here is the result:\n{"a": 1, "b": "two"}\nHope it helps.',
    '{"title": "Plan", "start_inputs": [{"variable": "url", "label": "URL", "type": "text-input"}], '
    '"node_outputs": {"n3": ["result", "items"]}}',
    '{"config": {"input_params": [{"key": "input", "value_from": "refer", "value": "${sys.query}"}], '
    '"node_param": {"sys_prompt_content": "You are helpful.", "prompt_content": "Answer: ${n1.q}"}}}',
]

HANDCRAFTED = [
    "", " ", "\n", "\t\n ", "null", "true", "false", "True", "False", "None", "NaN", "Infinity", "-Infinity",
    "0", "-0", "1", "-1", "1.5", "-1.5e10", "1e5", "01", ".5", "5.", "1_000", "0x10", "1,5",
    '"text"', "'text'", "“text”", '"unterminated', "'unterminated", "text", "'a': 1",
    "{}", "[]", "{ }", "[ ]", "{,}", "[,]", "{}}", "[]]", "[}", "{]",
    '{"a":1}', "{'a':1}", "{a: 1}", "{a:1,}", "{'a': 1, 'b': 2,}", '{"a": 1 "b": 2}', '{"a" "b"}',
    '{"a": }', '{"a":}', '{"a": [}', '{"a": {}', '{"a": 1}', '["a", 1, true, null]',
    "[1, 2, 3", "[1, 2, 3,", "[1, 2, 3,]", '{"a": [1, 2', '{"a": {"b": [1, 2', '{"a": "b"',
    '{"a": "b', '{"a": "b\\"', '{"a": \\"b\\"}', '{"a": {b: c}}', "{'a': {'b': 'c'}}",
    '{"a": /* comment */ 1}', '{"a": 1 // trailing', "// only comment", "/* block */",
    '{"a": "#hash"}', '{"a#b": 1}', '{"a": 1} {"b": 2}', '{"a": 1} {"b": 2',
    "[]{}", "[]{\"key\":\"value\"}", '{"key":"value"}[1,2,3,True]',
    '{"list": [1,2,3] "end": true}', '{"outer": {"inner": [1, 2, {"deep": "value"}'
    '{"a": 12345678901234567890}', '{"a": 12345678901234567890.5}',
    '{"emoji": "😀", "accent": "é", "cjk": "中文", "quote": "“smart”"}',
    '{"esc": "line\\nbreak\\ttab\\"quote\\\\slash\\/)"}',
    '{"bom": "\\ufeffvalue"}', '{"ctrl": "tab\there"}',
    "Sure! Here's the JSON you asked for:\n\n```json\n{\n  \"a\": \"b\"\n}\n```\nLet me know if you need anything else.",
    "Step 1: analyze\nStep 2: output\n```JSON\n[\"x\", \"y\"]```\nDone.",
    "{\"a\": \"value with } brace\"}", "{\"a\": \"value with ] bracket\"}",
    "{'msg': 'it\\'s', 'arr': [1, 'two', False]}", '{"k": "v"} trailing prose', 'trailing prose {"k": "v"}',
    '{"a":\n  "b"\n}', '{\n"a":\n"b"\n}', '[\n1,\n2\n]',
    "{'a': 'x', 'a': 'y'}", '{"a": "x", "a": "y"}', '{"a": "x", "a": "y"', '{"a": "x", "b"',
    '{"a": [1,2,3], "b": {"c": [4,5,[6,7,{"d": "e"}]]}}',
    "(1, 2)", "(1)", "(a)", "()", "[1, (2, 3)]", '{"t": (1, 2)}',
    '{"a": new Date()}', '{"a": undefined}', "{'a': ObjectId('x')}",
    '{"n": 1.0}', '{"n": 1.00}', '{"n": -0.0}', '{"n": 1e400}', '{"n": 99999999999999999999999}',
    '{"s": "multi\nline"}', "{'s': 'multi\nline'}",
    '{"prompt": "Output JSON: {\\"en\\": \\"{{#n1.text#}}\\"}"}',
    "```json\n{\"a\": 1},\n```", "```\n{\"a\": 1}\n```", "```{\"a\": 1}```", "```json\n[1, 2",
]


# Inputs with characters outside the Basic Multilingual Plane. Python strings are
# sequences of code points, so each of these is ONE character for the library:
#   A  U+1D400  MATHEMATICAL BOLD CAPITAL A   isalpha()  -> True
#   H  U+20000  CJK ideograph (Extension B)   isalpha()  -> True
#   D  U+1D7CF  MATHEMATICAL BOLD DIGIT ONE   isdigit()  -> True
#   E  U+1F600  GRINNING FACE                 isalpha() / isdigit() -> False
# They pin the code-point model wherever a per-character predicate decides the
# outcome: a number followed by a letter, a bare value, a bare key, lookahead
# after such a character. A UTF-16 port that walks surrogates one unit at a time
# answers all of these differently. Appended AFTER the seeds so that the case
# numbers (i) of the existing inputs do not move.
ASTRAL_A, ASTRAL_H, ASTRAL_D, ASTRAL_E = "\U0001d400", "\U00020000", "\U0001d7cf", "\U0001f600"
ASTRAL = [
    # a number followed by a non-BMP character
    f"[123{ASTRAL_A}]", f"[123{ASTRAL_H}]", f"[123{ASTRAL_D}]", f"[123{ASTRAL_E}]",
    '{"k": 1%s}' % ASTRAL_A, '{"k": 1%s}' % ASTRAL_H,
    f"[12{ASTRAL_D}x]", f"[1.5{ASTRAL_A}]", f"[-2{ASTRAL_A}]",
    # bare value positions
    f"[{ASTRAL_A}]", f"[{ASTRAL_H}]", f"[{ASTRAL_D}]", f"[{ASTRAL_E}]",
    '{"k": %s}' % ASTRAL_A, '{"k": %s}' % ASTRAL_H, '{"k": %s}' % ASTRAL_E,
    f"[{ASTRAL_A}{ASTRAL_H}]", f"[{ASTRAL_A}, {ASTRAL_H}]",
    # keys
    "{%s: 1}" % ASTRAL_A, "{%s: 1}" % ASTRAL_H, '{"%s": 1}' % ASTRAL_A, '{"%s": 1}' % ASTRAL_H,
    # inside strings (the last three: an escaped surrogate pair, a lone high and a lone low surrogate)
    '["%s", "%s", "%s", "%s"]' % (ASTRAL_A, ASTRAL_D, ASTRAL_E, ASTRAL_H),
    '{"e": "\\ud835\\udc00"}', '{"e": "\\ud835"}', '{"e": "\\ude00"}',
    # lookahead around a non-BMP character
    "{%s : 1}" % ASTRAL_A, "{%s:1,%s:2}" % (ASTRAL_A, ASTRAL_H), "{%s:1 %s x}" % (ASTRAL_A, ASTRAL_H),
    '{"k": %s' % ASTRAL_A, f"[{ASTRAL_A},", f"[{ASTRAL_A}", f"[{ASTRAL_E}", '{"' + ASTRAL_A, '"' + ASTRAL_A,
    f"[{ASTRAL_A} ",
    # top level
    "123" + ASTRAL_A, ASTRAL_A, ASTRAL_E, ASTRAL_A + ' {"a": 1}', '{"a": 1} ' + ASTRAL_H,
    '```json\n{"k": "%s"}\n```' % ASTRAL_E, '{"k": "\\u00e9%s"}' % ASTRAL_E,
    f"[{ASTRAL_A}\n{ASTRAL_H}]", '{"k": %s\\n}' % ASTRAL_A,
]


def main():
    pkg_parent, tests_dir, out_path = sys.argv[1], sys.argv[2], sys.argv[3]
    sys.path.insert(0, pkg_parent)
    import json_repair  # the ORIGINAL library at the pinned version

    if getattr(json_repair, "__file__", "") and not json_repair.__file__.startswith(pkg_parent):
        raise SystemExit("imported json_repair from an unexpected location: " + json_repair.__file__)

    inputs = []
    seen = set()

    def add(value):
        if value not in seen:
            seen.add(value)
            inputs.append(value)

    for value in constants_from_tests(tests_dir):
        add(value)
    for value in file_inputs(tests_dir):
        add(value)
    for value in HANDCRAFTED:
        add(value)
    for seed in SEEDS:
        add(seed)
        for cut in range(1, len(seed)):
            add(seed[:cut])
    for value in ASTRAL:
        add(value)

    records = []
    errors = 0
    unserializable = 0
    for index, text in enumerate(inputs):
        record = {"i": index, "input": text}
        try:
            result = json_repair.loads(text)
        except BaseException as exc:  # the library may raise anything; record the class
            record["error"] = type(exc).__name__
            errors += 1
            records.append(record)
            continue
        record["shape"] = shape(result)
        try:
            record["output"] = json.dumps(result, ensure_ascii=True, allow_nan=True)
        except (TypeError, ValueError) as exc:
            record["output_error"] = type(exc).__name__
            unserializable += 1
        records.append(record)

    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    with open(out_path, "w", encoding="utf-8") as handle:
        json.dump(records, handle, ensure_ascii=True)
    print(
        f"cases={len(records)} raised={errors} unserializable={unserializable} "
        f"bytes={os.path.getsize(out_path)} library={os.path.dirname(json_repair.__file__)}"
    )


if __name__ == "__main__":
    main()
