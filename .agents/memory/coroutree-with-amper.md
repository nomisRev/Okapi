---
name: coroutree-with-amper
description: How to trace typed-http with coroutree when the project builds with Amper rather than Gradle
metadata:
  type: reference
---
coroutree (`/Users/simonvergauwen/Developer/coroutree`) ships a Gradle plugin, but typed-http builds with Amper, so attach the prebuilt agent jar `coroutree-agent/build/libs/coroutree-agent-0.1.0-SNAPSHOT.jar` through `./kotlin run --jvm-args`. Packages in `include=` are `;`-separated. A headless analyzer that counts nodes per construct and site uses `TraceStore.read` from `coroutree-model/build/libs/coroutree-model-*.jar` plus the kotlinx-serialization core and protobuf 1.11.0 jars from `~/.gradle` caches. In the coroutree repo, Gradle runs only through its MCP server. Related: [[amper-run-ea-coroutines-debug]].
