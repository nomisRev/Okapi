package wasi.component

import org.jetbrains.amper.plugins.Configurable
import org.jetbrains.amper.plugins.ExecutionAvoidance
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.isRegularFile

@Configurable
interface ComponentSettings

@TaskAction
fun generate(
    component: String,
    @Input generator: Path,
    @Input inputs: List<Path>,
    @Output bindings: Path,
    @Output wit: Path,
) {
    for (input in inputs) check(input.isRegularFile()) { "Missing WIT generation input $input" }
    val cache = bindings.parent.resolveSibling("cache")
    runScript(generator / "generate.py", component, bindings, wit, cache)
}

// The isolated project links sources from several modules which aren't inputs of this task.
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun assemble(
    component: String,
    @Input script: Path,
    @Input bindings: Path,
    @Input wit: Path,
    @Output output: Path,
) {
    runScript(script, component, bindings, wit, output)
    check(output.isRegularFile()) { "Missing WASI component at $output" }
}

private fun runScript(script: Path, component: String, bindings: Path, wit: Path, destination: Path) {
    val process = ProcessBuilder(
        "python3", "-B", script.toString(), component, bindings.toString(), wit.toString(), destination.toString(),
    )
        .directory(script.parent.parent.parent.toFile())
        .inheritIO()
    // Invocations with distinct --build-dir values still share this component's files.
    val lock = bindings.parent.createDirectories() / "component.lock"
    val status = FileChannel.open(lock, CREATE, WRITE).use { channel ->
        channel.lock().use { process.start().waitFor() }
    }
    check(status == 0) { "$script exited with status $status for $component" }
}
