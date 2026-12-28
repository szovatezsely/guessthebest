<script setup>
import { ref, computed, onMounted, onBeforeUnmount } from 'vue'
import {
  createRoom,
  joinRoom,
  fetchRoom,
  roomAction,
  loadSession,
  saveSession,
  clearSession,
  saveName,
  setUrlCode,
} from '../rooms.js'
import MultiEntry from './MultiEntry.vue'
import Lobby from './Lobby.vue'
import ShareRoom from './ShareRoom.vue'
import RankingBar from './RankingBar.vue'
import Leaderboard from './Leaderboard.vue'
import QuizGrid from './QuizGrid.vue'
import ConfirmModal from './ConfirmModal.vue'
import QuestionModal from './QuestionModal.vue'
import ResultScreen from './ResultScreen.vue'

const props = defineProps({
  initialCode: { type: String, default: null }, // room code from a shared link
  resume: { type: Boolean, default: false }, // return to the room saved on this device
})

const emit = defineEmits(['exit'])

// How often each device asks for the room's latest state, by game status (ms).
const POLL_MS = { lobby: 2000, playing: 1000, finished: 3000 }
const OFFLINE_POLL_MS = 3000

// Reopening the site (no invite link) resumes the saved room; if that room is gone or this device
// is no longer in it, go back to the start screen without a message.
const quietResume = props.resume && !props.initialCode
let resuming = false

const session = ref(null) // { code, playerId, token }
const entryCode = ref(props.initialCode) // code to prefill on the join form
const room = ref(null)
const busy = ref(false)
const error = ref(null)
const notice = ref(null)
const offline = ref(false)

const meIndex = computed(() => room.value?.players.findIndex((p) => p.id === session.value?.playerId) ?? -1)
const me = computed(() => room.value?.players[meIndex.value] ?? null)
const isHost = computed(() => !!me.value && room.value.hostId === me.value.id)
const activeCount = computed(() => room.value?.players.filter((p) => p.active).length ?? 0)
const current = computed(() => room.value?.players[room.value.currentIndex] ?? null)
const currentName = computed(() => current.value?.name ?? '')
const isMyTurn = computed(
  () => room.value?.status === 'playing' && !!me.value && current.value?.id === me.value.id,
)
const turn = computed(() => room.value?.turn ?? null)
const turnCell = computed(() => (turn.value ? room.value.board[turn.value.cellIndex] : null))
const turnResult = computed(() =>
  turn.value?.stage === 'result'
    ? {
        correct: turn.value.correct,
        correctIndex: turn.value.correctIndex,
        selectedIndex: turn.value.selectedIndex,
      }
    : null,
)
const hostName = computed(() => room.value?.players.find((p) => p.id === room.value.hostId)?.name ?? '')
const waitingText = computed(() => {
  switch (turn.value?.stage) {
    case 'confirm':
      return `${currentName.value} dönt a mezőről…`
    case 'question':
      return `${currentName.value} gondolkodik…`
    default:
      return `Várjuk, hogy ${currentName.value} továbblépjen…`
  }
})

// ---- syncing with the server ----

let timer = null
let polling = false

async function poll() {
  clearTimeout(timer)
  timer = null
  const code = session.value?.code
  if (!code || polling || document.hidden) return
  polling = true
  try {
    const latest = await fetchRoom(code, room.value?.version)
    if (session.value?.code !== code) return
    offline.value = false
    if (latest) applyRoom(latest)
  } catch (e) {
    if (session.value?.code !== code) return
    if (e.status === 404) dropSession('A szoba megszűnt vagy lejárt.')
    else offline.value = true
  } finally {
    polling = false
    schedule()
  }
}

function schedule() {
  clearTimeout(timer)
  if (!session.value || document.hidden) return
  const delay = offline.value ? OFFLINE_POLL_MS : POLL_MS[room.value?.status] ?? 2000
  timer = setTimeout(poll, delay)
}

/** Takes a newer room state; an older one (a slow poll overtaken by a move) is ignored. */
function applyRoom(latest) {
  if (room.value && latest.version <= room.value.version) return
  room.value = latest
  const mine = latest.players.find((p) => p.id === session.value?.playerId)
  if (!mine || !mine.active) dropSession('Kikerültél a szobából.')
  else resuming = false
}

function onVisibility() {
  if (document.hidden) clearTimeout(timer)
  else poll()
}

// ---- joining and leaving ----

function enter(response) {
  session.value = { code: response.room.code, playerId: response.playerId, token: response.token }
  saveSession(session.value)
  setUrlCode(response.room.code)
  const mine = response.room.players.find((p) => p.id === response.playerId)
  if (mine) saveName(mine.name)
  room.value = null
  notice.value = null
  applyRoom(response.room)
  schedule()
}

function dropSession(message) {
  clearTimeout(timer)
  entryCode.value = null // not back into the same room's join form
  session.value = null
  room.value = null
  offline.value = false
  clearSession()
  setUrlCode(null)
  if (resuming && quietResume) {
    resuming = false
    exit()
    return
  }
  notice.value = message
}

async function withBusy(task) {
  if (busy.value) return
  busy.value = true
  error.value = null
  try {
    await task()
  } catch (e) {
    error.value = e.message
  } finally {
    busy.value = false
  }
}

const host = (name) => withBusy(async () => enter(await createRoom(name)))
const join = ({ code, name }) => withBusy(async () => enter(await joinRoom(code, name)))

async function leave() {
  if (!window.confirm('Biztosan kilépsz a szobából?')) return
  const { code, token } = session.value
  dropSession(null)
  error.value = null
  try {
    await roomAction(code, token, 'leave')
  } catch {
    // The room may be gone already; this device has left either way.
  }
}

function exit() {
  setUrlCode(null)
  emit('exit')
}

