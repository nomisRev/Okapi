package http.openapi

// Swagger UI 5.36 reads value but ignores OpenAPI 3.2 dataValue (4.19.1).
// Visit only the relevant objects in Swagger's parsed copy. Payloads can themselves
// contain properties called examples and dataValue.
internal val swaggerExamples = """
function examplePlugin() {
  const each = (map, visit) => Object.values(map ?? {}).forEach(visit)
  function example(e) {
    if (e && Object.hasOwn(e, "dataValue")) {
      e.value = e.dataValue
      delete e.dataValue
      delete e.serializedValue
    }
  }
  function field(f) {
    each(f?.examples, example)
    each(f?.content, media)
  }
  function media(m) {
    each(m?.examples, e => {
      // Try it out sends the serialized sequence.
      if (m.itemSchema && e?.serializedValue != null) e.dataValue = e.serializedValue
      example(e)
    })
    each(m?.encoding, encoding => each(encoding?.headers, field))
  }
  function message(m) {
    each(m?.headers, field)
    each(m?.content, media)
  }
  // The form editor seeds each input from its property schema and checks "Send empty"
  // by default. Change only the editor's props, keeping user edits and the document intact.
  const RequestBody = (Original, {React}) => props => {
    let {requestBody, requestBodyInclusionSetting: include} = props
    const content = requestBody.get("content")
    const type = props.contentType || content?.keySeq().first()
    const media = content?.get(type)
    if (media?.has("itemSchema")) {
      // Swagger's JSON sampler would quote the entire stream a second time.
      const fn = {...props.fn, getSampleSchema: (...args) =>
        typeof args[3] === "string" ? args[3] : props.fn.getSampleSchema(...args)}
      return React.createElement(Original, {...props, fn})
    }
    if (type !== "application/x-www-form-urlencoded" && type !== "multipart/form-data") {
      return React.createElement(Original, props)
    }
    const examples = media?.get("examples")
    const values = (examples?.get("default") ?? examples?.first())?.get("value")?.toJS?.()
    if (!values || typeof values !== "object") return React.createElement(Original, props)
    const path = ["content", type, "schema", "properties"]
    const properties = requestBody.getIn(path)
    properties?.forEach((schema, key) => {
      if (!schema?.set) return
      const present = Object.hasOwn(values, key)
      if (!present && !include.has(key)) include = include.set(key, false)
      const empty = schema.get("type") === "array" ? [] : ""
      const input = schema.set("examples", [present ? values[key] : empty])
      requestBody = requestBody.setIn([...path, key], input)
    })
    return React.createElement(Original, {...props, requestBody, requestBodyInclusionSetting: include})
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
  return {wrapComponents: {RequestBody}, statePlugins: {spec: {wrapActions: {updateJsonSpec}}}}
}
""".trimIndent().prependIndent("              ").trimStart()
