// Turns the blues of the sky into the other colours of the rainbow and back, in half an hour: too slow to see.
// The sums are those of SkyColour.kt. They go by the clock, so phone, TV and web show the same sky.
const ROUND = 30 * 60_000
const EVERY = 2_000
const COLOURS = ['--sky-pale', '--sky-top', '--sky-middle', '--sky-deep']
/** How far the hue has turned at the end of each equal part. It hurries past yellow, too bright for white words. */
const TURNS = [0, 25, 50, 74, 96, 114, 126, 133, 294, 306, 324, 345, 360]

export function turned(now = Date.now()) {
  const part = ((now % ROUND) / ROUND) * (TURNS.length - 1)
  const step = Math.min(Math.floor(part), TURNS.length - 2)
  return TURNS[step] + (TURNS[step + 1] - TURNS[step]) * (part - step)
}

const linear = (value) => (value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4)
const brightness = ([r, g, b]) => 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b) + 0.02

function toHsv([r, g, b]) {
  const most = Math.max(r, g, b)
  const range = most - Math.min(r, g, b)
  if (!range) return [0, 0, most]
  const hue = most === r ? ((g - b) / range + 6) % 6 : most === g ? (b - r) / range + 2 : (r - g) / range + 4
  return [hue * 60, range / most, most]
}

function toRgb([hue, strength, value]) {
  const at = (n) => {
    const k = (n + hue / 60) % 6
    return Math.round((value - value * strength * Math.max(0, Math.min(k, 4 - k, 1))) * 255) / 255
  }
  return [at(5), at(3), at(1)]
}

/** `colour` is "#rrggbb" or "#rrggbbaa". About as bright to the eye as before, so words on it stay readable. */
export function turn(colour, by) {
  const [r, g, b] = [1, 3, 5].map((from) => parseInt(colour.slice(from, from + 2), 16) / 255)
  const hsv = toHsv([r, g, b])
  if (hsv[1] < 0.02 || !by) return colour
  hsv[0] = (hsv[0] + by) % 360
  // Strong colours look harsh in anything but blue.
  hsv[1] *= 1 - 0.32 * Math.min(1, Math.min(by, 360 - by) / 60)
  const bright = brightness(toRgb(hsv))
  const most = brightness([r, g, b]) * 1.35
  if (bright > most) hsv[2] *= (most / bright) ** (1 / 2.2)
  const hex = toRgb(hsv).map((part) => Math.round(part * 255).toString(16).padStart(2, '0'))
  return `#${hex.join('')}${colour.slice(7)}`
}

/** Clouds that a light wind moves and swirls: soft noise, bent by more soft noise. From CLOUDS in GradientView.kt. */
const CLOUDS = `
  precision highp float;
  uniform vec2 size;
  uniform float time;
  uniform vec4 top, middle, pale, deep, end;

  // Whole numbers only, so every graphics chip gets exactly the same. Otherwise edges show between the cells.
  float mixed(float n) { return mod((n * 34.0 + 1.0) * n, 289.0); }
  float chance(vec2 cell) { return mixed(mixed(mod(cell.x, 289.0)) + mod(cell.y, 289.0)) / 289.0; }

  float soft(vec2 p) {
    vec2 cell = floor(p);
    vec2 f = fract(p);
    f = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
    return mix(mix(chance(cell), chance(cell + vec2(1, 0)), f.x),
               mix(chance(cell + vec2(0, 1)), chance(cell + vec2(1, 1)), f.x), f.y);
  }

  float cloud(vec2 p) {
    return soft(p) * 0.62 + soft(p * 2.03 + 7.1) * 0.27 + soft(p * 4.1 + 3.7) * 0.11;
  }

  void main() {
    vec2 p = vec2(gl_FragCoord.x, size.y - gl_FragCoord.y) / size;
    // The wind comes from the left, now a little stronger, now a little weaker.
    vec2 q = vec2(p.x * 1.25, p.y * 2.3) + 40.0;
    q.x -= time * 0.035 + 0.12 * sin(time * 0.11);
    vec2 bend = vec2(cloud(q + vec2(0, time * 0.030)), cloud(q + vec2(5.2, 1.3 - time * 0.024)));
    float c = cloud(q + 1.7 * (bend - 0.5) + vec2(time * 0.012, 0));
    vec3 colour = mix(top.rgb, middle.rgb, min(p.y / 0.7, 1.0));
    colour = mix(colour, deep.rgb, deep.a * (1.0 - smoothstep(0.24, 0.52, c)));
    colour = mix(colour, pale.rgb, pale.a * smoothstep(0.50, 0.80, c));
    gl_FragColor = vec4(mix(colour, end.rgb, smoothstep(0.24, 0.66, p.y)), 1);
  }`
