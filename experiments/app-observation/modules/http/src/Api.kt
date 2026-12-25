package http

/** Opt in to a client for an object of endpoints when the KSP processor is installed. */
interface HttpApi

// A method is still a value. These return the very same Endpoint that server and client interpret.
operator fun <O> Method.invoke(path: String, output: Output<O>) =
    Endpoint(this, path, output)

operator fun <E, O> Method.invoke(path: String, output: Output<O>, errors: Output<E>) =
    Endpoint(this, path, output, errors)

operator fun <I, O> Method.invoke(path: String, output: Output<O>, input: () -> Part<I, InRequest>) =
    Endpoint(this, path, output, input)

operator fun <I, E, O> Method.invoke(path: String, output: Output<O>, errors: Output<E>, input: () -> Part<I, InRequest>) =
    Endpoint(this, path, output, errors, input)

operator fun <T, O> Method.invoke(path: Captures<*, T>, output: Output<O>) =
    Endpoint(this, path, output)

operator fun <T, E, O> Method.invoke(path: Captures<*, T>, output: Output<O>, errors: Output<E>) =
    Endpoint(this, path, output, errors)

operator fun <F : Function<Part<I, InRequest>>, I, O> Method.invoke(path: Path<F>, output: Output<O>, input: F) =
    Endpoint(this, path, output, input)

operator fun <F : Function<Part<I, InRequest>>, I, E, O> Method.invoke(path: Path<F>, output: Output<O>, errors: Output<E>, input: F) =
    Endpoint(this, path, output, errors, input)
