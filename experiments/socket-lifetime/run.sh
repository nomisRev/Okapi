#!/bin/sh
set -eu
cd "$(dirname "$0")/../.."
mkdir -p build
work=$(mktemp -d "$PWD/build/socket-lifetime.XXXXXX")
echo "Results in $work"
git archive f214c03 | tar -x -C "$work"
mkdir -p "$work/probe/test"
cp experiments/socket-lifetime/*.kt "$work/probe/test/"
cp experiments/socket-lifetime/probe.yaml "$work/probe/module.yaml"
cd "$work"
sed -i.bak '/^  - kmp-jwt$/a\
  - probe
' project.yaml
PROBE_DIR="$work" ./kotlin test -m probe -p jvm >test.log 2>&1 || { tail -45 test.log; exit 1; }
cat results.txt ktor.txt
