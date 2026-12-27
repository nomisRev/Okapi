// Reuse the pinned browser bundles installed by experiments/openapi-viewers/run.sh.
import { readFileSync, writeFileSync } from 'node:fs'
import assert from 'node:assert/strict'
import { chromium } from '../../build/viewers/playwright/index.mjs'

const dir = process.argv[2]
const origin = 'http://127.0.0.1:8080'
const assets = {
  'standalone.js': 'scalar/dist/browser/standalone.js',
  'swagger-ui-bundle.js': 'swagger/swagger-ui-bundle.js',
  'swagger-ui.css': 'swagger/swagger-ui.css',
  'redoc.standalone.js': 'redoc/bundles/redoc.standalone.js',
}
const source = readFileSync(dir + '/created.json', 'utf8')
// Only the specific operation and slots under study. Leave payload properties, schemas and refs alone.
function compatibility(doc) {
  const op = doc.paths?.['/users/{id}']?.put
  if (!op) return doc
  const slots = [...op.parameters, ...Object.values(op.requestBody.content)]
  for (const response of Object.values(op.responses)) {
    slots.push(...Object.values(response.content ?? {}), ...Object.values(response.headers ?? {}))
  }
  for (const slot of slots) {
    for (const example of Object.values(slot.examples ?? {})) {
      if (Object.hasOwn(example, 'dataValue')) {
        example.value = example.dataValue
        delete example.dataValue
      }
    }
  }
  return doc
}

function adapter() {
  return { statePlugins: { spec: { wrapActions: {
    updateJsonSpec: original => doc => original(compatibility(doc)),
  } } } }
}
const browser = await chromium.launch({ channel: 'chrome' })
try {
  for (const viewer of ['scalar', 'swagger', 'redoc']) {
    for (const field of viewer === 'swagger' ? ['adapter', 'dataValue', 'value'] : ['dataValue', 'value']) {
      const page = await browser.newPage({ viewport: { width: 1500, height: 1000 } })
      page.setDefaultTimeout(10000)
      let sent
      await page.route('**/*', route => {
        const request = route.request()
        const url = new URL(request.url())
        if (url.origin !== origin) return route.abort()
        if (url.pathname === '/') {
          let body = readFileSync(dir + '/' + viewer + '.html', 'utf8')
          if (field === 'adapter') body = body.replace('const ui = SwaggerUIBundle({',
            compatibility.toString() + adapter.toString() + 'const ui = SwaggerUIBundle({ plugins: [adapter],')
          return route.fulfill({ contentType: 'text/html', body })
        }
        if (url.pathname === '/openapi.json') return route.fulfill({
          contentType: 'application/json', body: field === 'value' ? JSON.stringify(compatibility(JSON.parse(source))) : source,
        })
        if (url.pathname.startsWith('/assets/')) {
          return route.fulfill({ path: 'build/viewers/' + assets[url.pathname.split('/').pop()] })
        }
        if (request.method() === 'PUT') {
          sent = [url.pathname, request.headers()['if-match'], request.postData()]
          return route.fulfill({ status: 201, json: { id: 42, name: 'Ada Stored' } })
        }
        return route.abort()
      })
      await page.goto(origin)
      await page.waitForLoadState('networkidle')
      const button = name => page.getByRole('button', { name }).first()
      if (viewer === 'swagger') {
        await button(/PUT .*users/).click()
        await button('Try it out').waitFor()
      }
      if (viewer === 'redoc') await page.getByRole('tab', { name: '201' }).first().click()
      if (viewer === 'scalar') await page.getByRole('tab', { name: /201 Created/ }).click()
      const missing = viewer === 'swagger' && field === 'dataValue'
      if (!missing) await page.getByText(/Ada Stored/).first().waitFor()
      const snapshot = await page.locator('body').ariaSnapshot()
      writeFileSync(dir + '/' + viewer + '-' + field + '.txt', snapshot)
      const received = missing || viewer === 'redoc' ? null : page.waitForResponse(r => r.request().method() === 'PUT')
      if (viewer === 'scalar') {
        await button(/Test Request/).click()
        await button(/^Send .* request to/).click()
      }
      if (viewer === 'swagger') {
        await button('Try it out').click()
        await button('Execute').click()
      }
      if (missing) await page.getByText(/Required field is not provided/).first().waitFor()
      else if (viewer !== 'redoc') {
        await received
        assert.equal(sent?.[0], '/users/42')
        assert.equal(sent[1], 'rev-A')
        assert.deepEqual(JSON.parse(sent[2]), { name: 'Ada Example' })
      }
      writeFileSync(dir + '/' + viewer + '-' + field + '-after.txt', await page.locator('body').ariaSnapshot())
      console.log(viewer, field, 'request visible', snapshot.includes('Ada Example'),
        '201 visible', snapshot.includes('Ada Stored'), 'sent', sent)
      await page.close()
    }
  }
} finally {
  await browser.close()
}
