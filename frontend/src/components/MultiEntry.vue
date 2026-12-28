<script setup>
import { ref, computed, watch } from 'vue'
import { loadName } from '../rooms.js'

const props = defineProps({
  initialCode: { type: String, default: null }, // from a shared link
  busy: { type: Boolean, default: false },
  error: { type: String, default: null },
  notice: { type: String, default: null }, // e.g. why this device is no longer in a room
})

const emit = defineEmits(['host', 'join', 'back', 'clear-error'])

const step = ref(props.initialCode ? 'join' : 'choose') // 'choose' | 'host' | 'join'
const name = ref(loadName())
const code = ref(props.initialCode ?? '')

const canSubmit = computed(
  () => !props.busy && name.value.trim().length > 0 && (step.value === 'host' || code.value.length === 4),
)

watch(step, () => emit('clear-error'))

function onCodeInput() {
  code.value = code.value.toUpperCase().replace(/[^A-Z]/g, '').slice(0, 4)
}

function submit() {
  if (!canSubmit.value) return
  if (step.value === 'host') emit('host', name.value)
  else emit('join', { code: code.value, name: name.value })
}
</script>

<template>
  <div class="card setup entry">
    <template v-if="step === 'choose'">
      <h2 class="subtitle">Több <span class="accent">eszköz</span></h2>
      <p>
        Mindenki a saját telefonján vagy gépén játszik. Egyikőtök szobát nyit, a többiek a kóddal
        vagy a meghívó linkkel csatlakoznak.
      </p>
      <p v-if="notice" class="notice">{{ notice }}</p>

      <div class="choice-list">
        <button class="choice" @click="step = 'host'">
          <span class="choice-icon" aria-hidden="true">🏠</span>
          <span class="choice-text">
            <strong>Játék létrehozása</strong>
            <small>Te leszel a házigazda: te indítod a játékot.</small>
          </span>
        </button>
        <button class="choice" @click="step = 'join'">
          <span class="choice-icon" aria-hidden="true">🔑</span>
          <span class="choice-text">
            <strong>Csatlakozás</strong>
            <small>Ha már van szobakódod vagy meghívó linked.</small>
          </span>
        </button>
      </div>

      <button class="btn-link" @click="emit('back')">← Vissza</button>
    </template>

    <form v-else class="entry-form" @submit.prevent="submit">
      <h2 v-if="step === 'host'" class="subtitle">Új <span class="accent">szoba</span></h2>
      <h2 v-else class="subtitle">Csatla<span class="accent">kozás</span></h2>
      <p v-if="notice" class="notice">{{ notice }}</p>

      <label v-if="step === 'join'" class="field">
        <span class="field-label">Szobakód</span>
        <input
          v-model="code"
          class="player-input code-input"
          maxlength="4"
          autocomplete="off"
          autocapitalize="characters"
          spellcheck="false"
          placeholder="pl. KTRB"
          @input="onCodeInput"
        />
      </label>

      <label class="field">
        <span class="field-label">A neved</span>
        <input
          v-model="name"
          class="player-input"
          maxlength="20"
          autocomplete="given-name"
          placeholder="pl. Anna"
        />
      </label>
      <p class="field-hint">
        Ezen a néven látnak majd a többiek.
        <template v-if="step === 'join'">
          Ha korábban kiléptél ebből a játékból, ugyanezzel a névvel ott folytathatod, ahol abbahagytad.
        </template>
      </p>

      <p v-if="error" class="error">{{ error }}</p>

      <button type="submit" class="btn-primary start-btn" :disabled="!canSubmit">
        {{ step === 'host' ? 'Szoba létrehozása' : 'Csatlakozás' }}
      </button>
      <button type="button" class="btn-link" @click="step = 'choose'">← Vissza</button>
    </form>
  </div>
</template>
