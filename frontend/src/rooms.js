// Multi-device games: the room lives on the server; every device polls it and sends its moves.

const BASE = '/api/rooms'
const SESSION_KEY = 'guessthebest.room' // { code, playerId, token } of the room this device is in
const NAME_KEY = 'guessthebest.name' // last name used, to prefill the join form

export class RoomError extends Error {
  constructor(message, status) {
    super(message)
    this.status = status
  }
}

async function request(url, options = {}) {
  let res
  try {
    res = await fetch(url, { cache: 'no-store', ...options })
  } catch {
    throw new RoomError('Nincs kapcsolat a szerverrel.', 0)
  }
  if (res.status === 204) return null
  const body = await res.json().catch(() => null)
  if (!res.ok) throw new RoomError(body?.error || `Hálózati hiba (${res.status}).`, res.status)
  return body
}

const post = (url, body) =>
  request(url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  })

const roomUrl = (code) => `${BASE}/${encodeURIComponent(code)}`

/** Opens a room; the creator becomes its host. Resolves to { playerId, token, room }. */
export const createRoom = (name) => post(BASE, { name })

/** Joins a room (also mid-game). Resolves to { playerId, token, room }. */
export const joinRoom = (code, name) => post(`${roomUrl(code)}/join`, { name })

/** The room, or null if it hasn't changed since `version`. */
export const fetchRoom = (code, version) =>
  request(version == null ? roomUrl(code) : `${roomUrl(code)}?since=${version}`)

/** A move or host command (see RoomService.act on the server); resolves to the updated room. */
export const roomAction = (code, token, type, extra = {}) =>
  post(`${roomUrl(code)}/actions`, { token, type, ...extra })

function readStorage(key) {
  try {
    return localStorage.getItem(key)
  } catch {
    return null // storage blocked, e.g. some private modes
  }
}
function writeStorage(key, value) {
  try {
    if (value == null) localStorage.removeItem(key)
    else localStorage.setItem(key, value)
  } catch {
    // Without storage a reload just means joining again.
  }
}

export function loadSession() {
  try {
    const s = JSON.parse(readStorage(SESSION_KEY))
    return s?.code && s?.token && s?.playerId ? s : null
  } catch {
    return null
  }
}
export const saveSession = (s) => writeStorage(SESSION_KEY, JSON.stringify(s))
export const clearSession = () => writeStorage(SESSION_KEY, null)

export const loadName = () => readStorage(NAME_KEY) ?? ''
export const saveName = (name) => writeStorage(NAME_KEY, name)

/** Room code from a shared link (?szoba=ABCD). */
export function codeFromUrl() {
  const code = new URLSearchParams(location.search).get('szoba')
  return code ? code.trim().toUpperCase() : null
}

/** Keeps ?szoba= in the address bar, so a reload returns to the room. */
export function setUrlCode(code) {
  const url = new URL(location.href)
  if (code) url.searchParams.set('szoba', code)
  else url.searchParams.delete('szoba')
  history.replaceState(null, '', url)
}

export function roomLink(code) {
  const url = new URL(location.origin + location.pathname)
  url.searchParams.set('szoba', code)
  return url.toString()
}
