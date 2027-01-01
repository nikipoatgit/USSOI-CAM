/** @file The control page of the mock phone: draws its state and sends what is clicked. */

const element = (id) => document.getElementById(id)

async function request(path, body) {
  try {
    const response = await fetch(path, body && { method: 'POST', body: JSON.stringify(body) })
    if (response.ok) draw(await response.json())
  } catch {
    element('connection').textContent = 'The mock phone is not running.'
  }
}

/** A button that shows whether it is the present choice, or a plain one without `isOn`. */
function button(text, action, value, isOn) {
  const node = document.createElement('button')
  node.textContent = text
  if (isOn !== undefined) node.setAttribute('aria-pressed', isOn)
  node.onclick = () => request('/action', { action, value })
  return node
}

function cameraRow({ cameraId, label, canUnplug, isConnected, isShown, isRecording }) {
  const row = document.createElement('li')
  const name = document.createElement('span')
  const state = document.createElement('small')
  const words = [!isConnected && 'Unplugged', isShown && 'Shown', isRecording && 'Recording']
  state.textContent = words.filter(Boolean).join(', ')
  name.append(label, state)
  row.append(name)
  if (canUnplug) row.append(isConnected ? button('Unplug', 'unplug', cameraId) : button('Plug in', 'plug', cameraId))
  return row
}

let drawn = ''

function draw(state) {
  const { connection, linkDelayMs, cameras, isHot, link } = state
  element('connection').textContent = linkDelayMs === null ? connection : `${connection}, ${linkDelayMs} ms`
  // Buttons are replaced only when something changed, so that the keyboard focus stays.
  const key = JSON.stringify([cameras, isHot, link])
  if (key === drawn) return
  drawn = key
  element('cameras').replaceChildren(...cameras.map(cameraRow))
  element('hot').replaceChildren(button('Normal', 'hot', false, !isHot), button('Hot', 'hot', true, isHot))
  element('link').replaceChildren(
    ...['good', 'weak', 'very weak'].map((name) => button(name[0].toUpperCase() + name.slice(1), 'link', name, link === name)),
  )
}

// The numbers of EventTrigger.
element('moved').onclick = () => request('/action', { action: 'happen', value: 6 })
element('battery').onclick = () => request('/action', { action: 'happen', value: 2 })
element('offline').onclick = () => request('/action', { action: 'offline' })
request('/state')
setInterval(() => request('/state'), 1000)
