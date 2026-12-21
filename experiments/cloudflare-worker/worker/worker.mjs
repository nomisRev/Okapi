// The Worker. The `.mjs` that the toolchain writes cannot be its entry: it reads the `.wasm` from a file (Node, Deno)
// or fetches it (a browser), and a Worker can do neither. Here the module arrives compiled, as an import, and is
// instantiated with the imports that the toolchain wrote. Build first: ./kotlin build -m cloudflare-worker -v release
import module from '../../../build/tasks/_cloudflare-worker_buildWasmJsAppWasmJsRelease/cloudflare-worker.wasm';
import { importObject } from '../../../build/tasks/_cloudflare-worker_buildWasmJsAppWasmJsRelease/cloudflare-worker.import-object.mjs';
// The bindings, without a request: Cloudflare gives them to the module too (issue 9).
import { env as bindings } from 'cloudflare:workers';

const instance = new WebAssembly.Instance(module, importObject);
instance.exports._start();
console.log('bindings when the module loads: GREETING=' + bindings.GREETING);

export default {
  fetch(request, env, ctx) {
    const path = new URL(request.url).pathname;
    // `/notes` and `/greeting` are the prototype of issue 9, with `env` and `ctx`. The rest are the probes of main.kt.
    if (path.startsWith('/notes') || path === '/greeting') return instance.exports.serveWorker(request, env, ctx);
    if (path.startsWith('/probe-')) return instance.exports.serveProbe(request);
    return instance.exports.serve(request);
  },
};
