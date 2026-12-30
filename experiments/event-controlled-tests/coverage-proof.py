#!/usr/bin/env python3
"""Check that the existing after-answer assertion actually observes an answer."""
from pathlib import Path
import subprocess, sys
root = Path(__file__).resolve().parents[2]
mode = sys.argv[1]
assert mode in ('before', 'after')
p = root / 'http-netty/test/EarlyAnswerTest.kt'
original = p.read_text()
subject = subprocess.check_output(['git', 'show', '39a2832:http-netty/test/EarlyAnswerTest.kt'], cwd=root, text=True) if mode == 'before' else original
name = 'a stream of the request that fails after the whole answer fails the call'
a = subject.index('    fun `' + name + '`()')
b = subject.index('\n    @Test', a)
part = subject[a:b]
part = part.replace('() {', '() {\n        val answered = java.util.concurrent.atomic.AtomicBoolean(false)', 1)
part = part.replace('socket.head(); socket.say(answer);', 'socket.head(); Thread.sleep(2000); socket.say(answer); answered.set(true);')
i = part.rfind('    }')
part = part[:i] + '        assertTrue(answered.get(), "Original exception assertion passed without the server answering")\n' + part[i:]
logs = root / 'build/scheduling-proofs'; logs.mkdir(parents=True, exist_ok=True)
try:
 p.write_text(subject[:a] + part + subject[b:])
 with (logs / f'{mode}-after-answer.log').open('w') as log:
  result = subprocess.run(['./kotlin', 'test', '-m', 'http-netty', '-p', 'jvm', '--include-test', 'http.netty.EarlyAnswerTest.' + name], cwd=root, stdout=log, stderr=subprocess.STDOUT)
 text = (logs / f'{mode}-after-answer.log').read_text()
 assert ('[         1 tests failed' if mode == 'before' else '[         1 tests successful') in text
 assert (result.returncode != 0) == (mode == 'before')
 if mode == 'before': assert 'Original exception assertion passed without the server answering' in text
 print(f'{mode} after-answer: {"coverage gap demonstrated" if mode == "before" else "response observed before failure"}', flush=True)
finally:
 p.write_text(original)
