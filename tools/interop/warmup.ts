// Exercise the JVM's first request paths before h1spec starts its 500 ms timers.
await Promise.all(Array.from({ length: 8 }, async () => {
    const response = await fetch("http://127.0.0.1:8080/", { method: "POST", body: "warmup" })
    if (response.status !== 200 || await response.text() !== "warmup") {
        throw new Error("echo warm-up failed")
    }
}))
await import("./http_test.ts")
