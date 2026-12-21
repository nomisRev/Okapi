// The Worker. The `.mjs` that the toolchain writes cannot be its entry: it reads the `.wasm` from a file (Node, Deno)
// or fetches it (a browser), and a Worker can do neither. Here the module arrives compiled, as an import, and is
// instantiated with the imports that the toolchain wrote. Build first: ./kotlin build -m cloudflare-worker -v release
import module from '../../../build/tasks/_cloudflare-worker_buildWasmJsAppWasmJsRelease/cloudflare-worker.wasm';
import { importObject } from '../../../build/tasks/_cloudflare-worker_buildWasmJsAppWasmJsRelease/cloudflare-worker.import-object.mjs';
// The bindings, without a request: Cloudflare gives them to the module too (issue 9).
import { env as bindings } from 'cloudflare:workers';

// For the probes of issue 9: what Kotlin's dispatcher asks the runtime for, and two ways to change it.
//   timers = 'as-is' | 'same-turn': a `setTimeout(…, 0)`, which is how the dispatcher goes on after 16 steps, runs as a microtask.
//   dispatcher = 'default' | 'same-turn' | 'of-request': the exchanges run on `Dispatchers.Default`, on `SameTurn` or on an
//   `OfRequest` each (probes.kt). keep = '0' | '1' | '2' | '3': with `of-request`, what keeps a request from being called
//   hung: nothing, a timer, a beat with which requests unwind the dropped ones, or that beat alone (`ofRequest` in probes.kt).
const probe = { timers: 'as-is', dispatcher: 'default', keep: '0', zeroSet: 0, zeroRan: 0, nextTick: 0, nextTickRan: 0, aborted: [] };
const setTimeoutOfTheRuntime = globalThis.setTimeout;
globalThis.setTimeout = (step, ms, ...rest) => {
  if (ms !== 0) return setTimeoutOfTheRuntime(step, ms, ...rest);
  probe.zeroSet++;
  const run = () => { probe.zeroRan++; step(...rest); };
  if (probe.timers === 'same-turn') { queueMicrotask(run); return 0; }
  return setTimeoutOfTheRuntime(run, 0);
};
const nextTickOfTheRuntime = process.nextTick.bind(process);
process.nextTick = (step, ...rest) => { probe.nextTick++; nextTickOfTheRuntime(() => { probe.nextTickRan++; step(...rest); }); };

let instance;
function start() {
  instance = new WebAssembly.Instance(module, importObject);
  instance.exports._start();
}
start();
console.log('bindings when the module loads: GREETING=' + bindings.GREETING);

export default {
  fetch(request, env, ctx) {
    const url = new URL(request.url), path = url.pathname;
    // `/js/…` is answered here: the state of the probes, and a new instance of the module, which is a new Kotlin runtime.
    if (path === '/js/state') return Response.json(probe);
    if (path === '/js/fresh') {
      Object.assign(probe, { timers: url.searchParams.get('timers') ?? 'as-is', dispatcher: url.searchParams.get('dispatcher') ?? 'default', keep: url.searchParams.get('keep') ?? '0', zeroSet: 0, zeroRan: 0, nextTick: 0, nextTickRan: 0, aborted: [] });
      start();
      return Response.json(probe);
    }
    // What a Kotlin runtime per request would cost: `n` new instances, each started and asked for `/health`.
    if (path === '/js/instances') {
      const n = Number(url.searchParams.get('n') ?? 0), serve = url.searchParams.get('serve') === '1';
      return (async () => {
        let answered = 0;
        for (let i = 0; i < n; i++) {
          const one = new WebAssembly.Instance(module, importObject);
          one.exports._start();
          if (serve) answered += (await (await one.exports.serve(new Request(url.origin + '/health'))).text()).length;
        }
        return Response.json({ n, answered });
      })();
    }
    request.signal.addEventListener('abort', () => probe.aborted.push(path));
    // `/notes` and `/greeting` are the prototype of issue 9, with `env` and `ctx`. The rest are the probes of main.kt and probes.kt.
    if (path.startsWith('/notes') || path === '/greeting') return instance.exports.serveWorker(request, env, ctx);
    const probes = path.startsWith('/probe-');
    if (probe.dispatcher === 'of-request') return (probes ? instance.exports.serveProbeOfRequest : instance.exports.serveOfRequest)(request, Number(probe.keep));
    if (probe.dispatcher === 'same-turn') return (probes ? instance.exports.serveProbeSameTurn : instance.exports.serveSameTurn)(request);
    return (probes ? instance.exports.serveProbe : instance.exports.serve)(request);
  },
};
