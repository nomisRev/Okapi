"""Probe the shipped CLI hosts. Optionally add --jco for an explicit JS host."""
from concurrent.futures import ThreadPoolExecutor
from http.client import HTTPConnection
from pathlib import Path
import shutil
import subprocess
import sys

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(ROOT / "experiments/wasi-http"))
from runtime_host import WORK, run_host
import wash_host
import wasmtime_host

BUILD = ROOT / "build/phase412-portability"


def component(version):
    target = BUILD / version
    deps = target / "wit/deps"
    deps.mkdir(parents=True, exist_ok=True)
    for dependency in (WORK / "server/wit/deps").glob("wasi-*"):
        shutil.copytree(dependency, deps / dependency.name, dirs_exist_ok=True)
    wit = HERE if version == "draft" else HERE.parent / "spin"
    shutil.copyfile(wit / "keyvalue.wit", deps / "keyvalue.wit")
    (target / "wit/world.wit").write_text(f"""package typed-http:portability;
world probe {{
    import wasi:keyvalue/store@0.2.0-{version};
    import wasi:keyvalue/atomics@0.2.0-{version};
    export wasi:http/incoming-handler@0.2.9;
}}
""")
    wat = (HERE / "probe.wat").read_text().replace("@0.2.0-draft", f"@0.2.0-{version}")
    (target / "probe.wat").write_text(wat)
    tool = WORK / "wasm-tools"
    for args in (["component", "embed", "wit", "probe.wat", "-o", "core.wasm"],
                 ["component", "new", "core.wasm", "-o", "probe.wasm"],
                 ["validate", "probe.wasm"]):
        subprocess.run([tool, *args], cwd=target, check=True)
    return target / "probe.wasm"


def wasmtime(path):
    args = [wasmtime_host.RUNTIME, "serve", "--addr", "127.0.0.1:0", "-S", "cli,keyvalue", path]
    return run_host(args, wasmtime_host.READY)


def request(port):
    client = HTTPConnection("127.0.0.1", port, timeout=5)
    try:
        client.request("GET", "/")
        response = client.getresponse()
        response.read()
        return int(response.getheader("x-seen")), response.status - 200
    finally:
        client.close()


def jco(path):
    cli = BUILD / "node_modules/.bin/jco"
    for src in ("store.mjs", "check.mjs"):
        shutil.copyfile(HERE / src, BUILD / src)
    for mode in ("stock", "mapped"):
        (BUILD / mode).mkdir(exist_ok=True)
        (BUILD / mode / "package.json").write_text('{"type":"module"}')
    subprocess.run([cli, "transpile", path, "-o", "stock", "-q"], cwd=BUILD, check=True)
    stock = subprocess.run(["node", "stock/probe.js"], cwd=BUILD, capture_output=True, text=True, timeout=15)
    assert stock.returncode and "Received protocol 'wasi:'" in stock.stderr, stock.stderr
    subprocess.run([cli, "transpile", path, "-o", "mapped", "-q", "--map",
                    "wasi:keyvalue/store=../store.mjs", "wasi:keyvalue/atomics=../store.mjs"],
                   cwd=BUILD, check=True)
    subprocess.run(["node", "check.mjs"], cwd=BUILD, check=True, timeout=15)


if __name__ == "__main__":
    draft = component("draft")
    newer = component("draft2")
    for name, serve in [("wasmtime", wasmtime), ("wash", wash_host.serve)]:
        with serve(draft) as port:
            actual = [request(port) for _ in range(3)]
            print(name, actual)
            assert actual == ([(0, 1)] * 3 if name == "wasmtime" else [(0, 1), (1, 2), (1, 3)])
        try:
            with serve(newer):
                raise AssertionError(f"{name} can now link draft2")
        except RuntimeError as err:
            if "wasi:keyvalue/store@0.2.0-draft2" not in str(err):
                raise
            print(name, "cannot link draft2")
    for _ in range(3):
        with wash_host.serve(draft) as port, ThreadPoolExecutor(max_workers=8) as pool:
            counters = sorted(count for _, count in pool.map(request, [port] * 16))
            print("wash concurrent increments", counters)
            assert counters == list(range(1, 17))
    if "--jco" in sys.argv:
        jco(draft)
