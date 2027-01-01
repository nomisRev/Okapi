#!/usr/bin/env python3
"""Exercise the packaged Netty server inside an isolated Docker network."""
import argparse
from contextlib import ExitStack
import hashlib
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time

ROOT = Path(__file__).resolve().parents[1]
TOOL = ROOT / "tools/verification/interop"
JAR = ROOT / "build/tasks/_interop_executableJarJvm/interop-jvm-executable.jar"
H1SPEC = "f0a5650a20c575fbea0f7179a3a9cfa50f20ba6e"
SHA256 = "d3825f5ec013ee42b117bea175fcbb9c0a9b284d069f0ab8b9e26bdd463f4b54"
PROXIES = {
    "nginx": ("nginx:1.31-alpine", "nginx.conf", "/etc/nginx/nginx.conf"),
    "envoy": ("envoyproxy/envoy:v1.38-latest", "envoy.yaml", "/etc/envoy/envoy.yaml"),
    "haproxy": ("haproxy:3.3-alpine", "haproxy.cfg", "/usr/local/etc/haproxy/haproxy.cfg"),
    "caddy": ("caddy:2.11-alpine", "Caddyfile", "/etc/caddy/Caddyfile"),
}


def docker(*args):
    return subprocess.check_output(["docker", *args], text=True, timeout=180).strip()


class Run:
    def __init__(self, directory, cleanup):
        self.directory = directory
        self.network = docker("network", "create", "--internal", directory.name)
        cleanup.callback(docker, "network", "rm", self.network)
        self.cleanup = cleanup

    def start(self, name, *args):
        container = docker("run", "-d", "--network", self.network, "--network-alias", name, *args)
        self.cleanup.callback(docker, "rm", "-f", container)
        self.cleanup.callback(self.logs, name, container)
        return container

    def logs(self, name, container):
        log = subprocess.check_output(["docker", "logs", container], stderr=subprocess.STDOUT, text=True)
        (self.directory / (name + ".log")).write_text(log)
        return log

    def wait(self, name, container, seconds):
        try:
            code = subprocess.check_output(["docker", "wait", container], text=True, timeout=seconds)
        except subprocess.TimeoutExpired:
            raise RuntimeError(f"{name} did not finish in {seconds}s") from None
        return int(code), self.logs(name, container)

    def listening(self, origin, port):
        for _ in range(80):
            if f"listening {port}" in self.logs("origin", origin):
                return
            time.sleep(.25)
        raise RuntimeError(f"origin did not start on {port}")


def check_h1spec(code, log, strict):
    results = [line for line in log.splitlines() if line.startswith(("✅ ", "❌ "))]
    failures = [line for line in results if line.startswith("❌ ")]
    count = 33 - len(failures)
    if (len(set(results)) != 33 or len(results) != 33 or
            f"{count} out of 33 tests passed." not in log.splitlines() or code != int(bool(failures))):
        raise RuntimeError("incomplete or inconsistent h1spec run")
    print(f"h1spec: {count}/33 passed", *failures, sep="\n", flush=True)
    # RFC 9110, 6.2 permits declining an unsupported major version with 505.
    return not failures or (not strict and failures == [
        "❌ Invalid HTTP version: Response Status Code 200, Expected ranges: [[400,499],[500,599]]"
    ])


def h1spec(run, origin, strict):
    source = run.directory / "http_test.ts"
    subprocess.run(["curl", "-fsSL", "--max-time", "60", "-o", source,
                    f"https://raw.githubusercontent.com/uNetworking/h1spec/{H1SPEC}/http_test.ts"], check=True)
    if hashlib.sha256(source.read_bytes()).hexdigest() != SHA256:
        raise RuntimeError("unexpected h1spec source")
    # Use the server's own loopback. Deno can only reach this listener.
    container = docker("run", "-d", "--network", f"container:{origin}", "-v", f"{source}:/http_test.ts:ro",
                       "-v", f"{TOOL}/warmup.ts:/warmup.ts:ro", "denoland/deno:2.9.10",
                       "run", "--allow-net=127.0.0.1:8080", "--allow-read=/http_test.ts",
                       "/warmup.ts", "127.0.0.1", "8080")
    run.cleanup.callback(docker, "rm", "-f", container)
    run.cleanup.callback(run.logs, "h1spec", container)
    return check_h1spec(*run.wait("h1spec", container, 30), strict)


