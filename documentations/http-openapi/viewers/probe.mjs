// Run from the repository root via run.sh. Save accessible text for manual inspection.
import assert from 'node:assert/strict'
import { readFileSync, writeFileSync } from 'node:fs'
import { createServer } from 'node:http'
import { dirname, join, basename } from 'node:path'
import { gzipSync } from 'node:zlib'
import { chromium } from '../../../build/viewers/playwright/index.mjs'

const dir = 'build/viewers/'
const assets = new Map()
for (const [name, path] of Object.entries({
  'scalar.js': 'scalar/dist/browser/standalone.js',
  'swagger.js': 'swagger/swagger-ui-bundle.js',
  'swagger.css': 'swagger/swagger-ui.css',
  'redoc.js': 'redoc/bundles/redoc.standalone.js',
})) {
  const bytes = readFileSync(dir + path)
  assets.set(name, bytes)
  assets.set('assets/' + basename(path), bytes)
  console.log(name, bytes.length, 'bytes, gzip -9', gzipSync(bytes, { level: 9 }).length)
}

const pages = {
  scalar: `<div id="app"></div><script src="./scalar.js"></script>
    <script>Scalar.createApiReference("#app", {url:"./openapi.json",withDefaultFonts:false,telemetry:false})</script>`,
  swagger: `<link rel="stylesheet" href="./swagger.css"><div id="app"></div>
    <script src="./swagger.js"></script>
    <script>window.ui=SwaggerUIBundle({url:"./openapi.json",dom_id:"#app",validatorUrl:null,docExpansion:"full"})</script>`,
  redoc: `<redoc spec-url="./openapi.json" disable-telemetry="true"></redoc>
    <script type="module" src="./redoc.js"></script>`,
}

const prefix = '/team/api'
const docs = prefix + '/docs/'
const servers = [{ url: prefix }]
const feed = JSON.parse(readFileSync(process.argv[2]))
const mounted = JSON.parse(readFileSync(join(dirname(process.argv[2]), 'viewers.json')))
const response = (content, type = 'application/json') => ({
  responses: { 200: { description: 'OK', content: { [type]: content } } },
})
const record = key => ({ type: 'object', properties: { [key]: { type: 'string' } } })
const books = (path, components = {}) => ({
  openapi: '3.2.0', info: { title: 'Library', version: '1' }, servers, paths: { '/books': path }, components,
})
const simple = response({ schema: record('echoValue') })
const tree = { $ref: '#/components/schemas/Tree' }
const cases = {
  mounted: mounted.document,
  directory: JSON.parse(readFileSync('examples/example/testResources/openapi.json')),
  feed,
  live: { ...feed, servers },
  lines: books({ get: response({ itemSchema: record('lineMarker') }, 'application/x-ndjson') }),
  payment: books({ get: response({ schema: { $ref: '#/components/schemas/Source' } }) }, feed.components),
  union: books({ get: response({ schema: { anyOf: [record('iban'), record('number')] } }) }),
  tree: books({ get: response({ schema: tree }) }, {
    schemas: { Tree: { type: 'object', properties: { name: { type: 'string' }, child: tree } } },
  }),
  query: books({ query: { ...simple, summary: 'Query books' } }),
  custom: books({ additionalOperations: { PURGE: { ...simple, summary: 'Purge books' } } }),
  auth: books({ get: { ...simple, security: [{ bearer: [] }] } }, {
    securitySchemes: { bearer: { type: 'http', scheme: 'bearer' } },
  }),
}

// Serial cases. Hold the stream open until the browser has been inspected.
let current
const server = createServer((req, res) => {
  const send = (type, body) => res.writeHead(200, { 'Content-Type': type }).end(body)
  if (req.url.startsWith(docs)) {
    if (req.headers.cookie !== 'session=probe') return res.writeHead(401).end()
    const name = req.url.slice(docs.length)
    if (name === 'guide') return send('text/html', mounted[current.viewer])
    if (name === 'guide/openapi.json') return send('application/json', JSON.stringify(mounted.document))
    if (!name) return send('text/html', '<!doctype html><meta charset="utf-8">' + current.html)
    if (name === 'openapi.json') return send('application/json', JSON.stringify(current.doc))
    if (assets.has(name)) return send(name.endsWith('.css') ? 'text/css' : 'text/javascript', assets.get(name))
  }
  if (req.url === prefix + '/books' || req.url === prefix + '/feed') {
    current.call = [req.method, req.url, req.headers.authorization]
    if (req.url.endsWith('/books')) return send('application/json', '{"echoValue":"RECEIVED"}')
    res.writeHead(200, { 'Content-Type': 'text/event-stream' })
    res.write('event: updated\ndata: {"via":"card","number":"FIRSTVALUE"}\n\n')
    current.finish = () => res.end('data: {"via":"bank","iban":"LASTVALUE"}\n\n')
    return
  }
  res.writeHead(404).end()
})

