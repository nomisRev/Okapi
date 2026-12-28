"""Measure access, lifetime and coordination using the local Spin runtime."""
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from http.client import HTTPConnection
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(ROOT / "experiments/wasi-http"))
from runtime_host import WORK, run_host

SPIN = WORK / "spin"
BUILD = ROOT / "build/phase412-spin"


def compile_guest():
    bindings = WORK / "server/wit/deps"
    if not (bindings / "wasi-http-0.2.9").is_dir():
        raise SystemExit("Run ./kotlin do packageWasi to prepare the HTTP WIT first.")
    deps = BUILD / "wit/deps"
    deps.mkdir(parents=True, exist_ok=True)
    for dependency in bindings.glob("wasi-*"):
        shutil.copytree(dependency, deps / dependency.name, dirs_exist_ok=True)
    shutil.copyfile(HERE / "keyvalue.wit", deps / "keyvalue.wit")
    (BUILD / "wit/world.wit").write_text("""package typed-http:probe;
world probe {
    import wasi:keyvalue/store@0.2.0-draft2;
    import wasi:keyvalue/atomics@0.2.0-draft2;
    export wasi:http/incoming-handler@0.2.9;
}
""")
    # Start with the project's pinned bindgen dependencies. Cargo prunes unrelated crates here.
    shutil.copyfile(ROOT / "cryptography-provider-wasi/backend/Cargo.lock", BUILD / "Cargo.lock")
    shutil.copyfile(HERE / "probe.rs", BUILD / "probe.rs")
    (BUILD / "Cargo.toml").write_text("""[package]
name = "spin-probe"
version = "0.1.0"
edition = "2021"
publish = false
[lib]
path = "probe.rs"
crate-type = ["cdylib"]
[dependencies]
wit-bindgen = "=0.49.0"
""")
    subprocess.run(["cargo", "build", "--target", "wasm32-wasip2"], cwd=BUILD, check=True)
    return BUILD / "target/wasm32-wasip2/debug/spin_probe.wasm"


def prepare(app):
    shutil.copyfile(compile_guest(), app / "probe.wasm")
    manifest = 'spin_manifest_version = 2\n[application]\nname = "probe"\nversion = "0.1.0"\n'
    for name in ("one", "two", "denied"):
        manifest += f'''[[trigger.http]]
route = "/{name}/..."
component = "{name}"
[component.{name}]
source = "probe.wasm"
'''
        if name != "denied":
            manifest += 'key_value_stores = ["default"]\n'
    (app / "spin.toml").write_text(manifest)


def serve(app, state):
    return run_host([SPIN, "up", "--listen", "127.0.0.1:0", "--state-dir", state],
                    r"^Serving http://127\.0\.0\.1:(\d+)\s*$", cwd=app,
                    process_group=True, env={"HOME": str(app)})


def call(port, path):
    conn = HTTPConnection("127.0.0.1", port, timeout=10)
    try:
        conn.request("POST", path)
        response = conn.getresponse()
        response.read()
        result = response.getheader("x-probe")
        if response.status != 200 or not result:
            raise AssertionError((path, response.status, result))
        return result
    finally:
        conn.close()


def probe(app):
    with serve(app, "shared") as port:
        def check(path, expected):
            actual = call(port, path)
            assert actual == expected, (path, actual, expected)

        check("/one/read/a", "empty")
        check("/one/seed/a", "v1")
        check("/two/read/a", "v1")
        check("/two/read/b", "empty")
        check("/denied/read/a", "denied")
        print("Shared store visible across components. Distinct key empty. Ungranted component denied.")
        check("/one/seed/present", "v1")
        check("/two/pair/present", "lost-first")
        cold = call(port, "/one/pair/absent")
        assert cold in {"lost-first", "won-second"}, cold
        print("Second swap and final value for existing key: lost-first. For absent key:", cold)

        with ThreadPoolExecutor(max_workers=8) as pool:
            def race(path):
                return list(pool.map(lambda name: call(port, f"/{name}/{path}"), ["one", "two"] * 4))

            assert sorted(map(int, race("ticket/counter"))) == list(range(1, 9))
            print("Atomic increments returned 1 through 8.")
            for key in ("a", "b"):
                results = Counter(race(f"race/{key}"))
                assert results["won"] >= 1 and set(results) <= {"won", "lost", "late"}, results
                if key == "a":
                    assert results["won"] == 1, results
                check(f"/two/read/{key}", "v2")
                print(key, dict(results))

    for state, expected in (("shared", "v2"), ("fresh", "empty")):
        with serve(app, state) as port:
            actual = call(port, "/two/read/a")
            assert actual == expected, (state, actual)
            print("Restart with", state, "directory returned", actual)


if __name__ == "__main__":
    if not SPIN.is_file():
        raise SystemExit("Prepare the pinned Spin executable following README.md.")
    subprocess.run([SPIN, "--version"], check=True)
    with TemporaryDirectory() as directory:
        prepare(Path(directory))
        probe(Path(directory))
