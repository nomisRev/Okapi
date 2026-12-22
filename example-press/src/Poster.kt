import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

// All the geometry is derived from the title, so a queue retry reproduces the same print.
internal val palettes = listOf(
    listOf("#fa774f", "#ffcb83", "#fff3c6", "#b7393a", "#612c42", "#231d3b"),
    listOf("#587eb6", "#c5e0d4", "#fcf2ce", "#568996", "#205267", "#112d41"),
    listOf("#b39bd9", "#ffc9b0", "#fff3cf", "#a35377", "#563969", "#24203c"),
)

private fun escape(value: String) = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

private fun svg(width: Int, height: Int, draw: StringBuilder.() -> Unit) = buildString {
    append("""<svg xmlns="http://www.w3.org/2000/svg" width="$width" height="$height" viewBox="0 0 $width $height">""")
    append("""<rect width="100%" height="100%" fill="#fff7df"/>""")
    draw()
    append("</svg>")
}

fun poster(print: Print): String = svg(480, 620) {
    val colors = palettes[print.palette]
    val random = Random(print.title.hashCode())
    val sun = random.nextInt(135, 345)
    val gleam = colors[2]
    val ink = colors.last()
    val id = print.id
    val number = if (id == 0) "PROOF" else id.toString().padStart(4, '0')
    append("""
        <defs>
          <linearGradient id="sky$id" x2="0" y2="1">
            <stop stop-color="${colors[0]}"/><stop offset="1" stop-color="${colors[1]}"/>
          </linearGradient>
          <clipPath id="frame$id"><rect x="22" y="22" width="436" height="476"/></clipPath>
        </defs>
        <g clip-path="url(#frame$id)">
          <rect width="480" height="365" fill="url(#sky$id)"/>
          <circle cx="$sun" cy="213" r="95" fill="$gleam"/>
    """)
    repeat(5) {
        val x = random.nextInt(75, 405)
        val y = random.nextInt(62, 172)
        append("""<path d="M$x $y q7 -1 11 5 q4 -6 11 -5 q-7 1 -11 9 q-4 -8 -11 -9" fill="$ink"/>""")
    }
    // Three ridges descend toward the water, leaving a channel for the sun.
    for (layer in 0..2) {
        val phase = random.nextDouble() * PI
        append("""<path fill="${colors[3 + layer]}" d="M0 347""")
        for (x in 0..480 step 6) {
            val rise = 62 * cos(x * PI / 243) + 21 * sin(x * .042 + phase) + random.nextInt(9)
            val y = 257 + layer * 40 - rise.toInt()
            append(" L$x $y")
        }
        append(""" V350 H0 Z"/>""")
    }
    append("""<rect y="346" width="480" height="155" fill="${colors[1]}"/>""")
    repeat(46) { i ->
        val y = 346 + i * 4
        val spread = random.nextInt(3, 42) + i
        val center = sun + random.nextInt(-18, 19)
        val color = colors[3 + i / 16]
        append("""<path d="M0 $y H${center - spread} M${center + spread} $y H480" stroke="$color" stroke-width="${1 + i / 12}"/>""")
    }
    append("""<path fill="$ink" d="M0 392 L112 440 176 449 315 504 H0 Z M480 409 L386 458 259 509 H480Z"/></g>""")
    val size = minOf(46, 640 / print.title.length)
    append("""
        <g fill="$ink">
          <text x="22" y="554" font-family="Georgia,serif" font-size="$size" font-weight="bold">${escape(print.title)}</text>
          <path stroke="$ink" d="M22 570H458"/>
          <g font-family="monospace" font-size="12" letter-spacing="2">
            <text x="22" y="593">AFTERGLOW / LANDSCAPES</text>
            <text x="458" y="593" text-anchor="end">N° $number</text>
          </g>
        </g>
    """)
}

fun contactSheet(prints: List<Print>): String = svg(1500, 1360) {
    append("""<text x="38" y="65" font-family="Georgia,serif" font-size="44">Afterglow / Contact sheet</text>""")
    for ((index, print) in prints.withIndex()) {
        val x = 20 + index % 3 * 490
        val y = 85 + index / 3 * 630
        append("""<g transform="translate($x $y)">${poster(print)}</g>""")
    }
}
