// Shows KetChi for the web on this computer only: `node serve.js`, then open http://localhost:4180.
// With TEST_RELAY set, /relay/… also leads to a test phone on this computer, for test/partner.html.
const http = require('node:http')
const fs = require('node:fs')
const path = require('node:path')

const PORT = process.env.PORT || 4180
const TYPES = {
  '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml',
  '.wasm': 'application/wasm', '.png': 'image/png', '.webmanifest': 'application/manifest+json',
}
// Nothing from anywhere else runs or loads. Iroh's helpers and the call's STUN server are the only connections.
const POLICY = [
  "default-src 'self'", "script-src 'self' 'wasm-unsafe-eval'", "style-src 'self' 'unsafe-inline'",
  "img-src 'self' data: blob:", "media-src 'self' blob: data:", 'connect-src \'self\' https: wss:',
  "object-src 'none'", "base-uri 'none'", "form-action 'none'", "frame-ancestors 'none'",
].join('; ')

const roots = { '/test/': path.join(__dirname, 'test'), '/': path.join(__dirname, 'public') }

http.createServer((request, response) => {
  const { pathname } = new URL(request.url, 'http://localhost')
  if (process.env.TEST_RELAY && pathname.startsWith('/relay/')) {
    const to = new URL(process.env.TEST_RELAY + request.url.slice('/relay'.length))
    const onward = http.request(to, { method: request.method, headers: request.headers }, (answer) => {
      response.writeHead(answer.statusCode, answer.headers)
      answer.pipe(response)
    })
    onward.on('error', () => response.writeHead(502).end())
    return request.pipe(onward)
  }
  if (pathname === '/version.json') {
    // The one version of phone, TV and web. build.sh writes the same as a file.
    const name = fs.readFileSync(path.join(__dirname, '../version.properties'), 'utf8').match(/^name=(.+)$/m)[1].trim()
    return response.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-cache' }).end(JSON.stringify({ name }))
  }
  const [prefix, root] = Object.entries(roots).find(([start]) => pathname.startsWith(start))
  const file = path.normalize(path.join(root, decodeURIComponent(pathname.slice(prefix.length)) || 'index.html'))
  if (!file.startsWith(root + path.sep)) return response.writeHead(404).end()
  fs.stat(file, (error, found) => {
    if (error || !found.isFile()) return response.writeHead(404).end('Not found')
    response.writeHead(200, {
      'Content-Type': TYPES[path.extname(file)] || 'application/octet-stream', 'Content-Length': found.size,
      'Cache-Control': 'no-cache', 'Content-Security-Policy': POLICY, 'Referrer-Policy': 'no-referrer',
      'X-Content-Type-Options': 'nosniff',
    })
    fs.createReadStream(file).pipe(response)
  })
}).listen(PORT, '127.0.0.1', () => console.log(`KetChi for the web: http://localhost:${PORT}`))
