"""Differential fuzz test for the Java port of json-repair 0.60.1.

Generates random inputs, feeds the SAME inputs to the ORIGINAL Python library
and to the Java port (through ``FuzzRunner``), and compares the results.
Inputs the port cannot handle yet (its parser raises
``UnsupportedOperationException``) are counted separately as ``not_ported``
and never count as mismatches.

Usage (isolated mode; paths are passed as arguments, nothing is imported
from the current directory). Run from the ``spring-ai-alibaba-admin/`` directory
of the repository, AFTER compiling the module with::

    mvn -o -pl :spring-ai-alibaba-admin-generator-core test-compile

then::

    python3 -I spring-ai-alibaba-admin-generator/generator-core/tools/fuzz_json_repair.py \\
        /tmp/claude-deps/json-repair-0.60.1 <iterations> <seed> <work dir>

argv[1]  directory that CONTAINS the ``json_repair`` package (the original 0.60.1)
argv[2]  number of inputs to generate
argv[3]  random seed (same seed => same inputs)
argv[4]  work directory: inputs.jsonl, port_outputs.tsv, mismatches.txt

The Java side is run with ``java`` directly (NOT the Maven exec plugin: the
module's pom does not declare it). Classpath = the module's target/classes,
target/test-classes and the three Jackson 2.17.3 jars from the local Maven
repository (~/.m2/repository/com/fasterxml/jackson/core/<artifact>/2.17.3/):

    java -cp "<module>/target/classes:<module>/target/test-classes:\\
$jackson/jackson-databind/2.17.3/jackson-databind-2.17.3.jar:\\
$jackson/jackson-core/2.17.3/jackson-core-2.17.3.jar:\\
$jackson/jackson-annotations/2.17.3/jackson-annotations-2.17.3.jar" \\
        com.alibaba.cloud.ai.studio.generator.jsonrepair.FuzzRunner <inputs.jsonl> <outputs.tsv>

Exit code: 0 when there are no mismatches, 1 otherwise.
"""

import json
import math
import os
import random
import subprocess
import sys

NOT_PORTED = "E\tUnsupportedOperationException"
MAX_MISMATCH_LINES = 50
# Generation modes, chosen per input by ``rng.random()`` in this order. The
# ratios are measured: they make array-shaped inputs (and floats inside them)
# the majority of the results while keeping the other two kinds of input.
GOLDEN_RATIO = 0.08  # one input from the golden corpus, truncated or concatenated
RANDOM_RATIO = 0.15  # random concatenation from the character pool
NUMERIC_RATIO = 0.55  # numeric fragments inside an array / parentheses
# the remaining 22%: numeric fragments + fragments that need string parsing
MAX_RANDOM_LENGTH = 40
MAX_FRAGMENTS = 5

# Fragments of the container-shaped inputs. The numeric ones exercise the
# number parser (ints, floats, exponents, underscores, big numbers, -0.0); the
# others are literals the original library parses from strings.
NUMERIC_FRAGMENTS = ["1", "-2", "0", "3.5", "-0.25", "1e3", "1.5E-2", ".5", "5.", "1_000", "2147483648", "99999999999999999999999", "007", "1,5", "-0.0"]
STRING_FRAGMENTS = ["NaN", "Infinity", "-Infinity", "true", "false", "null", "12abc", "0x10", '"q"', "'s'", "e"]
# (left, right) wrapper around the fragments.
WRAPPERS = [("[", "]"), ("[", ""), ("[", ","), ("[", ",]"), ("(", ")"), ("(", ""), ("[[", "]]"), ("[[]]", ""), ("[[]", "")]
SEPARATORS = [", ", ",", " ", ",,", " , ", ",\n", ",\t"]

# module directory relative to this script: <module>/tools/fuzz_json_repair.py
MODULE_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
GOLDEN_JSON = os.path.join(MODULE_DIR, "src", "test", "resources", "jsonrepair", "golden.json")
JACKSON_REPO = os.path.join(os.path.expanduser("~"), ".m2", "repository", "com", "fasterxml", "jackson", "core")
JACKSON_VERSION = "2.17.3"

