package tickets

import http.HtmlDocument
import kotlinx.io.bytestring.encodeToByteString

private fun euros(cents: Long) = "€${cents / 100}.${(cents % 100).toString().padStart(2, '0')}"

internal fun listingPage(remaining: Int, price: Int?, signedIn: Boolean): HtmlDocument {
    val available = minOf(remaining, 4)
    val purchase = when {
        price == null -> "<h2>Sales are paused</h2><p>Please check back later.</p>"
        available == 0 -> "<h2>Sold out</h2><p>All seats have been reserved.</p>"
        else -> {
            val quantities = (1..available).joinToString("") {
                """<input type="radio" name="seats" id="q$it" value="$it" ${if (it == 1) "checked" else ""}><label for="q$it">$it</label>"""
            }
            """
            <h2>${euros(price.toLong())} <small>per seat</small></h2>
            <form method="post" action="/tickets">
              <fieldset><legend>Seats · $remaining available</legend>$quantities</fieldset>
              <button>Book tickets <span>→</span></button>
            </form>
            <p>One booking per account. No payment required.</p>
            """
        }
    }
    val session = if (signedIn) """<form method="post" action="/logout"><button class="link">Sign out</button></form>""" else "Local preview"
    return page(purchase, session)
}

internal fun receiptPage(ticket: Ticket) = page("""
    <h2>Booking confirmed</h2>
    <p>${ticket.seats} ${if (ticket.seats == 1) "seat" else "seats"} · ${euros(ticket.cents)}</p>
    <p>Show this booking at the door. Doors open at 19:00.</p>
    <a href="/tickets">Back to tickets</a>
""", "Booking #${-ticket.key}")

internal fun refusalPage(reason: Refusal) = page("""
    <h2>${when (reason) {
        Refusal.SoldOut -> "Too few seats left"
        Refusal.ReusedKey -> "You already have a booking"
        Refusal.InvalidQuantity -> "Choose one to four seats"
        Refusal.Expired -> "Your hold expired"
        Refusal.Closed, Refusal.Unknown -> "Booking unavailable"
    }}</h2>
    <a href="/tickets">Back to tickets</a>
""", "Box office")

// Only fixed copy and numeric values are interpolated. No user or provider text enters the HTML.
private fun page(panel: String, session: String) = HtmlDocument("""
<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Night Tide · Quay Hall</title>
<style>
*{box-sizing:border-box}body{margin:0;background:#f4efe4;color:#142d37;font:16px system-ui}
main{width:min(980px,92%);margin:5vh auto}header,footer,button{display:flex;align-items:center;justify-content:space-between}
header,footer,legend{font:600 13px monospace;letter-spacing:.08em;text-transform:uppercase}
header{padding-bottom:22px;border-bottom:2px solid}strong{font:bold 23px Georgia;letter-spacing:-.05em;text-transform:none}
article{display:grid;grid-template-columns:1.55fr 1fr;margin:36px 0;background:#fffdf6;box-shadow:0 12px 35px #49310b10}
section{position:relative;overflow:hidden;padding:7%;background:#102e3a;color:#fff4d8}
h1{font:normal clamp(52px,8vw,95px)/.93 Georgia;letter-spacing:-.065em;margin:28px 0 0}
svg{display:block;width:118%;margin:-2% -9% -10%}aside{padding:10%;align-self:center}
h2{font:normal 36px/1.1 Georgia;margin:0 0 24px}small,p{font:14px/1.5 system-ui;color:#475c61}
fieldset{padding:0;margin:0;border:0}legend{padding:0 0 16px}label{cursor:pointer;display:inline-grid;place-items:center;
width:44px;height:44px;border:1px solid #879999;border-radius:50%;margin:0 8px 8px 0}
input{position:absolute;opacity:0;width:1px;height:1px}input:checked+label{background:#102e3a;color:white}
input:focus-visible+label{outline:3px solid #e07343}button{border:0;cursor:pointer;background:#ff855f;color:#102e3a;
padding:14px 18px;font:bold 16px system-ui;width:100%;margin:20px 0 0}button:hover{background:#ffa381}
.link,a{color:inherit;text-decoration:underline;background:none;margin:0;padding:0;font:inherit}span{font-size:22px}
footer{border-top:1px solid;padding:18px 0;gap:14px;flex-wrap:wrap}
@media(max-width:680px){article{grid-template-columns:1fr;margin:18px 0}aside{padding:8%}main{margin:22px auto}}
</style></head>
<body><main><header><strong>Quay Hall</strong>$session</header>
<article><section>LIVE AT THE WATERFRONT<h1>Night Tide</h1>
<svg viewBox="0 0 500 254" aria-hidden="true">
<circle cx="335" cy="130" r="115" fill="#ff855f"/>
<path fill="#102e3a" d="M0 94Q110 46 264 145T500 125V254H0Z"/>
${(0..10).joinToString("") { i ->
    """<path transform="translate(0 ${i * 13})" fill="none" stroke="#90d5bb" stroke-width="2.5" d="M-20 104Q110 46 264 145T530 103"/>"""
}}
</svg></section><aside>$panel</aside></article>
<footer>18 July 2027 · 20:00 <span>✳</span> Quay Hall · Antwerp</footer></main></body></html>
""".trimIndent().encodeToByteString())
