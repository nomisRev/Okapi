#!/usr/bin/env python3
"""Expose the old after-response false pass; then test a response-gated probe.
Run without another build or edit in this worktree. Only test files are changed.
"""
from pathlib import Path
import subprocess

root = Path(__file__).resolve().parents[2]
p = root / 'http-engine-tests/src/EngineContract.kt'
f = root / 'http-netty/test/NettyEngineTest.kt'
original, fixture = p.read_text(), f.read_text()
baseline = subprocess.check_output(['git', 'show', 'baee9ed:http-engine-tests/src/EngineContract.kt'], cwd=root, text=True)
name = 'a request whose stream fails after its response began fails the response with its exception'

def method(source):
    start = source.index('    fun `' + name + '`()') if '    fun `' + name + '`()' in source else source.index('    open fun `' + name + '`()')
    end = source.index('\n    }', start) + 6
    return start, end

a, b = method(original)
x, y = method(baseline)
old = baseline[x:y].replace('    fun `', '    open fun `', 1)
logs = root / 'build/deep-delay'; logs.mkdir(parents=True, exist_ok=True)
try:
    # The probe intentionally runs the unsupported case, which the repaired fixture now declares explicitly.
    f.write_text(fixture.replace('    override fun `' + name + '`() = Unit\n', ''))
    for mode in ['observation', 'gated']:
        part = old.replace('= live {', '= live { withTimeout(5.seconds) {\n        val observed = CompletableDeferred<Unit>()', 1)
        body = 'Content(flow { emit("first".encodeToByteString()); ' + ('observed.await()' if mode == 'gated' else 'delay(200.milliseconds)') + '; error("the stream of the request broke") })'
        part = part.replace('body = broken()', 'body = ' + body)
        part = part.replace('{ response -> response.body.toByteString() }', '{ response -> observed.complete(Unit); response.body.toByteString() }')
        part = part.replace('            assertEquals("the stream of the request broke", failure.message)', '            assertEquals("the stream of the request broke", failure.message)\n            assertTrue(observed.isCompleted, "The old exception assertion passed without observing a response")')
        part += ' }'
        p.write_text(original[:a] + part + original[b:])
        for suite in ['NettyEngineTest', 'NettyHttp2Test']:
            path = logs / f'duplex-{mode}-{suite}.log'
            with path.open('w') as log:
                result = subprocess.run(['./kotlin', 'test', '-m', 'http-netty', '-p', 'jvm', '--include-test', f'http.netty.{suite}.{name}'], cwd=root, stdout=log, stderr=subprocess.STDOUT)
            text = path.read_text()
            expected = 0 if suite == 'NettyEngineTest' else 1
            assert result.returncode == expected and ('1 tests successful' if expected == 0 else '1 tests failed') in text, path
            if expected:
                assert ('without observing a response' if mode == 'observation' else 'Timed out waiting for 5000 ms') in text, path
            print(f'{mode} {suite}: expected exit {expected}; {path.relative_to(root)}', flush=True)
finally:
    p.write_text(original)
    f.write_text(fixture)
