#!/bin/sh
# Run from the repository root. Compare each change alone and both together.
set -eu
mkdir -p build
root=$(mktemp -d build/exchange-paths.XXXXXX)
experiment=benchmarks/coroutines
for variant in stock fast cleanup done; do
    dir="$root/$variant"
    mkdir "$dir"
    git archive b2d41d8 | tar -x -C "$dir"
    cp "$experiment"/src/*.kt "$dir/experiments/coroutines/src/"
    cp "$experiment"/test/*.kt "$dir/experiments/coroutines/test/"
    case "$variant" in
        fast|done) git apply --unidiff-zero --directory="$dir" "$experiment/inline.patch" ;;
    esac
    case "$variant" in
        cleanup|done) git apply --directory="$dir" "$experiment/finished.patch" ;;
    esac
done
printf '%s\n' "$root"
