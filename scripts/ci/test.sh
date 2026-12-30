#!/usr/bin/env bash
# Shared entry point for Air, CI, and a fresh developer checkout.
set -euo pipefail
cd "$(dirname "$0")/../.."
suite=${1:-linux}
case "$suite" in
  linux|jvm|browser|web|native|all) ;;
  *) echo "Usage: $0 [linux|jvm|browser|web|native|all]" >&2; exit 2 ;;
esac
python3 scripts/ci/bootstrap.py
source build/ci/env.sh
mkdir -p build/ci/logs
run() {
  local name=$1
  shift
  echo "Running $name"
  "$@" 2>&1 | tee "build/ci/logs/$name.log"
}
case "$suite" in
  linux|jvm|browser|all)
    scripts/ci/configure-browser.sh
    run browser-startup python3 scripts/ci/check_browser.py
    ;;
esac
case "$suite" in
  linux|jvm|all)
    # Integration tests are required. No disabling Ryuk or skipping Docker tests.
    docker info >/dev/null
    ;;
esac
case "$suite" in
  linux|jvm) run jvm ./kotlin test -p jvm ;;
esac
case "$suite" in
  linux|browser) run browser ./kotlin test -p wasmJs ;;
esac
case "$suite" in
  native)
    [[ $(uname -s) == Darwin && $(uname -m) == arm64 ]] || {
      echo 'Native tests require an Apple Silicon macOS host.' >&2; exit 1;
    }
    run native ./kotlin test -p macosArm64
    ;;
  all) run all ./kotlin test ;;
esac
case "$suite" in
  linux|web|all)
    run web node scripts/test-web.mjs
    run live bash scripts/test-live.sh
    ;;
esac
