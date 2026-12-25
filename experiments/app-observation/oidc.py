"""Use the local OAuth modules where available. Older checkouts use a pinned local snapshot."""
from pathlib import Path
import runpy
import shutil
import subprocess
import tempfile

here = Path(__file__).resolve().parent
repo = here.parents[1]
# The two revisions are local. Only the temporary project is modified.
base = "aefaa07a97a99edae4c3eeed54ed8a76bfa59c96"
oauth = "e768b2b04740688379043962e2f80bc3f0f5a25d"


def git(*args):
    return subprocess.check_output(["git", *args], cwd=repo, text=True)


def identity_sources(root):
    if all((repo / name / "module.yaml").exists() for name in ("http-oauth", "http-oidc")):
        for name in ("http-oauth", "http-oidc"):
            shutil.copytree(repo / name, root / name, ignore=shutil.ignore_patterns("test*", "build", ".kotlin"))
        print("OIDC: using checkout modules", flush=True)
        return
    print(f"OIDC: using local snapshot {oauth[:7]}", flush=True)
    paths = git("diff", "--name-only", base, oauth, "--", "http/src", "kmp-jwt/src",
                "http-oauth/src", "http-oidc/src", "http-oauth/module.yaml", "http-oidc/module.yaml")
    for path in paths.splitlines():
        file = root / path
        file.parent.mkdir(parents=True, exist_ok=True)
        source = git("show", f"{oauth}:{path}")
        if file.exists():
            before, after = root / "before", root / "after"
            before.write_text(git("show", f"{base}:{path}"))
            after.write_text(source)
            # Cookie handling replaces the duplicate-field check. Authentication gained
            # extra arguments. The runner applies the experiment patches after this step.
            flags = ["--theirs"] if path in ("http/src/Part.kt", "http/src/Security.kt") else []
            source = git("merge-file", "-p", *flags, str(file), str(before), str(after))
        if path == "kmp-jwt/src/Jwt.kt":
            source = source.replace("for ((claim, accepts) in required)", "for ([claim, accepts] in required)")
        file.write_text(source)


def check(root):
    runpy.run_path(str(here / "host.py"))["project"](root, prepare=identity_sources)
    shutil.copytree(here / "modules/box-office-oidc", root / "box-office-oidc")
    with (root / "project.yaml").open("a") as project:
        project.write("  - http-oauth\n  - http-oidc\n  - box-office-oidc\n")
    output = runpy.run_path(str(here / "run.py"))["kotlin"](root, "test", "-m", "box-office-oidc")
    if "a signed login admits the buyer" not in output or "a generated staff client" not in output:
        raise SystemExit(output + "\nMissing OIDC integration test")
    print("OIDC: signed login, callback replay, purchase, logout and credential retry passed")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as tmp:
        check(Path(tmp))
