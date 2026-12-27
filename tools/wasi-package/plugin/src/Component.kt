package wasi.http

import org.jetbrains.amper.plugins.Configurable
import org.jetbrains.amper.plugins.ExecutionAvoidance
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.nio.file.Path
import kotlin.io.path.isRegularFile

@Configurable
interface ComponentSettings {
    val handler: String get() = "impl.app"
    val crypto: Boolean get() = false
}

@TaskAction
fun generate(handler: String, @Input script: Path, @Output sources: Path) {
    runScript(script, "--", sources.toString(), handler)
    check(sources.resolve("WasiHttpEntry.kt").isRegularFile()) { "Missing generated WASI entry for $handler" }
}

// Toolchain 0.15 exposes no reference to a linked Wasm app. Let its inner
// build track the module sources and dependencies on every invocation.
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun assemble(name: String, crypto: Boolean, @Input script: Path, @Output output: Path) {
    runScript(script, name, output.toString(), crypto.toString())
    check(output.isRegularFile()) { "Missing WASI component at $output" }
}

private fun runScript(script: Path, vararg args: String) {
    val python = if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3"
    val process = ProcessBuilder(python, "-B", script.toString(), *args)
        .directory(script.parent.parent.toFile()).inheritIO()
    val status = process.start().waitFor()
    check(status == 0) { "$script exited with status $status" }
}
