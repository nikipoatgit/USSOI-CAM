/**
 * @file What each camera sees. A scene draws one moment in its own units, and the caller scales it, so that it is sharp
 * at every size. Everything is worked out from the time, so a scene that is drawn less often still moves at its speed.
 */

const TURN = Math.PI * 2
/** The same number from 0 to 1 every time, for things that look random. */
const noise = (n) => {
  const x = Math.sin(n * 127.1) * 43758.5453
  return x - Math.floor(x)
}
/** Goes from 0 to 1 and back in `period` seconds, at the same speed all the time. */
const pingPong = (t, period) => 1 - Math.abs(((t / period) % 1) * 2 - 1)

function disc(g, x, y, radius, color) {
  g.fillStyle = color
  g.beginPath()
  g.arc(x, y, radius, 0, TURN)
  g.fill()
}

function polygon(g, color, ...points) {
  g.fillStyle = color
  g.beginPath()
  points.forEach(([x, y]) => g.lineTo(x, y))
  g.fill()
}

function vertical(g, height, ...colors) {
  const gradient = g.createLinearGradient(0, 0, 0, height)
  colors.forEach((color, i) => gradient.addColorStop(i / (colors.length - 1), color))
  return gradient
}

/** A drive along a winding road. */
function road(g, w, h, t) {
  const horizon = h * 0.42
  const bend = Math.sin(t * 0.35) * w * 0.16
  g.fillStyle = vertical(g, horizon, '#5b9bd5', '#cfe5f5')
  g.fillRect(0, 0, w, horizon)
  disc(g, w * 0.78 - bend * 0.6, h * 0.12, h * 0.05, '#ffe9a0')
  g.fillStyle = '#6d8a78'
  g.beginPath()
  g.moveTo(0, horizon)
  for (let x = 0; x <= w; x += w / 60) {
    const far = x + bend * 1.5 + t * 6
    g.lineTo(x, horizon - h * (0.05 + 0.035 * Math.sin(far / 130) + 0.02 * Math.sin(far / 47)))
  }
  g.lineTo(w, horizon)
  g.fill()

  // `near` is 0 at the horizon and 1 at the lower edge.
  const y = (near) => horizon + (h - horizon) * near
  const middle = (near) => w / 2 + bend * (1 - near) ** 2
  const half = (near) => w * (0.012 + 0.4 * near)
  const across = (near, side) => middle(near) + half(near) * side

  const travelled = t * 1.6
  const count = 48
  const strips = Array.from({ length: count }, (_, i) => {
    const [a, b] = [(i / count) ** 2, ((i + 1) / count) ** 2]
    const depth = 1 / (a + 0.06) // how far away this strip is
    return { a, b, isLight: Math.floor(depth * 0.9 + travelled * 2) % 2 === 0 }
  })
  // Each strip reaches under the next one, so that no lines show between them.
  for (const { a, isLight } of strips) {
    g.fillStyle = isLight ? '#5f9a4a' : '#558c42'
    g.fillRect(0, y(a), w, h - y(a))
  }
  const band = ({ a, b }, color, left, right) => {
    const end = Math.min(1, b + 0.01)
    polygon(g, color, [across(a, left), y(a)], [across(a, right), y(a)], [across(end, right), y(end)], [across(end, left), y(end)])
  }
  strips.forEach((strip) => band(strip, strip.isLight ? '#d8d8d8' : '#c0392b', -1.12, 1.12))
  strips.forEach((strip) => band(strip, '#4a4d52', -1, 1))
  strips.filter((strip) => strip.isLight).forEach((strip) => band(strip, '#f4f4f4', -0.025, 0.025))
  for (let i = 0; i < 10; i++) {
    const near = (((i + travelled * 0.9) / 10) % 1) ** 3
    const side = i % 2 ? 1.6 : -1.6
    const [x, base, size] = [across(near, side), y(near), h * (0.02 + 0.75 * near)]
    g.fillStyle = '#6b4a2f'
    g.fillRect(x - size * 0.04, base - size * 0.4, size * 0.08, size * 0.4)
    polygon(g, '#2f6b3a', [x - size * 0.24, base - size * 0.3], [x, base - size], [x + size * 0.24, base - size * 0.3])
  }
}

