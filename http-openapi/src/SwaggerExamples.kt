package http.openapi

// Swagger UI 5.36 reads value but ignores OpenAPI 3.2 dataValue (4.19.1).
// Adapt only Example Objects in Swagger's parsed copy. A schema or payload may itself
// have properties called examples and dataValue. Local references point at components.
internal val swaggerExamples = """
function examplePlugin() {
  const each = (map, visit) => Object.values(map ?? {}).forEach(visit)
  function example(e) {
    if (e && Object.hasOwn(e, "dataValue")) {
      e.value = e.dataValue
      delete e.dataValue
    }
  }
  function field(f) {
    each(f?.examples, example)
    each(f?.content, media)
  }
  function media(m) {
    each(m?.examples, example)
    each(m?.encoding, encoding => each(encoding?.headers, field))
  }
  function message(m) {
    each(m?.headers, field)
    each(m?.content, media)
  }
  function operation(op) {
    each(op?.parameters, field)
    message(op?.requestBody)
    each(op?.responses, message)
    each(op?.callbacks, callback => each(callback, path))
  }
  function path(item) {
    each(item?.parameters, field)
    for (const method of "${fixed.joinToString(" ") { it.name.lowercase() }}".split(" ")) operation(item?.[method])
    each(item?.additionalOperations, operation)
  }
  function updateJsonSpec(original) {
    return doc => {
      each(doc?.paths, path)
      each(doc?.webhooks, path)
      const c = doc?.components
      each(c?.pathItems, path)
      each(c?.callbacks, callback => each(callback, path))
      each(c?.parameters, field)
      each(c?.headers, field)
      each(c?.requestBodies, message)
      each(c?.responses, message)
      each(c?.mediaTypes, media)
      each(c?.examples, example)
      return original(doc)
    }
  }
  return {statePlugins: {spec: {wrapActions: {updateJsonSpec}}}}
}
""".trimIndent().prependIndent("              ").trimStart()
