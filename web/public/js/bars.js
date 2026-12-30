// Black bars that are part of the film itself. The rules are those of BlackBars.kt on the phone.
import { endPlayer, pictureAt, startPlayer } from './previews.js'

const PLACES = [0.15, 0.27, 0.39, 0.5, 0.61, 0.73]
const WIDTH = 320
const HEIGHT = 180
const BLACK = 26
const LEAST = 0.02
const MOST = 0.6

/** Null when nearly all of it is dark, as that says nothing. */
function barsIn(picture) {
  const { data } = picture.getContext('2d').getImageData(0, 0, WIDTH, HEIGHT)
  const isBlack = (y) => {
    let bright = 0
    for (let at = y * WIDTH * 4; at < (y + 1) * WIDTH * 4; at += 4) if (data[at] + data[at + 1] + data[at + 2] > 3 * BLACK) bright++
    return bright <= WIDTH / 40 // a few bright dots can be noise from the compression
  }
  let top = 0
  while (top < HEIGHT && isBlack(top)) top++
  let bottom = 0
  while (bottom < HEIGHT && isBlack(HEIGHT - 1 - bottom)) bottom++
  return top + bottom > HEIGHT * MOST ? null : { top: top / HEIGHT, bottom: bottom / HEIGHT }
}

/** How much of the picture's height is black at the top and at the bottom, or null when there are no bars. */
export async function blackBars(address, duration) {
  const player = startPlayer(address)
  const seen = []
  try {
    for (const place of PLACES) {
      const bars = barsIn(await pictureAt(player, duration * place, WIDTH, HEIGHT))
      if (bars) seen.push(bars)
    }
  } catch {
    // This browser can't look into it, or the movie was closed.
  }
  endPlayer(player)
  if (seen.length < 2) return null
  // A dark scene looks like a larger bar, so the smallest one that is seen counts.
  const [top, bottom] = ['top', 'bottom'].map((side) => Math.min(...seen.map((bars) => bars[side])))
  return top >= LEAST && bottom >= LEAST && top + bottom <= MOST ? { top, bottom } : null
}
