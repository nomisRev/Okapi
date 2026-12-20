// The Worker. The `.mjs` that the toolchain writes cannot be its entry: it reads the `.wasm` from a file (Node, Deno)
// or fetches it (a browser), and a Worker can do neither. Here the module arrives compiled, as an import, and is
// instantiated with the imports that the toolchain wrote. Build first: ./kotlin build -m cloudflare-worker -v release
import module from '../../../build/tasks/_cloudflare-worker_buildWasmJsAppWasmJsRelease/cloudflare-worker.wasm';
import { importObject } from '../../../build/tasks/_cloudflare-worker_buildWasmJsAppWasmJsRelease/cloudflare-worker.import-object.mjs';

const instance = new WebAssembly.Instance(module, importObject);
instance.exports._start();

export default {
  fetch(request, env, ctx) {
    return instance.exports.serve(request);
  },
};
