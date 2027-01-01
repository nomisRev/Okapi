"""Run a prebuilt component in an isolated wasmCloud development host."""
from contextlib import contextmanager
from functools import cache
import json
from pathlib import Path
from tempfile import TemporaryDirectory

from runtime_host import loopback_hosts, run_host
from wash_release import VERSION, ensure_wash

# wash 2.14.0 binds first and deploys later. The second message prints the
# configured port (zero), so keep the actual port from the first message.
LISTENING = r"HTTP server listening addr=127\.0\.0\.1:([1-9]\d*)\b"
READY = r"listening for HTTP requests address=http://127\.0\.0\.1:0\s*$"

# RFC 9112, 3.2 requires 400 for missing and duplicate Host fields.
RAW_DIFFERENCES = {
    "a fragment": "[a] ? http://x.example",
    "a quote and braces": "refused 400",
    "an escaped host": "refused 400",
    "no host": "refused 500",
    "two hosts": "[] ? http://a.example",
}


@cache
def prepare():
    return ensure_wash()


@contextmanager
def serve(component: Path, directory=None, **variables):
    with TemporaryDirectory() as temp:
        project = Path(temp)
        (project / "input.wasm").symlink_to(component)
        dev = {"address": "127.0.0.1:0", "wasm_proposals": ["gc", "exception-handling"]}
        if directory is not None:
            dev["volumes"] = [{"host_path": str(Path(directory).resolve()), "guest_path": "/contract"}]
        config = {
            "version": VERSION,
            "build": {"command": "cp input.wasm component.wasm", "component_path": "component.wasm"},
            "wit": {"skip_fetch": True},
            "dev": dev,
            "workload": {
                "environment": {"config": {key: str(value) for key, value in variables.items()}},
                "allowedHosts": loopback_hosts(variables),
            },
        }
        (project / ".wash").mkdir()
        (project / ".wash/config.yaml").write_text(json.dumps(config), encoding="utf-8")
        env = {"HOME": temp, "RUST_LOG": "info", "PATH": "/usr/bin:/bin"}
        with run_host([prepare(), "dev"], READY, listening=LISTENING, cwd=project,
                      env=env, process_group=True, timeout=120) as port:
            yield port
