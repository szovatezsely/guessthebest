<script setup>
defineEmits(['select'])
</script>

<template>
  <div class="card setup mode-select">
    <h2 class="subtitle">Hogyan <span class="accent">játszotok?</span></h2>
    <p>
      5×5 mező, mindegyiken egy téma és nehézség. A helyes válasz pontot ér (könnyű 1, közepes 2,
      nehéz 3), és kipipálja a mezőt.
    </p>

    <div class="choice-list">
      <button class="choice" @click="$emit('select', 'single')">
        <span class="choice-icon" aria-hidden="true">📱</span>
        <span class="choice-text">
          <strong>Egy eszköz</strong>
          <small>Mindenki ugyanazt a képernyőt nézi, és felváltva választotok.</small>
        </span>
      </button>
      <button class="choice" @click="$emit('select', 'multi')">
        <span class="choice-icon" aria-hidden="true">👥</span>
        <span class="choice-text">
          <strong>Több eszköz</strong>
          <small>Mindenki a saját telefonján vagy gépén játszik, egy közös szobában.</small>
        </span>
      </button>
    </div>
  </div>
</template>