async function exercise(page, viewer, name, snapshot) {
  const method = { mounted: 'PURGE', live: 'GET', query: 'QUERY', custom: 'PURGE', auth: 'GET' }[name]
  if (viewer === 'redoc' || !method) return
  if (viewer === 'scalar') {
    await page.getByRole('button', { name: /Test Request/ }).first().click()
    if (name === 'auth') await page.getByRole('textbox', { name: 'Bearer Token' }).fill('probe')
    await page.getByRole('button', { name: /^Send .* request to/ }).click()
  } else {
    if (name === 'mounted') await page.getByRole('button', { name: /PURGE .*Purge books/ }).click()
    if (name === 'auth') await page.evaluate(() => window.ui.preauthorizeApiKey('bearer', 'probe'))
    await page.getByText('Try it out', { exact: true }).click()
    await page.getByText('Execute', { exact: true }).click()
  }
  if (name === 'live') {
    // Observe the first event before releasing the second. No stream completion timeout assumption.
    await page.getByText(/FIRSTVALUE/).first().waitFor({ timeout: 2000 }).catch(() => {})
    console.log(viewer, 'first event visible before close', (await snapshot('-open')).includes('FIRSTVALUE'))
    current.finish()
    await page.getByText(/LASTVALUE/).first().waitFor()
  } else {
    await page.getByText(/RECEIVED/).first().waitFor()
  }
  assert.deepEqual(current.call, [method, prefix + (name === 'live' ? '/feed' : '/books'),
    name === 'auth' ? 'Bearer probe' : undefined])
  await snapshot('-sent')
  console.log(viewer, name, current.call)
}

const browser = await chromium.launch({ channel: 'chrome' })
console.log('Chrome', browser.version())
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
const origin = 'http://127.0.0.1:' + server.address().port
try {
  assert.equal((await fetch(origin + docs + 'openapi.json')).status, 401)
  for (const [viewer, html] of Object.entries(pages)) {
    const blocked = new Set()
    for (const [name, doc] of Object.entries(cases)) {
      current = { doc, html, viewer }
      const page = await browser.newPage({ viewport: { width: 1500, height: 1000 } })
      page.setDefaultTimeout(8000)
      const errors = []
      page.on('pageerror', e => errors.push(e.message))
      await page.route('**/*', route => {
        if (new URL(route.request().url()).origin === origin) return route.continue()
        blocked.add(route.request().url())
        return route.abort()
      })
      const snapshot = async suffix => {
        const text = await page.locator('body').ariaSnapshot()
        writeFileSync(dir + viewer + '-' + name + suffix + '.txt', text)
        return text
      }
      await page.context().addCookies([{ url: origin + docs, name: 'session', value: 'probe' }])
      const guide = name === 'mounted'
      const loaded = page.waitForResponse(origin + docs + (guide ? 'guide/' : '') + 'openapi.json')
      await page.goto(origin + docs + (guide ? 'guide' : ''))
      assert.equal((await loaded).status(), 200)
      await page.waitForLoadState('networkidle')
      const initial = await snapshot('')
      assert.match(initial, /Directory|books|feed/i, viewer + ' ' + name)
      if (guide) {
        assert.match(initial, /Purge books/)
        assert.match(await page.title(), /Library & Co/)
      }
      if (viewer === 'swagger' && name === 'custom') {
        console.log('Swagger UI offers PURGE by default', initial.includes('Try it out'))
        current.html = html.replace('docExpansion:', 'supportedSubmitMethods:["PURGE"],docExpansion:')
        await page.reload({ waitUntil: 'networkidle' })
      }
      await exercise(page, viewer, name, snapshot)
      assert.deepEqual(errors, [], viewer + ' ' + name)
      await page.close()
    }
    console.log(viewer, 'blocked', [...blocked])
  }
} finally {
  await browser.close()
  server.close()
}
