"""Verify the publication contract shared by the Toolchain and Gradle consumers."""
import hashlib
import json
from pathlib import Path
from xml.etree import ElementTree

GROUP = "local.typedhttp"
VERSION = "0.0.1"
EDGES = {
    "http": [],
    "http-wasi": ["http", "wasi-dispatcher"],
    "wasi-dispatcher": ["wasi-bindings"],
    "wasi-bindings": [],
}


def artifact(repository: Path, name: str, suffix: str):
    return repository / "local/typedhttp" / name / VERSION / f"{name}-{VERSION}.{suffix}"


def check(path, actual, expected):
    if actual != expected:
        raise ValueError(f"{path}: expected {expected}, found {actual}")


def pom(repository, name, packaging, dependencies):
    path = artifact(repository, name, "pom")
    root = ElementTree.parse(path).getroot()
    coordinates = [root.findtext("{*}" + key) for key in ("groupId", "artifactId", "version", "packaging")]
    check(path, coordinates, [GROUP, name, VERSION, packaging])
    edges = [(d.findtext("{*}artifactId"), d.findtext("{*}version"), d.findtext("{*}scope"))
             for d in root.findall("{*}dependencies/{*}dependency") if d.findtext("{*}groupId") == GROUP]
    check(path, sorted(edges), sorted((dep, VERSION, "compile") for dep in dependencies))


def module_link(path, ref, module):
    check(path, (ref["group"], ref["module"], ref["version"]), (GROUP, module, VERSION))
    check(path, ref["url"], f"../../{module}/{VERSION}/{module}-{VERSION}.module")


def validate(repository: Path):
    for module, dependencies in EDGES.items():
        target = module + "-wasm-wasi"
        # The multiplatform http POM delegates to JVM. Gradle selects WASI via .module.
        pom(repository, module, "pom", ["http-jvm"] if module == "http" else dependencies)
        pom(repository, target, "klib", [d + "-wasm-wasi" for d in dependencies])
        for name in (module, target):
            path = artifact(repository, name, "module")
            model = json.loads(path.read_bytes())
            component = model["component"]
            if name == target:
                module_link(path, component, module)
            else:
                check(path, (component["group"], component["module"], component["version"]), (GROUP, module, VERSION))
            usages = []
            for variant in model["variants"]:
                attrs = variant["attributes"]
                if attrs.get("org.jetbrains.kotlin.wasm.target") != "wasi":
                    continue
                check(path, attrs["org.jetbrains.kotlin.platform.type"], "wasm")
                usages.append(attrs["org.gradle.usage"])
                if name == module:
                    module_link(path, variant["available-at"], target)
                    continue
                edges = [(d["module"], d["version"]["requires"]) for d in variant.get("dependencies", [])
                         if d["group"] == GROUP]
                check(path, sorted(edges), sorted((dep, VERSION) for dep in dependencies))
                klib = artifact(repository, target, "klib")
                check(path, [f["url"] for f in variant["files"]], [klib.name])
                file = variant["files"][0]
                check(klib, klib.stat().st_size, file["size"])
                check(klib, hashlib.sha1(klib.read_bytes(), usedforsecurity=False).hexdigest(), file["sha1"])
            check(path, sorted(usages), ["kotlin-api", "kotlin-runtime"])
