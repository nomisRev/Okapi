"""Temporary OIDC integration check while the provider libraries live on the oauth branch."""
from pathlib import Path
import runpy
import shutil
import subprocess
import tempfile

here = Path(__file__).resolve().parent
repo = here.parents[1]
# The two revisions are local. Only the temporary project is modified.
base = "aefaa07a97a99edae4c3eeed54ed8a76bfa59c96"
oauth = "462f2a4d942a09c96b90d2846229ced2fef22de8"


def git(*args):
    return subprocess.check_output(["git", *args], cwd=repo, text=True)


def overlay(root):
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
            # extra arguments. Reapply the experiment's markers and route hook below.
            flags = ["--theirs"] if path in ("http/src/Part.kt", "http/src/Security.kt") else []
            source = git("merge-file", "-p", *flags, str(file), str(before), str(after))
        if path == "http/src/Security.kt":
            source = source.replace("verify: suspend Raise<E>", "verify: suspend @HttpDsl Raise<E>")
            source = source.replace("        security.scheme.refusal(request)", "        routed(this)\n        security.scheme.refusal(request)")
        if path == "kmp-jwt/src/Jwt.kt":
            source = source.replace("for ((claim, accepts) in required)", "for ([claim, accepts] in required)")
        file.write_text(source)


def check(root):
    runpy.run_path(str(here / "host.py"))["project"](root)
    overlay(root)
    shutil.copytree(here / "modules/box-office-oidc", root / "box-office-oidc")
    with (root / "project.yaml").open("a") as project:
        project.write("  - http-oauth\n  - http-oidc\n  - box-office-oidc\n")
    output = runpy.run_path(str(here / "run.py"))["kotlin"](root, "test", "-m", "box-office-oidc")
    if "a signed login admits the buyer" not in output:
        raise SystemExit(output + "\nMissing OIDC integration test")
    print("OIDC: signed login, callback replay, purchase and logout passed")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as tmp:
        check(Path(tmp))
