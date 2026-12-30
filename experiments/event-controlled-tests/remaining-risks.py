#!/usr/bin/env python3
"""Reproduce remaining scheduling risks by changing fixtures only. Restores every file.
These are expected failures, NOT repaired cases. Run without other builds/edits.
"""
from pathlib import Path
import subprocess
root = Path(__file__).resolve().parents[2]
logs = root / 'build/deep-delay'; logs.mkdir(parents=True, exist_ok=True)
cases = [
    ('reader-descheduled', 'http-netty/test/Http2Test.kt',
     '            delay(200.milliseconds)\n            if (it < 2)',
     '            delay(800.milliseconds) // Audit: reader was descheduled beyond the idle limit.\n            if (it < 2)',
     'http.netty.Http2Test.a slow handler and a slow reader are not idle'),

]
for name, filename, old, new, test in cases:
    p = root / filename; original = p.read_text()
    assert original.count(old) == 1, (name, original.count(old))
    path = logs / f'risk-{name}.log'
    try:
        p.write_text(original.replace(old, new))
        with path.open('w') as log:
            result = subprocess.run(['./kotlin', 'test', '-m', 'http-netty', '-p', 'jvm', '--include-test', test], cwd=root, stdout=log, stderr=subprocess.STDOUT)
        text = path.read_text()
        assert result.returncode != 0 and '1 tests failed' in text and 'EOFException' in text, path
        print(f'{name}: executed test FAILED under the fixture schedule; {path.relative_to(root)}', flush=True)
    finally:
        p.write_text(original)
