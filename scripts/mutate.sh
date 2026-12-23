#!/usr/bin/env bash
# PIT on the text of URLs (issue 42), by hand, on the JVM: `scripts/mutate.sh [classes, http.EngineKt* by default]`.
# It compiles the JVM tests of http, changes the code of [classes] one mutation at a time, and runs the tests that reach it.
# A mutant that every test lets through is a test to write. The report is build/mutate/index.html, and mutations.csv beside it.
set -euo pipefail
cd "$(dirname "$0")/.."
. scripts/tool-jar.sh
classes="${1:-http.EngineKt*,http.MessageKt*,http.Origin*}"

./kotlin test -m http -p jvm --include-classes=http.FuzzTargetTest >/dev/null
classpath="$(python3 -I scripts/jvm-classpath.py http)"
pit="$(jar org/pitest pitest 1.31.1 7e9f8c486456a752013840bf857803a01c57661645cb0db2270fd082d57ee7a5)"
pit="$pit:$(jar org/pitest pitest-entry 1.31.1 11e9685150ec822a240ac5cba80f9b673f1a29dc2d635f3689e52e50ca3e29bd)"
pit="$pit:$(jar org/pitest pitest-command-line 1.31.1 ea581fb9fd9c617a901dac18af9718c7f4c86845b17312141af5c3989276359c)"
pit="$pit:$(jar org/pitest pitest-junit5-plugin 1.2.3 d3e2fcc8db5fd52c0c4ac2fe0d937e64da3df39b657093a1581b5fd463f9be64)"
pit="$pit:$(jar org/apache/commons commons-text 1.14.0 121fce2282910c8f0c3ba793a5436b31beb710423cbe2d574a3fb7a73c508e92)"
pit="$pit:$(jar org/apache/commons commons-lang3 3.18.0 4eeeae8d20c078abb64b015ec158add383ac581571cddc45c68f0c9ae0230720)"

exec java -cp "$pit:$classpath" org.pitest.mutationtest.commandline.MutationCoverageReport \
  --classPath "$classpath" \
  --mutableCodePaths "$(python3 -I scripts/jvm-classpath.py http --main)" \
  --sourceDirs http/src \
  --targetClasses "$classes" \
  --targetTests 'http.*' \
  --reportDir build/mutate \
  --timestampedReports=false \
  --outputFormats HTML,CSV,XML \
  --threads "$(( $(sysctl -n hw.ncpu 2>/dev/null || nproc) / 2 ))"
