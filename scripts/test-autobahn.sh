#!/bin/sh
# Run the pinned Autobahn protocol cases. Pass --strict to fail on known deviations too.
set -eu
cd "$(dirname "$0")/.."
mkdir -p build
AUTOBAHN_REPORTS=$(mktemp -d "$PWD/build/autobahn.XXXXXX")
export AUTOBAHN_REPORTS
echo "Autobahn reports in $AUTOBAHN_REPORTS"
./kotlin run -m autobahn
python3 tools/verification/autobahn/check.py "$AUTOBAHN_REPORTS" "$@"
