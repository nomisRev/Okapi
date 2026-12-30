#!/usr/bin/env python3
"""Late first handler: old short second response assumption fails; closure test still passes."""
from pathlib import Path
import subprocess, sys
root = Path(__file__).resolve().parents[2]
mode = sys.argv[1] if len(sys.argv) > 1 else 'before'
assert mode in ['before', 'after']
p = root / 'http-netty/test/Http2Test.kt'
original = p.read_text()
name = 'a client that reads nothing of its connection loses it'
def span(source):
    a = source.index('    fun `' + name + '`()')
    return a, source.index('\n    @Test', a)
subject = original
if mode == 'before':
    baseline = subprocess.check_output(['git', 'show', 'baee9ed:http-netty/test/Http2Test.kt'], cwd=root, text=True)
    a, b = span(original); x, y = span(baseline)
    subject = original[:a] + baseline[x:y] + original[b:]
old = 'context = CoroutineExceptionHandler { _, _ -> }, h2c = true'
assert subject.count(old) == 1
logs = root / 'build/deep-delay'; logs.mkdir(parents=True, exist_ok=True)
path = logs / f'connection-{mode}.log'
try:
    p.write_text(subject.replace(old, 'context = CoroutineExceptionHandler { _, _ -> } + DelayedStart(), h2c = true'))
    with path.open('w') as log:
        result = subprocess.run(['./kotlin', 'test', '-m', 'http-netty', '-p', 'jvm', '--include-test', 'http.netty.Http2Test.' + name], cwd=root, stdout=log, stderr=subprocess.STDOUT)
    text = path.read_text()
    expected = '1 tests failed' if mode == 'before' else '1 tests successful'
    assert expected in text and ((result.returncode != 0) == (mode == 'before')), path
    if mode == 'before': assert 'AssertionFailedError' in text and 'on 3' in text, path
    print(f'{mode} connection: expected {expected}; {path.relative_to(root)}', flush=True)
finally:
    p.write_text(original)