// ---- moves ----

async function act(type, extra = {}) {
  if (!session.value || busy.value) return
  busy.value = true
  error.value = null
  try {
    applyRoom(await roomAction(session.value.code, session.value.token, type, extra))
  } catch (e) {
    if (e.status === 404) {
      dropSession('A szoba megszűnt vagy lejárt.')
    } else {
      error.value = e.message
      poll() // the room probably moved on; show its latest state
    }
  } finally {
    busy.value = false
  }
}

function skipTurn() {
  if (window.confirm(`Kihagyod ${currentName.value} körét?`)) act('skip')
}

function removePlayer(player) {
  if (window.confirm(`Biztosan eltávolítod ezt a játékost: ${player.name}?`)) {
    act('remove', { playerId: player.id })
  }
}

// ---- lifecycle ----

onMounted(() => {
  document.addEventListener('visibilitychange', onVisibility)
  const saved = loadSession()
  if (props.resume && saved && (!props.initialCode || saved.code === props.initialCode)) {
    resuming = true
    session.value = saved
    setUrlCode(saved.code)
    poll()
  }
})

onBeforeUnmount(() => {
  clearTimeout(timer)
  document.removeEventListener('visibilitychange', onVisibility)
})
</script>

<template>
  <div class="app-shell" :class="{ wide: room?.status === 'playing' }">
    <div v-if="session && room && room.status !== 'lobby'" class="room-bar">
      <span class="room-bar-code">Szoba: <strong>{{ room.code }}</strong></span>
      <ShareRoom :code="room.code" />
      <button class="btn-ghost small room-bar-exit" @click="leave">Kilépés</button>
    </div>
    <MultiEntry
      v-if="!session"
      :initial-code="entryCode"
      :busy="busy"
      :error="error"
      :notice="notice"
      @host="host"
      @join="join"
      @back="exit"
      @clear-error="error = null"
    />

    <div v-else-if="!room" class="card setup">
      <p>Csatlakozás a szobához<span class="dots" aria-hidden="true"></span></p>
      <button class="btn-link" @click="dropSession(null)">Mégse</button>
    </div>

    <Lobby
      v-else-if="room.status === 'lobby'"
      :room="room"
      :me-id="me.id"
      :is-host="isHost"
      :busy="busy"
      @start="act('start')"
      @remove="removePlayer"
      @leave="leave"
    />

    <template v-else-if="room.status === 'playing'">
      <RankingBar :players="room.players" />
      <div class="game-layout">
        <QuizGrid
          :board="room.board"
          :players="room.players"
          :disabled="!isMyTurn || !!turn || busy"
          :highlight="turn?.cellIndex ?? null"
          show-bar
          @pick="(i) => act('pick', { cellIndex: i })"
        >
          <template #status>
            <span v-if="isMyTurn" class="turn-chip mine">
              Te jössz!<template v-if="!turn"> Válassz egy mezőt.</template>
            </span>
            <span v-else class="turn-chip">{{ currentName }} következik</span>
          </template>
        </QuizGrid>
        <Leaderboard
          :players="room.players"
          :current-index="room.currentIndex"
          :remaining="room.remaining"
          :me-index="meIndex"
        />
      </div>

      <div v-if="isHost && !isMyTurn" class="room-footer">
        <span class="room-footer-label">Házigazdaként:</span>
        <button class="btn-ghost small" :disabled="busy" @click="skipTurn">Kör kihagyása</button>
        <button class="btn-ghost small" :disabled="busy" @click="removePlayer(current)">
          {{ currentName }} eltávolítása
        </button>
      </div>

      <ConfirmModal
        v-if="turn?.stage === 'confirm' && turnCell"
        :cell="turnCell"
        :player-name="currentName"
        :readonly="!isMyTurn"
        @accept="act('confirm')"
        @cancel="act('cancel')"
      >
        <template #waiting>
          <span>{{ waitingText }}</span>
          <button v-if="isHost" class="btn-ghost small" :disabled="busy" @click="skipTurn">
            Kör kihagyása
          </button>
        </template>
      </ConfirmModal>

      <QuestionModal
        v-if="(turn?.stage === 'question' || turn?.stage === 'result') && turn.question"
        :question="turn.question"
        :player-name="currentName"
        :answered="turn.stage === 'result'"
        :result="turnResult"
        :readonly="!isMyTurn"
        @choose="(i) => act('answer', { answerIndex: i })"
        @next="act('next')"
      >
        <template #waiting>
          <span>{{ waitingText }}</span>
          <template v-if="isHost">
            <button v-if="turn.stage === 'result'" class="btn-ghost small" :disabled="busy" @click="act('next')">
              Tovább
            </button>
            <button v-else class="btn-ghost small" :disabled="busy" @click="skipTurn">Kör kihagyása</button>
          </template>
        </template>
      </QuestionModal>
    </template>

    <ResultScreen
      v-else
      :players="room.players"
      :note="room.endedEarly ? 'A játék véget ért, mert nem maradt elég játékos.' : null"
    >
      <template #actions>
        <div v-if="isHost" class="result-host">
          <button class="btn-primary" :disabled="busy || activeCount < 2" @click="act('replay')">
            Új játék ugyanebben a szobában
          </button>
          <p v-if="activeCount < 2" class="lobby-wait">
            Új játékhoz legalább 2 játékos kell: hívj meg valakit a linkkel!
          </p>
        </div>
        <p v-else class="lobby-wait">Új játékot {{ hostName }} (a házigazda) indíthat.</p>
      </template>
    </ResultScreen>

    <p v-if="session && error" class="error">{{ error }}</p>
    <p v-if="offline" class="offline">Nincs kapcsolat a szerverrel, újrapróbálom…</p>
  </div>
</template>
