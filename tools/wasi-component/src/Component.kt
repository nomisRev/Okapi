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
    @Output output: Path,
) {
    for (input in inputs) check(input.isRegularFile()) { "Missing WIT generation input $input" }
    runScript(generator / "generate.py", component, output, output.resolveSibling("cache"), emptyList())
}

@TaskAction
fun resolve(
    component: String,
    @Input generator: Path,
    @Input world: Path,
    @Input libraries: List<Path>,
    @Output wit: Path,
) {
    runScript(generator / "generate.py", component, wit, world, libraries)
}

// The isolated project links sources from several modules which aren't inputs of this task.
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun assemble(
    component: String,
    @Input script: Path,
    @Input libraries: List<Path>,
    @Input wit: Path,
    @Output output: Path,
) {
    runScript(script, component, output, wit, libraries)
    check(output.isRegularFile()) { "Missing WASI component at $output" }
}

@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun bundle(@Input script: Path, @Input http: Path, @Output output: Path) {
    runScript(script, "plugin", output, http, emptyList())
    check(output.isRegularFile()) { "Missing plugin at $output" }
}

@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun verifyConsumer(@Input script: Path, @Input http: Path, @Input plugin: Path, @Output output: Path) {
    runScript(script, "consumer", output, http, listOf(plugin))
    check(output.isRegularFile()) { "Missing consumer component at $output" }
}

@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun exportConsumer(@Input script: Path, @Input http: Path, @Input plugin: Path, @Output output: Path) {
    runScript(script, "export", output, http, listOf(plugin))
    check(output.isRegularFile()) { "Missing example project at $output" }
}

private fun runScript(script: Path, component: String, output: Path, input: Path, libraries: List<Path>) {
    val root = script.parent.parent.parent
    val command = buildList {
        add(if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3")
        add("-B")
        add(script.toString())
        add(component)
        add(output.toString())
        add(input.toString())
        libraries.mapTo(this) { it.toString() }
    }
    val process = ProcessBuilder(command).directory(root.toFile()).inheritIO()
    val lock = (root / "build" / "wasi-http").createDirectories() / "component.lock"
    // Both apps read the same generated tree. Toolchain loads concurrent tasks
    // in separate classloaders, so use one monitor per lock path in this JVM.
    // The file lock protects other processes using different --build-dir values.
    val status = synchronized(lock.toString().intern()) {
        FileChannel.open(lock, CREATE, WRITE).use { channel ->
            channel.lock().use { process.start().waitFor() }
        }
    }
    check(status == 0) { "$script exited with status $status for $component" }
}
