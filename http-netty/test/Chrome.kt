package http.netty

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * Headless Chrome, which runs a page as a browser does and enforces what a browser enforces: the CORS protocol, and the
 * `Sec-Fetch-*` and `Origin` that it sends. It is the Chrome that the wasmJs tests run in, found in `CHROME_BIN`, at its place
 * on macOS, or as `google-chrome`, `chromium` or `chromium-browser` on the `PATH`; without it a test fails, and says so.
 */
internal object Chrome {
    /** The lines that the page at [url] wrote, after Chrome ran it with [flags] too. */
    fun run(url: String, vararg flags: String): List<String> {
        val profile = Files.createTempDirectory("cors-chrome").toFile()
        try {
            val process = ProcessBuilder(
                chromeBinary(), "--headless=new", "--disable-gpu", "--no-first-run", "--no-default-browser-check",
                "--user-data-dir=${profile.absolutePath}", "--virtual-time-budget=10000", "--dump-dom", *flags, url,
            ).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            val dom = process.inputStream.bufferedReader().readText()
            check(process.waitFor(30, TimeUnit.SECONDS)) { "Chrome did not end." }
            val out = Regex("""<pre id="out">(.*?)</pre>""", RegexOption.DOT_MATCHES_ALL).find(dom)?.groupValues?.get(1)
                ?: error("Chrome wrote no page: $dom")
            return out.lines()
        } finally {
            profile.deleteRecursively()
        }
    }

    private fun chromeBinary(): String {
        System.getenv("CHROME_BIN")?.let { return it }
        val mac = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"
        if (File(mac).canExecute()) return mac
        val path = System.getenv("PATH").orEmpty().split(File.pathSeparator)
        for (name in listOf("google-chrome", "chromium", "chromium-browser")) {
            path.map { File(it, name) }.firstOrNull { it.canExecute() }?.let { return it.path }
        }
        error("This test needs Chrome, as the wasmJs tests do: set CHROME_BIN, or put google-chrome or chromium on the PATH.")
    }
}
