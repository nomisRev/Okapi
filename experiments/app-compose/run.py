"""Run this variation on app-stack in an isolated copy of the project."""
from pathlib import Path
import argparse
import re
import shutil
import subprocess
import tempfile

here = Path(__file__).resolve().parent
stack = here.parent / "app-stack"


def prepare(root):
    # The sibling script has no main guard. Load its functions without running its CLI.
    driver = stack / "run.py"
    if not driver.exists():
        raise SystemExit("This experiment requires experiments/app-stack alongside app-compose.")
    helpers = {"__file__": str(driver)}
    definitions, marker, _ = driver.read_text().partition("\nparser = argparse.")
    if not marker:
        raise SystemExit("app-stack/run.py changed. Check its entry point before importing it.")
    exec(compile(definitions, str(driver), "exec"), helpers)
    helpers["project"](root)
    # Share the exact port description and launch path with the earlier experiment.
    edge = root / "edge/src/App.kt"
    edge.write_text(edge.read_text().replace("private val listening =", "internal val listening =")
                    .replace("private fun <A> launched(", "internal fun <A> launched("))
    shutil.copy2(here / "Application.kt", edge.parent)
    app = root / "invitations"
    shutil.copy2(here / "Main.kt", app / "src")
    (app / "test").rename(root / "original-tests")
    (app / "test").mkdir()
    shutil.copy2(here / "AppTest.kt", app / "test")
    return helpers


def check(root):
    helpers = prepare(root)
    helpers["tests"](root, "invitations")
    free, call = helpers["free"], helpers["call"]
    port, admin = free(), free()
    while port == admin:
        admin = free()
    settings = {
        "ADMIN_PORT": str(admin), "DATABASE_URL": "jdbc:h2:mem:app", "DATABASE_USER": "sa",
        "DATABASE_PASSWORD": "test", "TOKENS_ISSUER": "https://id.example.com", "TOKENS_AUDIENCE": "invitations",
    }

    def requests():
        assert call(admin, "/health/ready") == (200, '{"serving":true,"database":true}')
        assert call(port, "/health/ready")[0] == 404
        assert call(port, "/invitations/1/expiring") == (404, '{"what":"invitation 1"}')
        scrape = call(admin, "/metrics")[1]
        assert 'uri="/invitations/{id}/expiring"' in scrape and "/health" not in scrape

    output = helpers["program"](root, "invitations", port, settings, requests)
    helpers["in_order"](output, ["the server has stopped", "the jobs have ended", "Shutdown completed"])
    print("Netty served both ports and released Hikari after the jobs ended")

    wrong = root / "invitations/src/Wrong.kt"
    shutil.copy2(here / "Wrong.kt", wrong)
    try:
        result = subprocess.run(["./kotlin", "build", "-m", "invitations"], cwd=root,
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        failures = set(re.findall(r"Wrong.kt:(\d+):", result.stdout))
        if not result.returncode or failures != {"5", "6", "7"}:
            raise SystemExit(result.stdout + "\nExpected one rejected expression on each of lines 5–7.")
        print("Kotlin rejected all three wiring mistakes")
    finally:
        wrong.rename(root / "Wrong.kt")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--keep", type=Path)
    args = parser.parse_args()
    if args.keep:
        args.keep.mkdir(parents=True)
        check(args.keep.resolve())
    else:
        with tempfile.TemporaryDirectory() as tmp:
            check(Path(tmp))