/** A ball that jumps through a room. */
function ball(g, w, h, t) {
  const floor = h * 0.8
  g.fillStyle = vertical(g, floor, '#f2dcc0', '#e6bd8f')
  g.fillRect(0, 0, w, floor)
  g.fillStyle = '#9a6240'
  g.fillRect(0, floor, w, h - floor)
  g.strokeStyle = '#7f4e31'
  g.lineWidth = h * 0.005
  for (let i = -6; i <= 6; i++) {
    g.beginPath()
    g.moveTo(w / 2 + i * w * 0.1, floor)
    g.lineTo(w / 2 + i * w * 0.2, h)
    g.stroke()
  }
  const radius = h * 0.12
  const at = (time) => {
    const jump = (time / 1.1) % 1
    return { x: radius + pingPong(time, 7) * (w - 2 * radius), y: floor + h * 0.05 - radius - h * 0.52 * 4 * jump * (1 - jump), jump }
  }
  for (let i = 5; i > 0; i--) {
    const { x, y } = at(t - i * 0.05)
    disc(g, x, y, radius * (1 - i * 0.08), `rgba(214, 48, 49, ${0.16 - i * 0.025})`)
  }
  const { x, y, jump } = at(t)
  const height = 4 * jump * (1 - jump)
  g.fillStyle = `rgba(0, 0, 0, ${0.35 - 0.22 * height})`
  g.beginPath()
  g.ellipse(x, floor + h * 0.055, radius * (1 - 0.35 * height), radius * 0.2, 0, 0, TURN)
  g.fill()
  const flat = Math.max(0, 0.22 - height) // the ball is flatter where it touches the floor
  g.save()
  g.translate(x, y + radius * flat)
  g.scale(1 + flat, 1 - flat)
  g.rotate((x / radius) * 0.9)
  disc(g, 0, 0, radius, '#d63031')
  g.fillStyle = '#ffffff'
  for (let i = 0; i < 3; i++) {
    g.beginPath()
    g.moveTo(0, 0)
    g.arc(0, 0, radius, (i * TURN) / 3, (i * TURN) / 3 + TURN / 6)
    g.fill()
  }
  g.restore()
}

/** A radar screen whose beam lights up echoes. */
function radar(g, w, h, t) {
  g.fillStyle = '#04140a'
  g.fillRect(0, 0, w, h)
  const [x, y, radius] = [w / 2, h * 0.47, h * 0.42]
  const beam = (t * 1.5) % TURN
  g.save()
  g.translate(x, y)
  disc(g, 0, 0, radius, '#07230f')
  for (let i = 0; i < 40; i++) {
    g.fillStyle = `rgba(60, 255, 120, ${0.32 * (1 - i / 40)})`
    g.beginPath()
    g.moveTo(0, 0)
    g.arc(0, 0, radius, beam - (i + 1) * 0.03, beam - i * 0.03 + 0.003)
    g.fill()
  }
  g.strokeStyle = '#1f7a3d'
  g.lineWidth = h * 0.004
  g.beginPath()
  for (let i = 1; i <= 4; i++) {
    g.moveTo((radius * i) / 4, 0)
    g.arc(0, 0, (radius * i) / 4, 0, TURN)
  }
  for (let i = 0; i < 4; i++) {
    const [dx, dy] = [Math.cos((i * TURN) / 8) * radius, Math.sin((i * TURN) / 8) * radius]
    g.moveTo(-dx, -dy)
    g.lineTo(dx, dy)
  }
  g.stroke()
  for (let i = 0; i < 9; i++) {
    const angle = noise(i) * TURN + t * 0.05 * (i % 2 ? 1 : -1)
    const distance = radius * (0.2 + 0.7 * noise(i + 20))
    const since = (((beam - angle) % TURN) + TURN) % TURN
    disc(g, Math.cos(angle) * distance, Math.sin(angle) * distance, h * 0.013, `rgba(140, 255, 170, ${1 - since / TURN})`)
  }
  g.strokeStyle = '#8dffb0'
  g.lineWidth = h * 0.007
  g.beginPath()
  g.moveTo(0, 0)
  g.lineTo(Math.cos(beam) * radius, Math.sin(beam) * radius)
  g.stroke()
  g.restore()
}

function fish(g, x, y, size, direction, swing, color) {
  g.save()
  g.translate(x, y)
  g.scale(direction, 1)
  polygon(g, color, [-size * 0.8, 0], [-size * 1.45, -size * (0.45 + swing)], [-size * 1.3, 0], [-size * 1.45, size * (0.45 - swing)])
  g.beginPath()
  g.ellipse(0, 0, size, size * 0.5, 0, 0, TURN)
  g.fill()
  g.fillStyle = 'rgba(255, 255, 255, 0.55)'
  g.fillRect(-size * 0.1, -size * 0.46, size * 0.22, size * 0.92)
  disc(g, size * 0.6, -size * 0.12, size * 0.1, '#10202a')
  g.restore()
}

