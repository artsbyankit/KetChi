// The light blue heart is young: Windows 10 and older phones and Macs show an empty box for it. There it's the dark one.
const YOUNG = '🩵'
function isKnown() {
  const ink = Object.assign(document.createElement('canvas'), { width: 24, height: 24 }).getContext('2d', { willReadFrequently: true })
  ink.font = '18px sans-serif'
  ink.textBaseline = 'top'
  ink.fillText(YOUNG, 0, 2)
  const { data } = ink.getImageData(0, 0, 24, 24)
  // An emoji has colours, a box is black.
  for (let at = 0; at < data.length; at += 4) if (data[at + 3] > 200 && data[at + 2] - data[at] > 40) return true
  return false
}
const known = isKnown()
export const hearts = (words) => (known ? words : String(words).replaceAll(YOUNG, '💙'))

if (!known) {
  const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT)
  while (walker.nextNode()) if (walker.currentNode.data.includes(YOUNG)) walker.currentNode.data = hearts(walker.currentNode.data)
}
