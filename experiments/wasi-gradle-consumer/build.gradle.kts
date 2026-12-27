plugins {
    kotlin("multiplatform") version "2.5.0"
}

repositories {
    exclusiveContent {
        forRepository { maven { url = uri(providers.gradleProperty("repository").get()) } }
        filter { includeGroup("local.typedhttp") }
    }
    mavenCentral()
}

val generateWasiEntry = tasks.register<Exec>("generateWasiEntry") {
    val script = layout.projectDirectory.file("entrypoint.py")
    val sources = layout.buildDirectory.dir("generated/wasi-http")
    inputs.file(script)
    outputs.dir(sources)
    commandLine(providers.gradleProperty("python").getOrElse("python3"), "-B", script.asFile, sources.get().asFile)
}

kotlin {
    compilerOptions.freeCompilerArgs.add("-XXLanguage:+CompanionBlocks")
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmWasi {
        wasmtime()
        binaries.executable()
    }
    sourceSets {
        wasmWasiMain {
            kotlin.srcDir(generateWasiEntry)
            dependencies {
                implementation("local.typedhttp:http-wasi:0.0.1")
            }
        }
    }
}

val classpaths = listOf("wasmWasiCompileClasspath", "wasmWasiRuntimeClasspath").associateWith {
    configurations[it].incoming.artifacts.resolvedArtifacts
}

tasks.register("checkWasiVariants") {
    doLast {
        val expected = setOf("http-wasm-wasi", "http-wasi-wasm-wasi", "wasi-bindings-wasm-wasi",
            "wasi-dispatcher-wasm-wasi")
        for ((name, artifacts) in classpaths) {
            val actual = artifacts.get().mapNotNull { artifact ->
                val id = artifact.id.componentIdentifier as? ModuleComponentIdentifier
                if (id?.group != "local.typedhttp") return@mapNotNull null
                check(id.version == "0.0.1" && artifact.file.extension == "klib") {
                    "Unexpected artifact ${artifact.id} in $name"
                }
                val attributes = artifact.variant.attributes
                val target = attributes.keySet().single { it.name == "org.jetbrains.kotlin.wasm.target" }
                check(attributes.getAttribute(target).toString() == "wasi") { "Wrong variant of $id in $name" }
                id.module
            }.toSet()
            check(actual == expected) { "Expected $expected in $name, got $actual" }
            println("$name resolved $actual")
        }
    }
}
