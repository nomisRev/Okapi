#!/usr/bin/env python3
"""Fail early with Chrome's real diagnostics, before the JVM/browser suites."""
import os
import subprocess
import tempfile

with tempfile.TemporaryDirectory(prefix='okapi-chrome-') as profile:
    result = subprocess.run([
        os.environ['CHROME_BIN'], '--headless=new', '--disable-gpu',
        '--no-first-run', '--no-default-browser-check',
        '--user-data-dir=' + profile, '--dump-dom',
        'data:text/html,<pre id="out">okapi-browser-ready</pre>',
    ], capture_output=True, text=True, timeout=30)
    if result.returncode or '<pre id="out">okapi-browser-ready</pre>' not in result.stdout:
        print(result.stdout)
        print(result.stderr)
        raise SystemExit('Chrome smoke test failed (exit ' + str(result.returncode) + ')')
    print('Chrome rendered the smoke-test page with its sandbox enabled.')