def matrix(run, origin, cert, strict):
    for name, (image, config, mount) in PROXIES.items():
        run.start(name, "-v", f"{TOOL}/proxies/{config}:{mount}:ro", image)
    trust = f"{cert}:/origin.pem:ro"
    node = run.start("node", "-v", trust, "-e", "NODE_EXTRA_CA_CERTS=/origin.pem",
                     "-v", f"{TOOL}/client.mjs:/client.mjs:ro", "node:24-alpine", "node", "/client.mjs")
    code, log = run.wait("node", node, 90)
    passed = len(re.findall(r"^ok   node ", log, re.M))
    print(f"Node: {passed}/42 checks passed", flush=True)
    node_ok = code == 0 and passed == 42

    go = run.start("go", "-v", trust, "-e", "SSL_CERT_FILE=/origin.pem", "-e", "GOMAXPROCS=4",
                   "-v", f"{TOOL}/matrix_test.go:/matrix_test.go:ro", "golang:1.26-alpine",
                   "go", "test", "-v", "-count=1", "-parallel=32", "-timeout=4m", "/matrix_test.go")
    deadline = time.monotonic() + 300
    stopped = False
    while time.monotonic() < deadline:
        if "waiting 26" in run.logs("origin", origin).splitlines():
            docker("kill", "--signal=TERM", origin)
            stopped = True
            break
        if docker("inspect", "-f", "{{.State.Running}}", go) != "true":
            break
        time.sleep(.5)
    code, log = run.wait("go", go, 30)
    ok = code == 0 and stopped
    for difference in re.findall(r"missing 100 Continue on .*", log):
        print(difference, flush=True)
        if strict:
            ok = False
    for test in ("Matrix", "Trailers", "Idle", "Shutdown"):
        passed = len(re.findall(rf"--- PASS: Test{test}/", log))
        print(f"{test}: {passed}/26 paths passed", flush=True)
        ok &= passed == 26
    if stopped:
        status, _ = run.wait("origin", origin, 25)
        ok &= status in (0, 143)
    return node_ok and ok


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("suite", nargs="?", choices=["h1spec", "proxies", "all"], default="all")
    parser.add_argument("--strict", action="store_true", help="fail on known h1spec and nginx differences too")
    args = parser.parse_args()
    (ROOT / "build").mkdir(exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix="interop-", dir=ROOT / "build"))
    print(f"Reports: {out}", flush=True)
    with (out / "package.log").open("w") as log:
        subprocess.run(["./kotlin", "package", "-m", "interop", "-f", "executable-jar"],
                       cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, check=True)
    with tempfile.TemporaryDirectory(dir=out) as tmp, ExitStack() as cleanup:
        run = Run(out, cleanup)
        mounts = ["-v", f"{JAR}:/test.jar:ro"]
        if args.suite != "h1spec":
            cert = Path(tmp) / "cert.pem"
            subprocess.run(["openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1",
                            "-nodes", "-days", "1", "-subj", "/CN=origin", "-addext", "subjectAltName=DNS:origin",
                            "-out", cert, "-keyout", Path(tmp) / "key.pem"], check=True)
            mounts += ["-v", f"{tmp}:/tls:ro"]
        origin = run.start("origin", *mounts, "eclipse-temurin:25-jre", "java", "-XX:ActiveProcessorCount=4",
                           "-Xmx512m", "-jar", "/test.jar")
        run.listening(origin, 8080)
        ok = args.suite == "proxies" or h1spec(run, origin, args.strict)
        if args.suite != "h1spec":
            run.listening(origin, 8443)
            ok = matrix(run, origin, cert, args.strict) and ok
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
