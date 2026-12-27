package wasi.http

import org.jetbrains.amper.plugins.Configurable
import org.jetbrains.amper.plugins.ExecutionAvoidance
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.nio.file.Path
import kotlin.io.path.isRegularFile

@Configurable
interface ComponentSettings

// Toolchain 0.15 exposes no reference to a linked Wasm app. Let its inner
// build track the module sources and dependencies on every invocation.
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun assemble(name: String, @Input script: Path, @Output output: Path) {
    val python = if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3"
    val process = ProcessBuilder(python, "-B", script.toString(), name, output.toString())
        .directory(script.parent.parent.toFile()).inheritIO()
    val status = process.start().waitFor()
    check(status == 0) { "Packaging $name exited with status $status" }
    check(output.isRegularFile()) { "Missing WASI component at $output" }
}
