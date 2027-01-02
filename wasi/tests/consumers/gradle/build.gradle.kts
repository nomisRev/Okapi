plugins {
    kotlin("multiplatform") version "2.5.0"
}

repositories {
    exclusiveContent {
        forRepository { maven { url = uri(providers.gradleProperty("repository").getOrElse("repository")) } }
        filter { includeGroup("local.typedhttp") }
    }
    mavenCentral()
}

val withCrypto = providers.gradleProperty("crypto").getOrElse("false").toBooleanStrict()
val python = providers.gradleProperty("python").getOrElse("python3")
val addon = layout.projectDirectory.dir("wasi-crypto")
val tools = if (withCrypto) addon.dir("tools") else layout.projectDirectory

val generateWasiEntry = tasks.register<Exec>("generateWasiEntry") {
    val script = tools.file("entrypoint.py")
    val sources = layout.buildDirectory.dir("generated/wasi-http")
    inputs.file(script)
    outputs.dir(sources)
    commandLine(python, "-B", script.asFile, sources.get().asFile)
}

kotlin {
    compilerOptions.freeCompilerArgs.add("-XXLanguage:+CompanionBlocks")
    if (withCrypto) compilerOptions.freeCompilerArgs.add("-XXLanguage:+CollectionLiterals")
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmWasi {
        wasmtime()
        binaries.executable()
    }
    sourceSets {
        wasmWasiMain {
            kotlin.srcDir(generateWasiEntry)
            if (withCrypto) kotlin.srcDir("app/src")
            dependencies {
                implementation("local.typedhttp:http-wasi:0.0.1")
                if (withCrypto) {
                    implementation("local.typedhttp:kmp-jwt:0.0.1")
                    implementation("local.typedhttp:wasi-crypto:0.0.1")
                }
            }
        }
    }
}

val classpaths = listOf("wasmWasiCompileClasspath", "wasmWasiRuntimeClasspath").associateWith {
    configurations[it].incoming.artifacts.resolvedArtifacts
}

tasks.register("checkWasiVariants") {
    doLast {
        val expected = buildSet {
            addAll(listOf("http-wasm-wasi", "http-wasi-wasm-wasi", "wasi-bindings-wasm-wasi", "wasi-dispatcher-wasm-wasi"))
            if (withCrypto) addAll(listOf("kmp-jwt-wasm-wasi", "wasi-crypto-wasm-wasi", "cryptography-provider-wasi-wasm-wasi"))
        }
        for ((name, artifacts) in classpaths) {
            val actual = artifacts.get().mapNotNull { artifact ->
                val id = artifact.id.componentIdentifier as? ModuleComponentIdentifier
                if (id?.group == "dev.whyoleg.cryptography") {
                    check(withCrypto && !id.module.startsWith("cryptography-provider-optimal")) {
                        "Unexpected cryptography dependency $id in $name"
                    }
                }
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

if (withCrypto) {
    tasks.register<Exec>("packageWasiCrypto") {
        dependsOn("checkWasiVariants", "compileDevelopmentExecutableKotlinWasmWasi")
        val core = layout.buildDirectory.file("compileSync/wasmWasi/main/developmentExecutable/kotlin/${project.name}.wasm")
        val output = layout.buildDirectory.file("wasi-http/gradle-crypto-consumer.wasm")
        inputs.file(core)
        inputs.dir(addon)
        outputs.file(output)
        commandLine(python, "-B", tools.file("crypto_backend.py").asFile, core.get().asFile, output.get().asFile)
    }
}
