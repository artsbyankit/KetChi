// What KetChi keeps, in this browser only. Everything is one small shelf of names and values.
const opened = new Promise((resolve, reject) => {
  const ask = indexedDB.open('ketchi', 1)
  ask.onupgradeneeded = () => ask.result.createObjectStore('kept')
  ask.onsuccess = () => resolve(ask.result)
  ask.onerror = () => reject(ask.error)
})

const act = async (mode, work) => {
  const shelf = (await opened).transaction('kept', mode).objectStore('kept')
  return new Promise((resolve, reject) => {
    const ask = work(shelf)
    ask.onsuccess = () => resolve(ask.result)
    ask.onerror = () => reject(ask.error)
  })
}

export const get = (name) => act('readonly', (shelf) => shelf.get(name))
export const set = (name, value) => act('readwrite', (shelf) => shelf.put(value, name))
export const remove = (name) => act('readwrite', (shelf) => shelf.delete(name))
export const names = () => act('readonly', (shelf) => shelf.getAllKeys())