# Character pool. Multi-character fragments (comments, escape sequences) take
# part in concatenation as a whole and are never split into single characters.
STRUCTURE = list("{}[],:")
QUOTES = ['"', "'", "“", "”"]
ESCAPES = ["\\", "\\n", "\\t", "\\u"]
COMMENTS = ["#", "//", "/*", "*/"]
WHITESPACE = [" ", "\n", "\t", " ", " "]
ALNUM = [chr(c) for c in range(ord("0"), ord("9") + 1)]
ALNUM += [chr(c) for c in range(ord("a"), ord("z") + 1)]
ALNUM += [chr(c) for c in range(ord("A"), ord("Z") + 1)]
ALNUM += ["-", ".", "e", "E", "+", "_", "/"]
BMP_NON_ASCII = ["é", "中", "¹", "²", "٣"]
NON_BMP = ["\U0001d400", "\U0001d7cf", "\U00020000", "\U0001f600"]
CONTROL = ["\u0000", "\u001f"]
CATEGORIES = [
    ("structure", STRUCTURE),
    ("quotes", QUOTES),
    ("escapes", ESCAPES),
    ("comments", COMMENTS),
    ("whitespace", WHITESPACE),
    ("alnum", ALNUM),
    ("bmp_non_ascii", BMP_NON_ASCII),
    ("non_bmp", NON_BMP),
    ("control", CONTROL),
]
# every fragment of every category, with the categories of equal weight so
# that no category drowns in the 62 alphanumerics
POOL = [fragment for _, fragments in CATEGORIES for fragment in fragments]
CATEGORY_OF = {fragment: name for name, fragments in CATEGORIES for fragment in fragments}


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


def canonical(value):
    """Normalised form for comparison.

    NaN == NaN and same-sign infinities compare equal; int and float, bool and
    int never do (Python's ``==`` would equate ``1`` with ``1.0`` and ``True``
    with ``1`` even inside containers). Tuples (the original library returns
    them for parenthesised input) are normalised to lists. The sign of a float
    is part of the comparison: Python's ``==`` would equate ``-0.0`` with
    ``0.0``.
    """
    if isinstance(value, bool):
        return ("bool", value)
    if isinstance(value, int):
        return ("int", value)
    if isinstance(value, float):
        if math.isnan(value):
            return ("float", "nan")
        return ("float", value, math.copysign(1.0, value))
    if isinstance(value, str):
        return ("str", value)
    if value is None:
        return ("null",)
    if isinstance(value, dict):
        return ("dict", tuple((canonical(k), canonical(v)) for k, v in value.items()))
    if isinstance(value, (list, tuple)):
        return ("list", tuple(canonical(v) for v in value))
    return ("other", type(value).__name__, repr(value))


def load_golden_inputs():
    with open(GOLDEN_JSON, encoding="utf-8") as handle:
        return [record["input"] for record in json.load(handle)]


def generate(rng, count, golden):
    """Generate ``count`` inputs with the dedicated generator ``rng``."""
    inputs = []
    for _ in range(count):
        roll = rng.random()
        if roll < GOLDEN_RATIO:
            text = rng.choice(golden)
            if rng.random() < 0.5:
                # truncate at a random length (never the full text)
                text = text[: rng.randrange(len(text))] if len(text) > 1 else text
            else:
                other = rng.choice(golden)
                text = text + other
            inputs.append(text)
        elif roll < GOLDEN_RATIO + RANDOM_RATIO:
            length = rng.randint(0, MAX_RANDOM_LENGTH)
            inputs.append("".join(rng.choice(POOL) for _ in range(length)))
        else:
            fragments = NUMERIC_FRAGMENTS if roll < GOLDEN_RATIO + RANDOM_RATIO + NUMERIC_RATIO else NUMERIC_FRAGMENTS + STRING_FRAGMENTS
            inputs.append(container_input(rng, fragments))
    return inputs


def container_input(rng, fragments):
    """0 to MAX_FRAGMENTS fragments joined by random separators, wrapped in a random pair of brackets."""
    count = rng.randint(0, MAX_FRAGMENTS)
    left, right = rng.choice(WRAPPERS)
    return left + rng.choice(SEPARATORS).join(rng.choice(fragments) for _ in range(count)) + right


def check_categories(inputs):
    """Every category of the character pool must really occur in the inputs."""
    text = "\x00".join(inputs)
    missing = [name for name, fragments in CATEGORIES if not any(fragment in text for fragment in fragments)]
    if missing:
        raise SystemExit("character pool categories never generated: " + ", ".join(missing))


def run_original(pkg_dir, inputs):
    sys.path.insert(0, pkg_dir)
    import json_repair  # the ORIGINAL library at the pinned version

    if getattr(json_repair, "__file__", "") and not json_repair.__file__.startswith(pkg_dir):
        raise SystemExit("imported json_repair from an unexpected location: " + json_repair.__file__)

    results = []
    for text in inputs:
        try:
            value = json_repair.loads(text, skip_json_loads=True)
            results.append(("V", shape(value), value))
        except BaseException as exc:  # noqa: BLE001 - the library may raise anything; record the class
            results.append(("E", type(exc).__name__, None))
    return results


