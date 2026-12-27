// Run from the repository root with the local bundles installed by scripts/test-openapi.sh --viewers.
import { readFileSync, writeFileSync } from 'node:fs'
import { chromium } from '../../build/viewers/playwright/index.mjs'

const dir = process.argv[2]
const origin = 'http://127.0.0.1:8080'
const assets = {
  'standalone.js': 'scalar/dist/browser/standalone.js',
  'swagger-ui-bundle.js': 'swagger/swagger-ui-bundle.js',
  'swagger-ui.css': 'swagger/swagger-ui.css',
  'redoc.standalone.js': 'redoc/bundles/redoc.standalone.js',
}
const browser = await chromium.launch({ channel: 'chrome' })
console.log('Chrome', browser.version())
async function visit(viewer, key, variant = 'original') {
  const page = await browser.newPage({ viewport: { width: 1500, height: 1000 } })
  page.setDefaultTimeout(20000)
  const log = { viewer, key, variant }
  const doc = JSON.parse(readFileSync(dir + '/' + key + '.json', 'utf8'))
  const post = !!doc.paths['/' + key].post
  const op = doc.paths['/' + key][post ? 'post' : 'get']
  const media = Object.values((op.requestBody ?? op.responses['200']).content)[0]
  const sample = media.examples.default
  // Change only a throwaway copy of each viewer fixture, never the canonical file.
  if (variant === 'fields' || variant === 'fieldEncoding') {
    for (const [k, v] of Object.entries(sample.dataValue)) media.schema.properties[k].examples = [v]
    if (key === 'upload') media.schema.properties.cover.type = 'string'
  }
  if (variant === 'wire' || variant === 'wireString') media.examples.default = { value: sample.serializedValue }
  if (variant === 'wireString') media.schema = { type: 'string' }
  if (variant === 'explode' || variant === 'fieldEncoding') media.encoding = { copies: { style: 'form', explode: true } }
  if (variant === 'required') media.schema.required.push('copies')
  if (variant === 'noWire') delete sample.serializedValue
  const base = dir + '/' + key + '-' + viewer + '-' + variant
  await page.route('**/*', route => {
    const req = route.request()
    const url = new URL(req.url())
    if (url.origin !== origin) return route.abort()
    if (url.pathname === '/') return route.fulfill({
      contentType: 'text/html', body: readFileSync(dir + '/' + key + '-' + viewer + '.html', 'utf8'),
    })
    if (url.pathname === '/openapi.json') return route.fulfill({ json: doc })
    if (url.pathname.startsWith('/assets/')) return route.fulfill({
      path: 'build/viewers/' + assets[url.pathname.split('/').pop()],
    })
    if (req.method() === 'POST' && url.pathname === '/' + key) {
      log.sent = req.postData()?.replaceAll(/----WebKitFormBoundary\w+/g, 'BOUNDARY') ?? null
      return route.fulfill({ status: 204 })
    }
    if (url.pathname === '/cover.bin') log.fetched = true
    return route.abort()
  })
  try {
    await page.goto(origin)
    await page.waitForLoadState('networkidle')
    const button = name => page.getByRole('button', { name }).first()
    if (viewer === 'swagger') await button(post ? /POST .*\// : /GET .*\//).click()
    await page.waitForTimeout(300)
    const snapshot = await page.locator('body').ariaSnapshot()
    writeFileSync(base + '.txt', snapshot)
    log.markers = snapshot.match(/Ada|FirstBook|LastBook|published|event:|cover\.bin/g) ?? []
    log.inputs = await page.locator('input,textarea').evaluateAll(nodes => nodes.map(n => n.value))
    if (post && viewer !== 'redoc') {
      if (viewer === 'scalar') {
        await button(/Test Request/).click()
        await button(/^Send .* request to/).click()
      } else {
        await button('Try it out').click()
        await button('Execute').click()
      }
      await page.waitForTimeout(500)
      writeFileSync(base + '-sent.txt', await page.locator('body').ariaSnapshot())
    }
  } catch (e) {
    log.error = e.message.slice(0, 100)
    process.exitCode = 1
  } finally {
    console.log(JSON.stringify(log))
    await page.close()
  }
}
try {
  for (const key of ['order', 'multi', 'upload', 'feed', 'lines', 'import', 'download']) {
    await Promise.all(['scalar', 'swagger', 'redoc'].map(v => visit(v, key)))
  }
  for (const variant of ['fields', 'wire', 'noWire']) {
    const viewer = variant === 'noWire' ? 'scalar' : 'swagger'
    const keys = variant === 'fields' ? ['order', 'multi', 'upload'] : ['feed', 'lines', 'import']
    await Promise.all(keys.map(key => visit(viewer, key, variant)))
  }
  await Promise.all(['explode', 'required'].map(variant => visit('scalar', 'multi', variant)))
  await Promise.all([visit('swagger', 'order', 'fieldEncoding'), visit('swagger', 'multi', 'fieldEncoding'),
    visit('swagger', 'import', 'wireString')])
} finally {
  await browser.close()
}
