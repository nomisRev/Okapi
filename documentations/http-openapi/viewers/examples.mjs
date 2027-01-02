// Reuse the pinned browser bundles installed by documentations/http-openapi/viewers/run.sh.
import { readFileSync, writeFileSync } from 'node:fs'
import assert from 'node:assert/strict'
import { chromium } from '../../../build/viewers/playwright/index.mjs'

const dir = process.argv[2]
const origin = 'http://127.0.0.1:8080'
const assets = {
  'standalone.js': 'scalar/dist/browser/standalone.js',
  'swagger-ui-bundle.js': 'swagger/swagger-ui-bundle.js',
  'swagger-ui.css': 'swagger/swagger-ui.css',
  'redoc.standalone.js': 'redoc/bundles/redoc.standalone.js',
}
const pages = ['scalar', 'swagger', 'redoc']
if (process.argv.includes('--forms')) pages.push('order', 'multi')
if (process.argv.includes('--streams')) pages.push('lines', 'events-in')
const browser = await chromium.launch({ channel: 'chrome' })
try {
  for (const viewer of pages) {
    const form = viewer === 'order' || viewer === 'multi'
    const stream = viewer === 'lines' || viewer === 'events-in'
    const source = readFileSync(dir + '/' + (form || stream ? viewer : 'created') + '.json', 'utf8')
    if (!form && !stream) assert.equal(JSON.parse(source).paths['/users/{id}'].put.parameters[0].examples.created.dataValue, 42)
    const page = await browser.newPage({ viewport: { width: 1500, height: 1000 } })
    page.setDefaultTimeout(10000)
    let sent
    await page.route('**/*', route => {
      const request = route.request()
      const url = new URL(request.url())
      if (url.origin !== origin) return route.abort()
      if (url.pathname === '/') {
        const body = readFileSync(dir + '/' + viewer + '.html', 'utf8')
        return route.fulfill({ contentType: 'text/html', body })
      }
      if (url.pathname === '/openapi.json') return route.fulfill({
        contentType: 'application/json', body: source,
      })
      if (url.pathname.startsWith('/assets/')) {
        return route.fulfill({ path: 'build/viewers/' + assets[url.pathname.split('/').pop()] })
      }
      if ((form || stream) && request.method() === 'POST' && url.pathname === '/' + viewer) return route.fulfill({ status: 204 })
      if (request.method() === 'PUT') {
        sent = [url.pathname, request.headers()['if-match'], request.postData()]
        return route.fulfill({ status: 201, json: { id: 42, name: 'Ada Stored' } })
      }
      return route.abort()
    })
    await page.goto(origin)
    await page.waitForLoadState('networkidle')
    const button = name => page.getByRole('button', { name }).first()
    if (form || stream) {
      await button(/POST .*\//).click()
      await button('Try it out').click()
      const submitted = page.waitForRequest(r => r.method() === 'POST' && new URL(r.url()).pathname === '/' + viewer)
      await button('Execute').click()
      const request = await submitted
      const type = request.headers()['content-type']
      if (stream) {
        const content = JSON.parse(source).paths['/' + viewer].post.requestBody.content
        const example = content[type.split(';')[0]].examples.default
        assert.equal(request.postData(), example.serializedValue)
        console.log('swagger', viewer, JSON.stringify(request.postData()))
        await page.close()
        continue
      }
      assert.equal(type.split(';')[0], viewer === 'order' ? 'application/x-www-form-urlencoded' : 'multipart/form-data')
      const fields = await new Response(request.postDataBuffer(), { headers: { 'Content-Type': type } }).formData()
      assert.deepEqual(fields.getAll('title'), ['Ada + tea & 茶'])
      assert.deepEqual(fields.getAll('copies'), ['2', '7'])
      assert.equal(fields.get('gift'), 'false')
      assert.equal(fields.has('note'), false)
      console.log('swagger', viewer, [...fields])
      await page.close()
      continue
    }
    if (viewer === 'swagger') {
      // Exercise the same plugin on reusable objects and a custom method. The nested
      // fields are ordinary user data, even when they happen to look like examples.
      const payload = { examples: { nested: { dataValue: 'unchanged' } } }
      const adapted = await page.evaluate(data => {
        const plugin = examplePlugin().statePlugins.spec.wrapActions
        const header = { examples: { n: { dataValue: 0 } } }
        const response = { headers: { Count: header } }
        return plugin.updateJsonSpec(doc => doc)({
          components: {
            examples: { item: { dataValue: data }, absent: { dataValue: null }, old: { value: false } },
            schemas: { Payload: { examples: [data] } }
          },
          paths: { '/test': { additionalOperations: { PURGE: { responses: { 200: response } } } } }
        })
      }, payload)
      assert.deepEqual(adapted.components.examples, {
        item: { value: payload }, absent: { value: null }, old: { value: false }
      })
      assert.deepEqual(adapted.components.schemas.Payload.examples, [payload])
      assert.deepEqual(adapted.paths['/test'].additionalOperations.PURGE.responses[200].headers.Count.examples.n, { value: 0 })
      await button(/PUT .*users/).click()
      await button('Try it out').waitFor()
    }
    if (viewer === 'redoc') await page.getByRole('tab', { name: '201' }).first().click()
    if (viewer === 'scalar') await page.getByRole('tab', { name: /201 Created/ }).click()
    await page.getByText(/Ada Stored/).first().waitFor()
    const snapshot = await page.locator('body').ariaSnapshot()
    writeFileSync(dir + '/' + viewer + '.txt', snapshot)
    assert.match(snapshot, /Ada Example/)
    const received = viewer === 'redoc' ? null : page.waitForResponse(r => r.request().method() === 'PUT')
    if (viewer === 'scalar') {
      await button(/Test Request/).click()
      await button(/^Send .* request to/).click()
    }
    if (viewer === 'swagger') {
      await button('Try it out').click()
      await button('Execute').click()
    }
    if (viewer !== 'redoc') {
      await received
      assert.equal(sent?.[0], '/users/42')
      assert.equal(sent[1], 'rev-A')
      assert.deepEqual(JSON.parse(sent[2]), { name: 'Ada Example' })
    }
    writeFileSync(dir + '/' + viewer + '-after.txt', await page.locator('body').ariaSnapshot())
    console.log(viewer, 'request visible', snapshot.includes('Ada Example'),
      '201 visible', snapshot.includes('Ada Stored'), 'sent', sent)
    await page.close()
  }
} finally {
  await browser.close()
}