def run_port(expected_lines, inputs_path, outputs_path):
    """Run ``FuzzRunner`` and parse its output; the line count must match the input."""
    classpath = os.pathsep.join(
        [
            os.path.join(MODULE_DIR, "target", "classes"),
            os.path.join(MODULE_DIR, "target", "test-classes"),
        ]
        + [
            os.path.join(JACKSON_REPO, artifact, JACKSON_VERSION, f"{artifact}-{JACKSON_VERSION}.jar")
            for artifact in ("jackson-databind", "jackson-core", "jackson-annotations")
        ]
    )
    for element in classpath.split(os.pathsep):
        if not os.path.exists(element):
            raise SystemExit("classpath element missing (compile the module first?): " + element)
    subprocess.run(
        ["java", "-cp", classpath, "com.alibaba.cloud.ai.studio.generator.jsonrepair.FuzzRunner", inputs_path, outputs_path],
        check=True,
    )
    with open(outputs_path, encoding="utf-8") as handle:
        lines = [line.rstrip("\n") for line in handle]
    if len(lines) != expected_lines:
        raise SystemExit(f"port output has {len(lines)} lines, expected {expected_lines}")
    results = []
    for line in lines:
        if line.startswith("E\t"):
            # E<TAB>simple class name of the outermost exception
            results.append(("E", line[2:], None))
            continue
        parts = line.split("\t", 2)
        if len(parts) != 3 or parts[0] != "V":
            raise SystemExit("malformed port output line: " + repr(line))
        results.append(("V", parts[1], json.loads(parts[2])))
    return results


def compare(inputs, original, port):
    not_ported = 0
    both_raised = 0
    mismatches = []
    for text, (o_kind, o_shape, o_value), (p_kind, p_shape, p_value) in zip(inputs, original, port):
        if p_kind == "E" and p_shape == "UnsupportedOperationException":
            not_ported += 1
            continue
        if p_kind == "E":
            if o_kind == "V":
                mismatches.append((text, "port raised, original returned a value", (o_kind, o_shape, o_value), (p_kind, p_shape)))
            else:
                both_raised += 1
            continue
        if o_kind == "E":
            mismatches.append((text, "original raised, port returned a value", (o_kind, o_shape), (p_kind, p_shape, p_value)))
            continue
        if o_shape != p_shape:
            mismatches.append((text, "type signature differs", (o_kind, o_shape, o_value), (p_kind, p_shape, p_value)))
            continue
        if canonical(o_value) != canonical(p_value):
            mismatches.append((text, "value differs", (o_kind, o_shape, o_value), (p_kind, p_shape, p_value)))
    return not_ported, both_raised, mismatches


def describe(result):
    kind, sig, value = result
    if kind == "E":
        return f"E {sig}"
    return f"V {sig} {json.dumps(value, ensure_ascii=True)}"


def main():
    if len(sys.argv) != 5:
        raise SystemExit(__doc__.strip().split("\n\n")[0])
    pkg_dir, iterations, seed, work_dir = sys.argv[1], int(sys.argv[2]), int(sys.argv[3]), sys.argv[4]
    os.makedirs(work_dir, exist_ok=True)

    rng = random.Random(seed)
    golden = load_golden_inputs()
    inputs = generate(rng, iterations, golden)
    check_categories(inputs)

    seen = set()
    unique = []
    for text in inputs:
        if text not in seen:
            seen.add(text)
            unique.append(text)

    inputs_path = os.path.join(work_dir, "inputs.jsonl")
    with open(inputs_path, "w", encoding="utf-8") as handle:
        for text in unique:
            handle.write(json.dumps(text, ensure_ascii=True) + "\n")

    original = run_original(pkg_dir, unique)
    port = run_port(len(unique), inputs_path, os.path.join(work_dir, "port_outputs.tsv"))
    not_ported, both_raised, mismatches = compare(unique, original, port)

    with open(os.path.join(work_dir, "mismatches.txt"), "w", encoding="utf-8") as handle:
        for text, kind, o_result, p_result in mismatches[:MAX_MISMATCH_LINES]:
            handle.write(f"{kind}\n  input:     {text!r}\n  original:  {describe(o_result)}\n  port:      {describe(p_result)}\n")

    print(
        f"generated={iterations} unique={len(unique)} not_ported={not_ported} "
        f"both_raised={both_raised} mismatches={len(mismatches)}"
    )
    sys.exit(0 if not mismatches else 1)


if __name__ == "__main__":
    main()
