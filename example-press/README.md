# Afterglow

Turn a place name into a landscape poster. From the repository root, run

```sh
http-cloudflare/worker dev example-press
```

Open [the studio](http://localhost:8787/) at the port Wrangler prints. Change the title, choose
a palette, then **Queue print**. The first request creates the local D1 table. The preview
uses the title as a seed, so the finished print has the same coastline and its own number.
Click a finished print to download its SVG. **Download contact sheet** collects the six
most recent finished prints.

[Worker.kt](src/Worker.kt) describes the HTTP routes and registers two event handlers.
[Poster.kt](src/Poster.kt) draws both the proof and the print in Kotlin.
The [browser UI](public/) is served as static assets alongside the Worker.

| Step | Where to look |
|---|---|
| Preview | `GET /preview?title=Cape&palette=0` draws a proof without a write. |
| Order | `POST /prints` inserts the title and palette into D1, tries to queue the new ID and returns 202. If the send fails, the response includes `"deferred": true`. Keep that ID for the scheduled retry. |
| Print | The `print-jobs` consumer renders the SVG, stores it in R2 and marks the row ready. A retry writes the same object. |
| Gallery | `GET /prints` lists the newest 24 rows. `GET /art/1` streams the first poster from R2. |
| Sheet | The 18:00 UTC cron and `POST /sheet` both produce `GET /sheet`. The cron also resubmits up to 24 unfinished jobs in case an earlier queue send failed. |

## Run it from a terminal

```sh
host=http://localhost:8787
curl -sS "$host/prints" -H 'content-type: application/json' -d '{"title":"Porto Azul","palette":1}'
curl -sS "$host/prints"
```

Once a row has `ready` set to 1, use its ID in the download URL.
[Trigger the schedule locally](https://developers.cloudflare.com/workers/runtime-apis/handlers/scheduled/)
to try the daily job immediately.

```sh
curl -fsS "$host/art/1" -o print.svg
curl -fsS "$host/cdn-cgi/local/scheduled?cron=0+18+*+*+*"
curl -fsS "$host/sheet" -o contact-sheet.svg
```

The palette numbers are 0 for Ember, 1 for Tide and 2 for Haze. Titles must be nonblank,
at most 24 UTF-16 code units long and valid XML text without control characters.

This is a local example with unauthenticated writes, a placeholder database ID and no retention
policy. Each POST creates a new order. If you lose the response, check the gallery before
submitting again. The daily run only includes completed prints in the sheet, so recovered jobs can
appear in the next edition. Use
`http-cloudflare/worker check` to run the integration checks in fresh, temporary storage.
