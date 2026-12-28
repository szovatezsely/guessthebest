<script setup>
import { pointsFor } from '../game.js'
import { iconFor } from '../categories.js'

const props = defineProps({
  cell: { type: Object, required: true },
  playerName: { type: String, required: true },
  readonly: { type: Boolean, default: false }, // another player's device: watch only
})

const emit = defineEmits(['accept', 'cancel'])

function cancelOutside() {
  if (!props.readonly) emit('cancel')
}
</script>

<template>
  <div class="modal-overlay" @click.self="cancelOutside">
    <div class="modal confirm">
      <span class="confirm-turn">{{ playerName }} választása</span>
      <div class="confirm-badges">
        <span class="badge">{{ iconFor(cell.category) }} {{ cell.category }}</span>
        <span class="badge diff">{{ cell.difficulty }}</span>
        <span class="badge points">{{ pointsFor(cell.difficulty) }} pont</span>
      </div>
      <template v-if="readonly">
        <div class="watch-note"><slot name="waiting" /></div>
      </template>
      <template v-else>
        <p class="confirm-q">Felfeded ezt a kérdést?</p>
        <div class="confirm-actions">
          <button class="btn-primary" @click="emit('accept')">Mehet!</button>
          <button class="btn-ghost" @click="emit('cancel')">Mégse</button>
        </div>
      </template>
    </div>
  </div>
</template>
