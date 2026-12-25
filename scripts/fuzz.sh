#!/usr/bin/env bash
# Jazzer on laws 1, 3 and 4 of issue 42 (http/test/FuzzTarget.kt), by hand on the JVM:
#   scripts/fuzz.sh [seconds]     fuzz for that long, 60 by default, and stop at the first finding
#   scripts/fuzz.sh crash-…       run these inputs again, after a fix
# It compiles the JVM tests of http, then fuzzes the classes of http. A finding is written to build/fuzz/crash-*; keep it
# as a fixed case in a test. The corpus in build/fuzz/corpus carries over from run to run.
set -euo pipefail
cd "$(dirname "$0")/.."
. scripts/tool-jar.sh

./kotlin test -m http -p jvm --include-classes=http.FuzzTargetTest >/dev/null
classpath="$(python3 -I scripts/jvm-classpath.py http)"
jazzer="$(jar com/code-intelligence jazzer 0.30.0 8bdeac017bcd3d9473c9772fac62111c4df830188571def1d001a1b743a62b2f)"
api="$(jar com/code-intelligence jazzer-api 0.30.0 d36a725cfedcb7f3590206866cc2836f84d12afccf7c98912f5c720e4d2208d7)"

run() {
  java -cp "$jazzer:$api:$classpath" com.code_intelligence.jazzer.Jazzer --target_class=http.FuzzTarget --instrumentation_includes='http.**' "$@"
}
if [ $# -gt 0 ] && [ -f "$1" ]; then
  run "$@"
  exit
fi
mkdir -p build/fuzz/corpus
cd build/fuzz
run --keep_going=1 corpus -max_total_time="${1:-60}" -rss_limit_mb=4096
