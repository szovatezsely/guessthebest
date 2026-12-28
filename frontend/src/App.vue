<script setup>
import { ref } from 'vue'
import { codeFromUrl, loadSession } from './rooms.js'
import ModeSelect from './components/ModeSelect.vue'
import SingleGame from './components/SingleGame.vue'
import MultiGame from './components/MultiGame.vue'

// A device that is in a multi-device room goes straight back into it whenever the site is opened
// again (lost connection, closed tab, phone restarted), as long as the room still exists.
// A shared link (?szoba=ABCD) to another room opens the join form with that code filled in.
const linkCode = ref(codeFromUrl())
const savedCode = loadSession()?.code ?? null
const resume = ref(!!savedCode && (!linkCode.value || linkCode.value === savedCode))

const mode = ref(linkCode.value || resume.value ? 'multi' : null) // null (choose) | 'single' | 'multi'

function select(m) {
  resume.value = false
  mode.value = m
}

function backToModes() {
  mode.value = null
  linkCode.value = null
  resume.value = false
}
</script>

<template>
  <h1 class="app-title">Kvíz<span class="accent">rács</span></h1>

  <div v-if="!mode" class="app-shell">
    <ModeSelect @select="select" />
  </div>
  <SingleGame v-else-if="mode === 'single'" @exit="backToModes" />
  <MultiGame v-else :initial-code="linkCode" :resume="resume" @exit="backToModes" />
</template>
