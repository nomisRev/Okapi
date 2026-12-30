#!/usr/bin/env python3
"""Inject slow scheduling only in fixtures. Restore the original sources after every run."""
from pathlib import Path
import subprocess, sys
root = Path(__file__).resolve().parents[2]
logs = root / 'build/scheduling-proofs'
logs.mkdir(parents=True, exist_ok=True)
mode = sys.argv[1] if len(sys.argv) > 1 else 'before'
assert mode in ('before', 'after')
cases = [
 ('handler-dispatch', 'http-netty/test/Http2Test.kt',
  'context = CoroutineExceptionHandler { _, _ -> }, h2c = true',
  'context = CoroutineExceptionHandler { _, _ -> } + DelayedStart(), h2c = true',
  'http.netty.Http2Test.a connection that ends cancels a handler whose upload waits unread'),
 ('shutdown-controller', 'http-netty/test/NettyServerTest.kt',
  '            first.await()\n            answer',
  '            first.await()\n            delay(700.milliseconds) // Audit: controller was descheduled.\n            answer',
  'http.netty.NettyServerTest.a request that waits behind one answered while the server stops is not taken'),
]
for name, filename, old, new, test in cases:
 path = root / filename
 original = path.read_text()
 subject = subprocess.check_output(['git', 'show', '39a2832:' + filename], cwd=root, text=True) if mode == 'before' else original
 assert subject.count(old) == 1, (name, 'fixture changed')
 try:
  path.write_text(subject.replace(old, new))
  logfile = logs / f'{mode}-{name}.log'
  with logfile.open('w') as log:
   result = subprocess.run(['./kotlin', 'test', '-m', 'http-netty', '-p', 'jvm', '--include-test', test], cwd=root, stdout=log, stderr=subprocess.STDOUT)
  text = logfile.read_text()
  expected = '[         1 tests failed' if mode == 'before' else '[         1 tests successful'
  assert expected in text and ((result.returncode != 0) == (mode == 'before')), (name, result.returncode, str(logfile))
  print(f'{mode} {name}: {"FAILED as predicted" if mode == "before" else "PASSED under identical scheduling"}', flush=True)
 finally:
  path.write_text(original)
