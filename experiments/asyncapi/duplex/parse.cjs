const assert = require("node:assert/strict")
const fs = require("node:fs")
const { Parser } = require("../../../build/asyncapi-probe/node_modules/@asyncapi/parser")

async function check() {
  const parser = new Parser()
  for (const kind of ["number", "object"]) {
    for (const variant of ["plain", "split", "union", "partition"]) {
      const file = kind + "-" + variant
      const {document, diagnostics} = await parser.parse(fs.readFileSync(__dirname + "/../../../build/duplex/" + file + ".json", "utf8"))
      assert.deepEqual(diagnostics.filter(d => d.severity === 0), [])
      assert.equal(document.channels().all().length, variant === "split" ? 2 : 1)
      for (const op of document.operations().all()) {
        assert.equal(op.messages().all().length, variant === "partition" ? 2 : 1)
      }
    }
  }
  console.log("The parser resolved all eight documents")
}
check().catch(error => { console.error(error); process.exitCode = 1 })
