// Iroh writes its helpers' names with a dot at the end, as in "iroh.link.". That is correct, but Safari
// can't connect to them, so the dot goes just before the browser sees the address.
const tidy = (address) => {
  const url = new URL(address, location.href)
  if (!url.hostname.endsWith('.')) return address
  url.hostname = url.hostname.slice(0, -1)
  return url.href
}

const { fetch: ask, WebSocket: Socket } = globalThis
globalThis.WebSocket = class extends Socket {
  constructor(address, protocols) {
    super(tidy(address), protocols)
  }
}
globalThis.fetch = (what, how) => {
  if (!(what instanceof Request)) return ask(tidy(what), how)
  const address = tidy(what.url)
  return ask(address === what.url ? what : new Request(address, what), how)
}
