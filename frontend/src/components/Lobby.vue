<script setup>
import { computed } from 'vue'
import ShareRoom from './ShareRoom.vue'

const MAX_PLAYERS = 10

const props = defineProps({
  room: { type: Object, required: true },
  meId: { type: String, required: true },
  isHost: { type: Boolean, required: true },
  busy: { type: Boolean, default: false },
})

defineEmits(['start', 'remove', 'leave'])

const players = computed(() => props.room.players.filter((p) => p.active))
const hostName = computed(() => props.room.players.find((p) => p.id === props.room.hostId)?.name ?? '')
const canStart = computed(() => players.value.length >= 2)
</script>

<template>
  <div class="card setup lobby">
    <h2 class="subtitle">Váró<span class="accent">terem</span></h2>
    <p>Küldd el a szobakódot vagy a meghívó linket a többieknek!</p>

    <div class="room-code" aria-label="Szobakód">{{ room.code }}</div>
    <ShareRoom :code="room.code" />

    <h3 class="lobby-sub">Játékosok ({{ players.length }}/{{ MAX_PLAYERS }})</h3>
    <ul class="lobby-players">
      <li v-for="(p, i) in players" :key="p.id" class="lobby-player" :class="{ me: p.id === meId }">
        <span class="player-num">{{ i + 1 }}.</span>
        <span class="lobby-name">{{ p.name }}</span>
        <span v-if="p.id === room.hostId" class="tag">házigazda</span>
        <span v-if="p.id === meId" class="tag me">te</span>
        <button
          v-if="isHost && p.id !== meId"
          class="icon-btn"
          title="Eltávolítás"
          :disabled="busy"
          @click="$emit('remove', p)"
        >
          ✕
        </button>
      </li>
    </ul>

    <template v-if="isHost">
      <button class="btn-primary start-btn" :disabled="!canStart || busy" @click="$emit('start')">
        Játék indítása
      </button>
      <p class="lobby-hint">
        {{
          canStart
            ? 'Később érkezők is beszállhatnak, ők a sor végére kerülnek.'
            : 'Legalább 2 játékos kell az indításhoz.'
        }}
      </p>
    </template>
    <p v-else class="lobby-wait">
      Várakozás, hogy {{ hostName }} elindítsa a játékot<span class="dots" aria-hidden="true"></span>
    </p>

    <button class="btn-link" @click="$emit('leave')">Kilépés a szobából</button>
  </div>
</template>
