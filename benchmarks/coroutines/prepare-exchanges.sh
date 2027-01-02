#!/bin/sh
# Run from the repository root. Only the JVM target of these scratch builds has the actual functions.
set -eu
mkdir -p build
root=$(mktemp -d build/exchanges.XXXXXX)
experiment=benchmarks/coroutines
for variant in withContext framed scopedFrame guardedFrame; do
    dir="$root/$variant"
    mkdir "$dir"
    git archive 418100d | tar -x -C "$dir"
    cp "$experiment"/src/*.kt "$dir/experiments/coroutines/src/"
    cp "$experiment"/test/*.kt "$dir/experiments/coroutines/test/"
    if [ "$variant" = withContext ]; then continue; fi

    # Keep Exchange private. Use the same forwarding code with its marker parameter widened
    # to the element interface, and expose just the signature to the common source set.
    sed -e 's/^package experiment$/package http/' \
        -e 's/marker: CallMarker/marker: kotlin.coroutines.CoroutineContext.Element/' \
        -e 's/^internal suspend fun/internal actual suspend fun/' \
        "$experiment/src/Frames.kt" > "$dir/http/src@jvm/Frames.kt"
    {
        printf 'package http\n\nimport kotlinx.coroutines.CoroutineScope\n\n'
        sed -n 's/^internal actual \(suspend fun .*\) =$/internal expect \1/p' "$dir/http/src@jvm/Frames.kt"
    } > "$dir/http/src/Frames.kt"
    client="$dir/http/src/Client.kt"
    sed "s/withContext(exchange) {/$variant(exchange) {/" "$client" > "$client.new"
    if cmp -s "$client" "$client.new"; then exit 1; fi
    mv "$client.new" "$client"
done
printf '%s\n' "$root"
