<script setup>
import { ref, computed } from 'vue'
import { roomLink } from '../rooms.js'

const props = defineProps({
  code: { type: String, required: true },
})

const link = computed(() => roomLink(props.code))
const copied = ref(false)
const canShare = typeof navigator !== 'undefined' && typeof navigator.share === 'function'

async function copy() {
  try {
    await navigator.clipboard.writeText(link.value)
    copied.value = true
    setTimeout(() => (copied.value = false), 2000)
  } catch {
    // No clipboard access (e.g. plain http on a LAN address): let the player copy it by hand.
    window.prompt('Másold ki a linket:', link.value)
  }
}

async function share() {
  try {
    await navigator.share({
      title: 'Kvízrács',
      text: `Gyere játszani! Szobakód: ${props.code}`,
      url: link.value,
    })
  } catch {
    // Closing the share sheet rejects; nothing to do.
  }
}
</script>

<template>
  <div class="share-room">
    <button type="button" class="btn-ghost small" @click="copy">
      {{ copied ? 'Másolva! ✓' : 'Link másolása' }}
    </button>
    <button v-if="canShare" type="button" class="btn-ghost small" @click="share">Megosztás</button>
  </div>
</template>
