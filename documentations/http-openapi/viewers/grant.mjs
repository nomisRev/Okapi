import assert from 'node:assert/strict'
import { fileURLToPath } from 'node:url'
import { chromium } from '../../../build/viewers/playwright/index.mjs'

const [api, issuer] = process.argv.slice(2)
const files = {
  'standalone.js': 'scalar/dist/browser/standalone.js',
  'swagger-ui-bundle.js': 'swagger/swagger-ui-bundle.js',
  'swagger-ui.css': 'swagger/swagger-ui.css',
  'oauth2-redirect.js': 'swagger/oauth2-redirect.js',
}
const browser = await chromium.launch({ channel: 'chrome' })
try {
  for (const viewer of ['scalar', 'swagger']) {
    const context = await browser.newContext({ locale: 'en-US', viewport: { width: 1500, height: 1000 } })
    context.setDefaultTimeout(20000)
    await context.route('**/*', route => {
      const url = new URL(route.request().url())
      if (url.origin === new URL(api).origin || url.origin === new URL(issuer).origin) return route.continue()
      const asset = files[url.pathname.split('/').pop()]
      if (url.origin === 'https://cdn.jsdelivr.net' && asset) {
        return route.fulfill({ path: fileURLToPath(new URL('../../../build/viewers/' + asset, import.meta.url)) })
      }
      return route.abort()
    })
    const page = await context.newPage()
    await page.goto(api + '/' + viewer)
    if (viewer === 'scalar') {
      await page.getByRole('button', { name: /Test Request/ }).first().click()
      const field = page.getByRole('combobox', { name: 'Client ID' })
      await field.click()
      await field.press('ControlOrMeta+a')
      await field.pressSequentially('docs')
      await field.press('Tab')
    } else {
      await page.getByRole('button', { name: 'Authorize', exact: true }).click()
      await page.getByRole('textbox', { name: 'client_id:' }).fill('docs')
      await page.getByText('select all', { exact: true }).click()
    }
    const callback = api + (viewer === 'scalar' ? '/scalar' : '/swagger/oauth2-redirect.html')
    const endpoint = issuer + '/protocol/openid-connect'
    // Observe the viewer's own requests. Never inject a token or print codes or credentials.
    const name = viewer === 'scalar' ? 'Authorize' : 'Apply given OAuth2 credentials'
    const [authorize, popup] = await Promise.all([
      context.waitForEvent('request', r => r.url().startsWith(endpoint + '/auth?')),
      context.waitForEvent('page'),
      page.getByRole('button', { name, exact: true }).click(),
    ])
    const params = new URL(authorize.url()).searchParams
    assert.equal(params.get('client_id'), 'docs')
    assert.equal(params.get('response_type'), 'code')
    assert.equal(params.get('redirect_uri'), callback)
    assert.equal(params.get('code_challenge_method'), 'S256', viewer + ' must use PKCE')
    assert.ok(params.get('code_challenge'))
    assert.ok(params.get('scope').split(' ').includes('profile'))
    await popup.locator('#username').fill('alice')
    await popup.locator('#password').fill('alice-password')
    const [back, issued] = await Promise.all([
      context.waitForEvent('request', r => r.url().startsWith(callback + '?')),
      context.waitForEvent('response', r => r.url() === endpoint + '/token' && r.request().method() === 'POST'),
      popup.locator('#kc-login').click(),
    ])
    const returned = new URL(back.url()).searchParams
    assert.ok(returned.get('code'))
    assert.ok(returned.get('state') === params.get('state'))
    assert.equal(issued.status(), 200)
    const form = new URLSearchParams(issued.request().postData())
    assert.equal(form.get('grant_type'), 'authorization_code')
    assert.equal(form.get('redirect_uri'), callback)
    assert.ok(form.get('code') === returned.get('code'))
    assert.ok(form.get('code_verifier'))
    assert.ok(!form.get('client_secret'))
    // The token response arrives before the viewer has updated its authorization state.
    if (viewer === 'scalar') {
      await page.getByRole('button', { name: /Clear Token/i }).waitFor()
    } else {
      await page.getByText('Authorized', { exact: true }).waitFor()
      await page.getByRole('button', { name: 'Close', exact: true }).last().click()
      await page.getByRole('button', { name: /GET .*me/ }).first().click()
      await page.getByText('Try it out', { exact: true }).click()
    }
    const send = viewer === 'scalar' ? /^Send .* request to/ : /^Execute$/
    const [result] = await Promise.all([
      page.waitForResponse(api + '/me'),
      page.getByRole('button', { name: send }).click(),
    ])
    assert.equal(result.status(), 200)
    assert.ok(result.request().headers().authorization?.startsWith('Bearer '))
    assert.equal(await result.text(), 'alice')
    console.log(viewer, 'Keycloak authorization code with S256 and profile scope, GET /team/api/me returned alice')
    await context.close()
  }
} finally {
  await browser.close()
}
