// Only HTTP sees the outage. Cron and the consumer use the local queue and the same D1 and R2.
import app from '../example-press/build/worker/worker.mjs'

export default {
  ...app,
  fetch(request, env, ctx) {
    const PRINTS = { async send() { throw new Error('Queue unavailable') } }
    return app.fetch(request, { DB: env.DB, ART: env.ART, PRINTS }, ctx)
  },
}
