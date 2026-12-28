<script setup>
import { ref, computed, onMounted, onBeforeUnmount } from 'vue'
import { iconFor } from '../categories.js'

defineProps({
  categories: { type: Array, required: true },
})

// Opens while a mouse hovers it, or stays open after a tap/click until tapped again or elsewhere.
const hovering = ref(false)
const pinned = ref(false)
const open = computed(() => hovering.value || pinned.value)
const root = ref(null)

function onPointerEnter(e) {
  if (e.pointerType === 'mouse') hovering.value = true
}
function onPointerLeave(e) {
  if (e.pointerType === 'mouse') hovering.value = false
}
function onOutside(e) {
  if (root.value && !root.value.contains(e.target)) pinned.value = false
}

onMounted(() => document.addEventListener('pointerdown', onOutside))
onBeforeUnmount(() => document.removeEventListener('pointerdown', onOutside))
</script>

<template>
  <div ref="root" class="legend" @pointerenter="onPointerEnter" @pointerleave="onPointerLeave">
    <button
      type="button"
      class="legend-btn"
      :aria-expanded="open"
      aria-label="Melyik ikon melyik téma?"
      @click="pinned = !pinned"
    >
      i
    </button>
    <div v-if="open" class="legend-pop" role="tooltip">
      <p class="legend-title">Melyik ikon melyik téma?</p>
      <ul class="legend-list">
        <li v-for="c in categories" :key="c">
          <span class="legend-icon" aria-hidden="true">{{ iconFor(c) }}</span>
          <span>{{ c }}</span>
        </li>
      </ul>
    </div>
  </div>
</template>
