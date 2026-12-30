#!/usr/bin/env python3
"""Run only in the prototype worktree. Restore each mutation even when a test fails."""
from pathlib import Path
import subprocess

root = Path(__file__).resolve().parents[2]
logs = root / 'build/event-controls'
logs.mkdir(parents=True, exist_ok=True)
cases = [
    ('closed-reservation', 'http-netty/src/Client.kt',
     '            if (gone || !ctx.channel().isActive) return false',
     '            // Negative control: reserve even after closure.',
     'closure is observed before the first HTTP2 reservation'),
    ('early-upload-failure', 'http-netty/test/EventControlledTest.kt',
     '                        responseStarted.await()',
     '                        // Negative control: fail before the response is observed.',
     'upload failure happens after the response block begins'),
    ('cancel-before-grace', 'http-netty/src/Server.kt',
     '        stopping.set(true)\n        acceptor.close().done()',
     '        stopping.set(true)\n        exchanges.cancel() // Negative control: do not grant grace.\n        acceptor.close().done()',
     'shutdown starts while a handler is held and lets it finish'),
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
