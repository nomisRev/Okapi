const select = selector => document.querySelector(selector)
const form = select('form')
const title = select('#title')
const gallery = select('#gallery')
const publish = select('#publish')
const status = select('output')
const draft = () => ({ title: title.value.trim(), palette: Number(form.elements.palette.value) })
function preview() {
  const values = draft()
  select('.print').disabled = !values.title
  if (values.title) select('#proof').src = '/preview?' + new URLSearchParams(values)
}
form.oninput = preview
const suggestions = ['Pale Horizon', 'Porto Azul', 'The Long Way', 'Moonrise', 'Cape Solstice']
select('#shuffle').onclick = () => {
  title.value = suggestions.shift()
  suggestions.push(title.value)
  preview()
}
preview()

async function request(path, options) {
  const response = await fetch(path, options)
  if (!response.ok) throw Error('Request failed (' + response.status + '). Try again.')
  return response
}

let timer
let lastId
let pollUntil = Date.now() + 30000
let generation = 0
async function refresh() {
  const current = ++generation
  clearTimeout(timer)
  try {
    const prints = await (await request('/prints')).json()
    if (generation !== current) return
    select('#empty').hidden = prints.length > 0
    publish.disabled = !prints.some(print => print.ready)
    gallery.replaceChildren(...prints.map(print => {
      const link = document.createElement('a')
      link.textContent = print.title + (print.ready ? ' ↓' : ' · pending')
      if (print.ready) {
        link.href = '/art/' + print.id
        link.download = 'afterglow-' + print.id + '.svg'
        const img = new Image()
        img.alt = ''
        img.src = link.href
        link.prepend(img)
        if (lastId === print.id) {
          status.value = 'Print ' + print.id + ' is ready in Recent prints.'
          lastId = null
        }
      }
      return link
    }))
    if (prints.some(print => !print.ready)) {
      if (Date.now() < pollUntil) timer = setTimeout(refresh, 800)
      else status.value = 'Some prints are still pending. Reload to check again.'
    }
  } catch (error) {
    status.value = error.message
  }
}
form.onsubmit = async event => {
  event.preventDefault()
  try {
    const response = await request('/prints', {
      method:'POST', headers:{ 'Content-Type':'application/json' }, body:JSON.stringify(draft()),
    })
    const print = await response.json()
    lastId = print.id
    pollUntil = Date.now() + 30000
    status.value = print.deferred
      ? 'Print ' + lastId + ' saved. The daily job will retry delivery.'
      : 'Print ' + lastId + ' is in the queue.'
    await refresh()
  } catch (error) {
    status.value = error.message
  }
}
publish.onclick = async () => {
  try {
    await request('/sheet', { method:'POST' })
    const link = document.createElement('a')
    link.href = '/sheet?t=' + Date.now()
    link.download = 'afterglow-sheet.svg'
    link.click()
  } catch (error) {
    status.value = error.message
  }
}
refresh()
