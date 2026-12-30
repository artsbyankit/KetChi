// The movie date: how it is said, for both time zones, and as a file for a calendar.
const MINUTE = 60_000
const HOUR = 60 * MINUTE
const OVER_AFTER = 5 * HOUR
const ours = Intl.DateTimeFormat().resolvedOptions().timeZone

const say = (date, zone, parts) => new Date(date).toLocaleString([], { timeZone: zone, ...parts })
const DAY = { weekday: 'short', day: 'numeric', month: 'short' }
const TIME = { hour: 'numeric', minute: '2-digit' }

/** One from this morning or before is over. */
export const stillComing = (date) => (date && date > Date.now() - OVER_AFTER ? date : null)

/** "Sat 2 Jan, 9:00 pm", and what the clock will say for the partner if that's different. */
export function describe(date, theirs) {
  const here = `${say(date, ours, DAY)}, ${say(date, ours, TIME)}`
  try {
    const [day, time] = [say(date, theirs, { weekday: 'short' }), say(date, theirs, TIME)]
    const sameDay = day === say(date, ours, { weekday: 'short' })
    if (!theirs || (sameDay && time === say(date, ours, TIME))) return here
    return `${here} · ${sameDay ? '' : `${day} `}${time} for your bunny`
  } catch {
    return here // a time zone this browser doesn't know
  }
}

/** "In 3 days", or "It's time!" from the minute it starts. */
export function countdown(date) {
  const left = date - Date.now()
  if (left < MINUTE) return 'It’s time!'
  const [size, name] = left < HOUR ? [MINUTE, 'minute'] : left < 48 * HOUR ? [HOUR, 'hour'] : [24 * HOUR, 'day']
  const words = new Intl.RelativeTimeFormat('en').format(Math.round(left / size), name)
  return words[0].toUpperCase() + words.slice(1)
}

export const isSoon = (date) => date - Date.now() > MINUTE && date - Date.now() < HOUR

/** Nine in the evening, on the days people usually pick. */
export function suggestions() {
  const evening = (days) => {
    const date = new Date()
    date.setDate(date.getDate() + days)
    return date.setHours(21, 0, 0, 0)
  }
  const found = []
  if (evening(0) > Date.now()) found.push(['Tonight', evening(0)])
  found.push(['Tomorrow', evening(1)])
  let days = 2
  while (new Date(evening(days)).getDay() !== 6) days++
  found.push(['Saturday', evening(days)])
  return found
}

/** For a date field, which wants the time here and without a zone. */
export function forField(date) {
  const here = new Date(date)
  return new Date(date - here.getTimezoneOffset() * MINUTE).toISOString().slice(0, 16)
}

/** The calendar does the reminding, as KetChi can't while it's closed. */
export function calendarFile(date) {
  const stamp = (time) => `${new Date(time).toISOString().replace(/[-:]/g, '').slice(0, 15)}Z`
  return new File([[
    'BEGIN:VCALENDAR', 'VERSION:2.0', 'PRODID:-//KetChi//Web//EN', 'BEGIN:VEVENT', `UID:ketchi-${date}`,
    `DTSTAMP:${stamp(Date.now())}`, `DTSTART:${stamp(date)}`, `DTEND:${stamp(date + 2 * HOUR)}`, 'SUMMARY:KetChi movie date',
    'BEGIN:VALARM', 'ACTION:DISPLAY', 'DESCRIPTION:KetChi movie date', 'TRIGGER:-PT15M', 'END:VALARM', 'END:VEVENT', 'END:VCALENDAR', '',
  ].join('\r\n')], 'KetChi movie date.ics', { type: 'text/calendar' })
}
