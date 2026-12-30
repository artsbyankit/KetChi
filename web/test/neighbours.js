// KetChi shares its address with other pages. Run this inside a freshly opened page: it puts a neighbour's data there, loads KetChi in
// a frame, uses it, and returns what has changed. "touched" has to be empty, and every new name has to begin with ketchi.
const nap = (ms) => new Promise((resolve) => setTimeout(resolve, ms))
const theirs = { look: 'neon', motion: 'fast', words: 'xx', picture: 'Mona Lisa', portfolio: '1' }
for (const [name, value] of Object.entries(theirs)) localStorage.setItem(name, value)
await (await caches.open('portfolio-v1')).put('/portfolio', new Response('hello'))
await new Promise((resolve) => (indexedDB.open('portfolio', 1).onsuccess = ({ target }) => (target.result.close(), resolve())))
const all = async () => ({ settings: { ...localStorage }, caches: await caches.keys(), shelves: (await indexedDB.databases()).map(({ name }) => name).sort() })
const before = await all()
const frame = document.createElement('iframe')
frame.src = document.baseURI
document.body.append(frame)
await nap(4_000)
const page = frame.contentDocument
for (const [id, value] of [['look', 'dark']]) Object.assign(page.getElementById(id), { value }).dispatchEvent(new Event('change'))
page.getElementById('motion').click()
await nap(300)
const after = await all()
return JSON.stringify({
  dressed: page.documentElement.dataset.look,
  touched: [
    ...Object.keys(before.settings).filter((name) => after.settings[name] !== before.settings[name]),
    ...before.caches.filter((name) => !after.caches.includes(name)), ...before.shelves.filter((name) => !after.shelves.includes(name)),
  ],
  settings: Object.keys(after.settings).filter((name) => !(name in before.settings)),
  caches: after.caches.filter((name) => !before.caches.includes(name)),
  shelves: after.shelves,
}, null, 1)
