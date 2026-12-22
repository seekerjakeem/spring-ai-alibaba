"""List the upstream test functions that this port can carry over, and why the others cannot.

The port implements only the `loads()` path: no schema, no strict mode, no stream-stable mode,
no repair log, no file input, no custom dump arguments. A function is NOT portable if its own body
uses one of those, or uses a construct the port does not have (the file wrapper, monkeypatch,
a subprocess). Everything else is portable -- including functions that pass `skip_json_loads`, which
the port exposes as `JsonRepair.loads(x, true)`.

Usage (paths are arguments; nothing is imported from the current directory):

    python3 -I tools/upstream_test_inventory.py docs/reference/json-repair-0.60.1/tests

Prints a "name<TAB>line<TAB>function" table after a two-line summary.
"""
import ast, os, sys, collections

D = sys.argv[1]
TESTS = ('test_json_repair.py', 'test_parse_string.py', 'test_parse_object.py',
         'test_parse_array.py', 'test_parse_comment.py', 'test_parse_number.py')
# 移植提供 loads(x, true)（跳过严格解析的快路径），所以 skip_json_loads 不是排除理由
BAD_KW = {'logging', 'schema', 'schema_repair_mode', 'stream_stable', 'ensure_ascii',
          'json_fd', 'chunk_length', 'strict'}
BAD_TOK = ('StringFileWrapper', 'monkeypatch', 'subprocess', 'tmp_path')
CALLS = {'repair_json', 'loads', 'loads_repair'}

portable, blocked = [], []
for name in TESTS:
    src = open(os.path.join(D, name), encoding='utf-8').read()
    tree = ast.parse(src)
    for fn in [x for x in tree.body if isinstance(x, ast.FunctionDef) and x.name.startswith('test')]:
        seg = ast.get_source_segment(src, fn)
        kws = set()
        for n in ast.walk(fn):
            if isinstance(n, ast.Call) and (getattr(n.func, 'id', None) or getattr(n.func, 'attr', None)) in CALLS:
                kws |= {k.arg for k in n.keywords}
        hit_kw = sorted(kws & BAD_KW)
        hit_tok = [t for t in BAD_TOK if t in seg]
        if hit_kw or hit_tok:
            blocked.append((name, fn.lineno, fn.name, ','.join(hit_kw + hit_tok)))
        else:
            portable.append((name, fn.lineno, fn.name))
print(f'portable {len(portable)} / blocked {len(blocked)} / total {len(portable) + len(blocked)}')
print('per file:', dict(collections.Counter(n for n, _, _ in portable)))
print()
for n, line, fn in portable:
    print(f'{n}\t{line}\t{fn}')
