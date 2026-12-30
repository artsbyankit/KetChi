// Runs before the page is drawn, so that the chosen look is there from the first moment.
// Other pages may live at the same address and share its storage, so every name here begins with KetChi's.
const look = {
  get: (name) => {
    try {
      return localStorage.getItem(`ketchi.${name}`) ?? ''
    } catch {
      return '' // a browser that keeps nothing follows the system
    }
  },
  keep(name, value) {
    try {
      localStorage.setItem(`ketchi.${name}`, value)
    } catch {
      // It still counts until the page is closed.
    }
  },
  set(name, value) {
    this.keep(name, value)
    this.dress(name, value)
  },
  /** `look` is light, dark or empty for the system's; `motion` is less or empty. */
  dress: (name, value) => (document.documentElement.dataset[name] = value),
}
for (const name of ['look', 'motion']) look.dress(name, look.get(name))
globalThis.ketchiLook = look
