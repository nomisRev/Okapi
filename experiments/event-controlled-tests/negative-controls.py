#!/usr/bin/env python3
"""Mutate only test code in the prototype worktree and restore it even when the test fails."""
from pathlib import Path
import subprocess

root = Path(__file__).resolve().parents[2]
logs = root / 'build/event-controls'
logs.mkdir(parents=True, exist_ok=True)
cases = [
    ('early-upload-failure', 'http-netty/test/EventControlledTest.kt',
     '                        responseStarted.await()',
     '                        // Negative control: fail before the response is observed.',
     'upload failure happens after the response block begins'),
]
for name, filename, old, new, test in cases:
    path = root / filename
    original = path.read_text()
    assert original.count(old) == 1, (name, 'source changed')
    try:
        path.write_text(original.replace(old, new))
        with (logs / f'{name}.log').open('w') as log:
            result = subprocess.run(['./kotlin', 'test', '-m', 'http-netty', '-p', 'jvm',
                '--include-test', f'http.netty.EventControlledTest.{test}'], cwd=root,
                stdout=log, stderr=subprocess.STDOUT)
        output = (logs / f'{name}.log').read_text()
        # A compiler/tool failure does not count as detecting the mutation.
        assert result.returncode != 0 and '[         1 tests failed' in output, (name, result.returncode, str(logs / f'{name}.log'))
        print(f'{name}: detected (one executed test failed)', flush=True)
    finally:
        path.write_text(original)
