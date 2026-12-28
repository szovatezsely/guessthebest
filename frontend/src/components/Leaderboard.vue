<script setup>
import { computed } from 'vue'
import { standings } from '../game.js'

const props = defineProps({
  players: { type: Array, required: true },
  currentIndex: { type: Number, required: true },
  remaining: { type: Number, required: true },
  meIndex: { type: Number, default: -1 }, // this device's player in a multi-device game
})

const ranked = computed(() => standings(props.players))
const currentName = computed(() => props.players[props.currentIndex]?.name ?? '')
</script>

<template>
  <aside class="leaderboard">
    <div class="turn-box">
      <span class="turn-label">Soron következik</span>
      <span class="turn-name">{{ currentName }}<template v-if="currentIndex === meIndex"> (te)</template></span>
    </div>

    <h3 class="lb-title">Eredménytábla</h3>
    <ul class="lb-list">
      <li
        v-for="p in ranked"
        :key="p.index"
        class="lb-row"
        :class="{ active: p.index === currentIndex, inactive: p.active === false }"
      >
        <span class="lb-pos">{{ p.position }}.</span>
        <span class="lb-name">
          {{ p.name }}
          <span v-if="p.index === meIndex" class="lb-tag">(te)</span>
          <span v-if="p.active === false" class="lb-tag">(kilépett)</span>
        </span>
        <span class="lb-score">{{ p.score }} pont</span>
      </li>
    </ul>

    <div class="lb-remaining">Hátralévő mezők: <strong>{{ remaining }}</strong></div>
  </aside>
</template>
