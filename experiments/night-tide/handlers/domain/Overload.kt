package http

/** Competing spelling. This file is present only for the second compiler run. */
fun <A : Any> case(status: Status, value: A): Case<A> = case(status, fixed(value))
