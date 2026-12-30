#!/usr/bin/env python3
"""Delay write-promise completion after bytes arrive. Test-only before/after cleanup proof."""
from pathlib import Path
import subprocess, sys
root = Path(__file__).resolve().parents[2]
mode = sys.argv[1] if len(sys.argv) > 1 else 'before'
assert mode in ['before', 'after']
p = root / 'http-engine-tests/src/EngineContract.kt'
f = root / 'http-netty/test/NettyEngineTest.kt'
original, fixture = p.read_text(), f.read_text()
name = 'a request body that is collected after its response was sent fails'
def span(source):
    a = source.index('    fun `' + name + '`()')
    return a, source.index('\n    @Test', a)
subject = original
if mode == 'before':
    baseline = subprocess.check_output(['git', 'show', 'baee9ed:http-engine-tests/src/EngineContract.kt'], cwd=root, text=True)
    a, b = span(original); x, y = span(baseline)
    subject = original[:a] + baseline[x:y] + original[b:]
old = '            val server = nettyServer(handler, host = "127.0.0.1", context = context)'
new = '''            val server = nettyServer(handler, host = "127.0.0.1", context = context, pipeline = {
                addBefore("http", "delay-write-completion", object : io.netty.channel.ChannelDuplexHandler() {
                    override fun write(ctx: io.netty.channel.ChannelHandlerContext, msg: Any, promise: io.netty.channel.ChannelPromise) {
                        if (msg !is io.netty.handler.codec.http.LastHttpContent) { ctx.write(msg, promise); return }
                        val sent = ctx.newPromise()
                        sent.addListener { result ->
                            ctx.executor().schedule({
                                if (result.isSuccess) promise.trySuccess() else promise.tryFailure(result.cause())
                            }, 750, java.util.concurrent.TimeUnit.MILLISECONDS)
                        }
                        ctx.write(msg, sent)
                    }
                })
            })'''
assert fixture.count(old) == 1
logs = root / 'build/deep-delay'; logs.mkdir(parents=True, exist_ok=True)
path = logs / f'cleanup-{mode}.log'
try:
    p.write_text(subject); f.write_text(fixture.replace(old, new))
    with path.open('w') as log:
        result = subprocess.run(['./kotlin', 'test', '-m', 'http-netty', '-p', 'jvm', '--include-test', 'http.netty.NettyEngineTest.' + name], cwd=root, stdout=log, stderr=subprocess.STDOUT)
    text = path.read_text()
    expected = '1 tests failed' if mode == 'before' else '1 tests successful'
    assert expected in text and ((result.returncode != 0) == (mode == 'before')), path
    print(f'{mode} cleanup: expected {expected}; {path.relative_to(root)}', flush=True)
finally:
    p.write_text(original); f.write_text(fixture)
