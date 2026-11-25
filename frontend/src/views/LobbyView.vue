<script setup lang="ts">
import { UsersRound } from '@lucide/vue'

import GameCatalogGrid from '../components/GameCatalogGrid.vue'
</script>

<template>
  <main class="page">
    <header class="page-heading">
      <h1>游戏大厅</h1>
    </header>
    <GameCatalogGrid />

    <section class="panel" aria-labelledby="room-list-heading">
      <h2 id="room-list-heading">公开房间</h2>
      <div class="rooms-empty">
        <UsersRound :size="24" aria-hidden="true" />
        <p>房间列表将在联机服务接入后显示。</p>
      </div>
    </section>
  </main>
</template>

<style scoped>
.rooms-empty {
  display: grid;
  min-height: 124px;
  place-content: center;
  justify-items: center;
  gap: var(--space-2);
  margin-top: var(--space-4);
  padding: var(--space-4);
  background: var(--bg-muted);
  border-radius: var(--radius-control);
  color: var(--text-secondary);
  text-align: center;
}
</style>
