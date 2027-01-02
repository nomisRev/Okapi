#!/bin/sh
set -eu
cd "$(dirname "$0")/../../.."
case "${1-}" in
    "") exec ./kotlin do packageWasi ;;
    --tests) exec ./kotlin do packageWasiTests ;;
    *) echo "usage: $0 [--tests]" >&2; exit 2 ;;
esac
