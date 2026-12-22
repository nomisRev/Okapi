package io.github.nomisrev.config

import arrow.core.raise.context.zipOrAccumulate

/** Independent reads accumulate failures in declaration order. */
fun <A, B, R> config(a: Config<A>, b: Config<B>, build: (A, B) -> R): Config<R> =
    Config(a.fields + b.fields) { source, prefix ->
        zipOrAccumulate(
            { x: Problems, y -> x + y },
            { a.read(source, prefix) },
            { b.read(source, prefix) },
        ) { x, y -> Loaded(build(x.value, y.value), x.origins + y.origins) }
    }

fun <A, B, C, R> config(a: Config<A>, b: Config<B>, c: Config<C>, build: (A, B, C) -> R): Config<R> =
    Config(a.fields + b.fields + c.fields) { source, prefix ->
        zipOrAccumulate(
            { x: Problems, y -> x + y },
            { a.read(source, prefix) },
            { b.read(source, prefix) },
            { c.read(source, prefix) },
        ) { x, y, z -> Loaded(build(x.value, y.value, z.value), x.origins + y.origins + z.origins) }
    }

fun <A, B, C, D, R> config(
    a: Config<A>, b: Config<B>, c: Config<C>, d: Config<D>, build: (A, B, C, D) -> R,
): Config<R> = Config(a.fields + b.fields + c.fields + d.fields) { source, prefix ->
    zipOrAccumulate(
        { x: Problems, y -> x + y },
        { a.read(source, prefix) },
        { b.read(source, prefix) },
        { c.read(source, prefix) },
        { d.read(source, prefix) },
    ) { w, x, y, z ->
        Loaded(build(w.value, x.value, y.value, z.value), w.origins + x.origins + y.origins + z.origins)
    }
}