/** Fish between weed and bubbles. */
function water(g, w, h, t) {
  g.fillStyle = vertical(g, h, '#1fa3c4', '#0b5f8c', '#053a5e')
  g.fillRect(0, 0, w, h)
  for (let i = 0; i < 5; i++) {
    const x = w * (0.1 + i * 0.2) + Math.sin(t * 0.5 + i) * w * 0.04
    polygon(g, 'rgba(255, 255, 255, 0.07)', [x, 0], [x + w * 0.05, 0], [x + w * 0.16, h], [x - w * 0.05, h])
  }
  g.fillStyle = '#c9b178'
  g.fillRect(0, h * 0.93, w, h * 0.07)
  g.strokeStyle = '#2f8f57'
  g.lineWidth = w * 0.012
  g.lineCap = 'round'
  for (let i = 0; i < 9; i++) {
    const x = w * (0.05 + i * 0.115)
    const tall = h * (0.18 + 0.16 * noise(i + 5))
    const sway = Math.sin(t * 1.4 + i) * w * 0.025
    g.beginPath()
    g.moveTo(x, h * 0.95)
    g.quadraticCurveTo(x - sway, h * 0.95 - tall * 0.5, x + sway, h * 0.95 - tall)
    g.stroke()
  }
  for (let i = 0; i < 16; i++) {
    const up = (noise(i + 40) + t * (0.1 + 0.08 * noise(i + 60))) % 1
    disc(g, w * noise(i + 80) + Math.sin(t * 2 + i) * w * 0.01, h * (0.95 - up), h * (0.006 + 0.01 * noise(i)), 'rgba(255, 255, 255, 0.5)')
  }
  const colors = ['#ff8c1a', '#ffd23f', '#f25f5c', '#b8f2e6', '#ff8c1a', '#f7b2d9']
  colors.forEach((color, i) => {
    const direction = i % 2 ? -1 : 1
    const size = w * (0.035 + 0.035 * noise(i + 11))
    const way = (noise(i) + t * (0.06 + 0.07 * noise(i + 3))) % 1
    const x = -size * 2 + way * (w + size * 4)
    const y = h * (0.14 + i * 0.115) + Math.sin(t * 1.6 + i * 2) * h * 0.025
    fish(g, direction > 0 ? x : w - x, y, size, direction, Math.sin(t * 9 + i) * 0.22, color)
  })
}

/** By camera id: the name in the picture, the size in the scene's own units, and how it is drawn. */
const SCENES = {
  0: { name: 'Back', width: 1280, height: 720, draw: road },
  'usb-1': { name: 'USB 1', width: 960, height: 720, draw: ball },
  'usb-2': { name: 'USB 2', width: 1280, height: 720, draw: radar },
  'usb-3': { name: 'USB 3', width: 1152, height: 720, draw: water },
}

/** @returns {{name: string, width: number, height: number}} the scene of a camera. Its shape is that of the camera */
export const sceneOf = (cameraId) => SCENES[cameraId]

const FONT = 'px "Liberation Sans", "DejaVu Sans", sans-serif'

/**
 * Name, clock and picture number, so that a person sees which camera this is and that it is live. At the top right,
 * because the page writes over the other corners at the left.
 */
function caption(g, { name, width, height }, frame) {
  const now = new Date()
  const clock = `${now.toTimeString().slice(0, 8)}.${Math.floor(now.getMilliseconds() / 100)}`
  const [bar, edge] = [height * 0.09, height * 0.025]
  g.font = `${height * 0.05}${FONT}`
  g.textBaseline = 'middle'
  g.textAlign = 'right'
  const text = `${name}   ${clock}   #${frame}`
  const wide = g.measureText(text).width + 2 * edge
  g.fillStyle = 'rgba(0, 0, 0, 0.62)'
  g.fillRect(width - wide, 0, wide, bar)
  g.fillStyle = '#ffffff'
  g.fillText(text, width - edge, bar / 2)
}

/**
 * Draws what a camera sees now.
 * @param {CanvasRenderingContext2D} g the scene fills the canvas, which must have its shape
 * @param {string} cameraId
 * @param {number} seconds since the camera was opened
 * @param {number} frame number of this picture
 */
export function drawScene(g, cameraId, seconds, frame) {
  const scene = SCENES[cameraId]
  g.setTransform(g.canvas.width / scene.width, 0, 0, g.canvas.height / scene.height, 0, 0)
  scene.draw(g, scene.width, scene.height, seconds)
  caption(g, scene, frame)
}

/** Draws what a camera shows that is not plugged in. */
export function drawDisconnected(g, cameraId) {
  const { name, width, height } = SCENES[cameraId]
  g.setTransform(g.canvas.width / width, 0, 0, g.canvas.height / height, 0, 0)
  g.fillStyle = '#1b1b1b'
  g.fillRect(0, 0, width, height)
  g.textAlign = 'center'
  g.textBaseline = 'middle'
  g.fillStyle = '#ffffff'
  g.font = `bold ${height * 0.1}${FONT}`
  g.fillText(name, width / 2, height * 0.45)
  g.fillStyle = '#b5b5b5'
  g.font = `${height * 0.07}${FONT}`
  g.fillText('Unplugged', width / 2, height * 0.58)
}
