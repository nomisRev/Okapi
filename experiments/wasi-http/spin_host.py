"""Serve a prebuilt WASI component in a temporary Spin application."""
from contextlib import contextmanager
from functools import cache
import json
from pathlib import Path
from tempfile import TemporaryDirectory

from runtime_host import run_host
from spin_release import ensure_spin

# Observations on Spin 4.4.0. RFC 9112, 3.2 requires 400 for missing
# and duplicate Host fields. Keep these visible in the strict wire run.
RAW_DIFFERENCES = {
    "a fragment": "[a] ? http://x.example",
    "a quote and braces": "refused 400",
    "an IDN host as UTF-8": "disconnected",
    "an escaped host": "disconnected",
    "no host": "disconnected",
    "two hosts": "[] ? http://a.example",
}

MANIFEST = """spin_manifest_version = 2

[application]
name = "typed-http"
version = "0.1.0"

[[trigger.http]]
route = "/..."
component = "typed-http"

[component.typed-http]
source = "component.wasm"
"""


@cache
def prepare():
    return ensure_spin()


@contextmanager
def serve(component: Path, directory=None, **variables):
    with TemporaryDirectory() as temp:
        app = Path(temp)
        (app / "component.wasm").symlink_to(component)
        args = [prepare(), "up", "--listen", "127.0.0.1:0"]
        hosts = [f"http://127.0.0.1:{int(variables[key])}"
                 for key in ("SERVER_PORT", "UPSTREAM_PORT", "CLOSED_PORT") if key in variables]
        manifest = MANIFEST + f"allowed_outbound_hosts = {json.dumps(hosts)}\n"
        if directory is not None:
            # Both peers must see each other's progress in the same disposable directory.
            (app / "shared").symlink_to(Path(directory).resolve())
            manifest += 'files = [{ source = "shared", destination = "/contract" }]\n'
            args.extend(["--direct-mounts", "--allow-transient-write"])
        (app / "spin.toml").write_text(manifest, encoding="utf-8")
        for key, value in variables.items():
            args.extend(["--env", f"{key}={value}"])
        # Keep the compiler cache across cases without inheriting user runtime
        # settings. Spin launches a trigger subprocess, so stop the whole group.
        home = component.parent / "spin-home"
        home.mkdir(exist_ok=True)
        # A cold start compiles the entire test component before opening the listener.
        with run_host(args, r"^Serving http://127\.0\.0\.1:(\d+)\s*$", cwd=app, timeout=120,
                      process_group=True, env={"HOME": str(home)}) as port:
            yield port
