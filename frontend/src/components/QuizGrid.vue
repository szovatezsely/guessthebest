<script setup>
import { computed } from 'vue'
import { pointsFor } from '../game.js'
import { iconFor } from '../categories.js'
import CategoryLegend from './CategoryLegend.vue'

const props = defineProps({
  board: { type: Array, required: true },
  players: { type: Array, required: true },
  disabled: { type: Boolean, default: false },
  highlight: { type: Number, default: null }, // the card being chosen right now
  showBar: { type: Boolean, default: false }, // status bar on every screen size, not only on small ones
})

const emit = defineEmits(['pick'])

const diffClass = (d) =>
  ({ könnyű: 'easy', közepes: 'medium', nehéz: 'hard' })[d] || 'medium'

// The legend lists the topics on the board right now.
const categories = computed(() =>
  [...new Set(props.board.map((c) => c.category))].sort((a, b) => a.localeCompare(b, 'hu')),
)

function pick(i) {
  if (props.disabled || props.board[i].status === 'done') return
  emit('pick', i)
}
</script>

<template>
  <div class="quiz-board">
    <div class="board-bar" :class="{ 'small-only': !showBar }">
      <div class="board-status"><slot name="status" /></div>
      <CategoryLegend :categories="categories" />
    </div>
    <div class="quiz-grid">
      <button
        v-for="(cell, i) in board"
        :key="i"
        class="cell"
        :class="[
          diffClass(cell.difficulty),
          { done: cell.status === 'done', locked: disabled, picked: i === highlight },
        ]"
        :disabled="cell.status === 'done' || disabled"
        :title="cell.status === 'done' ? undefined : `${cell.category} – ${cell.difficulty}`"
        @click="pick(i)"
      >
        <template v-if="cell.status === 'done'">
          <span class="cell-check">✓</span>
          <span class="cell-done-by">{{ players[cell.doneBy]?.name }}</span>
        </template>
        <template v-else>
          <span class="cell-points">{{ pointsFor(cell.difficulty) }} pont</span>
          <span class="cell-icon" aria-hidden="true">{{ iconFor(cell.category) }}</span>
          <span class="cell-cat">{{ cell.category }}</span>
          <span class="cell-diff">{{ cell.difficulty }}</span>
        </template>
      </button>
    </div>
  </div>
</template>