const PICTURES = 30 // a second, at most
const LONG_SIDE = 420 // so soft that nobody can tell it is painted small and then enlarged

const parts = (colour) => [1, 3, 5, 7].map((from) => parseInt(colour.slice(from, from + 2) || 'ff', 16) / 255)

/** Null where the browser can't paint this. Then the still sky of the style sheet shows. */
function startClouds() {
  const canvas = document.createElement('canvas')
  const gl = canvas.getContext('webgl', { alpha: false, antialias: false, depth: false, powerPreference: 'low-power' })
  if (!gl) return null
  const program = gl.createProgram()
  for (const [kind, text] of [[gl.VERTEX_SHADER, 'attribute vec2 at; void main() { gl_Position = vec4(at, 0, 1); }'], [gl.FRAGMENT_SHADER, CLOUDS]]) {
    const shader = gl.createShader(kind)
    gl.shaderSource(shader, text)
    gl.compileShader(shader)
    gl.attachShader(program, shader)
  }
  gl.linkProgram(program)
  if (!gl.getProgramParameter(program, gl.LINK_STATUS)) return null
  gl.useProgram(program)
  gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer())
  gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW)
  gl.enableVertexAttribArray(0)
  gl.bindAttribLocation(program, 0, 'at')
  gl.vertexAttribPointer(gl.getAttribLocation(program, 'at'), 2, gl.FLOAT, false, 0, 0)
  const place = Object.fromEntries(['size', 'time', 'top', 'middle', 'pale', 'deep', 'end'].map((name) => [name, gl.getUniformLocation(program, name)]))
  canvas.className = 'clouds'
  return {
    canvas,
    colour: (name, colour) => gl.uniform4fv(place[name], parts(colour)),
    blow() {
      const scale = LONG_SIDE / Math.max(innerWidth, innerHeight)
      const [width, height] = [Math.round(innerWidth * scale), Math.round(innerHeight * scale)]
      if (canvas.width !== width || canvas.height !== height) {
        canvas.width = width
        canvas.height = height
        gl.viewport(0, 0, width, height)
      }
      gl.uniform2f(place.size, width, height)
      // Starts over after some hours, as large numbers would make it jerk.
      gl.uniform1f(place.time, (performance.now() % 7_200_000) / 1_000)
      gl.drawArrays(gl.TRIANGLES, 0, 3)
    },
  }
}

/** `still` says whether nothing should move. Then the sky keeps the colours and the clouds it has. */
export function colourSky(skies, still) {
  let by = turned()
  let paintedAt = -EVERY
  let blownAt = 0
  let stands = '' // how the still picture looks, to know when it needs painting again
  const edges = document.querySelectorAll('meta[name="theme-color"]')
  const clouds = startClouds()
  const paint = () => {
    if (!still()) by = turned()
    const colours = getComputedStyle(document.documentElement)
    for (const name of COLOURS) {
      const colour = turn(colours.getPropertyValue(name).trim(), by)
      clouds?.colour(name.slice('--sky-'.length), colour)
      for (const sky of skies) sky.style.setProperty(name, colour)
      if (name === '--sky-top') for (const edge of edges) edge.content = colour
    }
    clouds?.colour('end', colours.getPropertyValue('--page').trim().replace(/^#(.)(.)(.)$/, '#$1$1$2$2$3$3'))
  }
  const follow = (now) => {
    requestAnimationFrame(follow)
    const sky = [...skies].find((one) => one.offsetParent)
    if (!sky || document.body.classList.contains('watching')) return
    if (clouds && clouds.canvas.parentElement !== sky) sky.append(clouds.canvas)
    const looks = [innerWidth, innerHeight, getComputedStyle(document.documentElement).getPropertyValue('--page')].join()
    if (still() && looks === stands) return
    if (now - paintedAt >= EVERY || looks !== stands) {
      paintedAt = now
      stands = looks
      paint()
    } else if (now - blownAt < 1_000 / PICTURES - 4) return
    blownAt = now
    clouds?.blow()
  }
  requestAnimationFrame(follow)
}
