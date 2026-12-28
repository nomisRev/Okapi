// Independent semantic check, including the channel-local message references.
const assert = require("node:assert/strict")
const fs = require("node:fs")
const { Parser } = require("../build/asyncapi-probe/node_modules/@asyncapi/parser")

async function check() {
  const text = fs.readFileSync(process.argv[2] + "/asyncapi.json", "utf8")
  const { document, diagnostics } = await new Parser().parse(text)
  for (const item of diagnostics) console.log(item.severity, item.code, item.path.join("/"), item.message)
  assert.ok(document)
  assert.equal(diagnostics.filter(d => d.severity === 0).length, 0)
  assert.equal(document.channels().all().length, 5)
  assert.equal(document.operations().all().length, 8)
  for (const op of document.operations().all()) {
    assert.equal(op.channels().all().length, 1)
    assert.equal(op.messages().all().length, 1)
  }
  console.log("AsyncAPI parser resolved five channels and eight operations")
  const binary = process.argv[2] + "/binary.json"
  if (fs.existsSync(binary)) {
    const result = await new Parser().parse(fs.readFileSync(binary, "utf8"))
    assert.deepEqual(result.diagnostics.filter(d => d.severity === 0), [])
    assert.equal(result.document.operations().all().length, 4)
  }
  const duplicate = JSON.parse(text)
  const messages = duplicate.channels.getEcho.messages
  messages.copy = Object.values(messages)[0]
  const second = await new Parser().parse(JSON.stringify(duplicate))
  console.log("Parser errors after duplicating the echo message:", second.diagnostics.filter(d => d.severity === 0).length)
}

check().catch(error => { console.error(error); process.exitCode = 1 })
