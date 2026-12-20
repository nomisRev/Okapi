import experiment.run
import experiment.tables

/** Every table, in one process: a Wasm program takes no arguments here. Wasm does not say what it allocated: time alone. */
fun main() {
    for (name in tables) run(name, 200_000) { null }
}
