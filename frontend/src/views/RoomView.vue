<script setup lang="ts">
import { ArrowLeft } from '@lucide/vue'
import { RouterLink, useRoute } from 'vue-router'

const route = useRoute()
</script>

<template>
  <main class="page">
    <header class="page-heading room-heading">
      <RouterLink class="back-link" to="/">
        <ArrowLeft :size="18" aria-hidden="true" />
        <span>返回大厅</span>
      </RouterLink>
      <h1>联机房间 <span class="tabular-numbers">{{ route.params.roomCode }}</span></h1>
    </header>

    <div class="room-layout">
      <section class="panel stage" aria-labelledby="stage-heading">
        <h2 id="stage-heading">游戏舞台</h2>
        <p>对局引擎接入后将在此显示当前游戏。</p>
      </section>
      <aside class="panel" aria-labelledby="seats-heading">
        <h2 id="seats-heading">座位与聊天</h2>
        <p>房间服务接入后将在此显示玩家和消息。</p>
      </aside>
    </div>
  </main>
</template>

<style scoped>
.room-heading {
  display: grid;
  justify-items: start;
}

.back-link {
  display: inline-flex;
  min-height: 44px;
  align-items: center;
  gap: var(--space-2);
  color: var(--color-primary);
  text-decoration: none;
}

h1 {
  overflow-wrap: anywhere;
}

.room-layout {
  display: grid;
  gap: var(--space-4);
}

.stage {
  min-height: 240px;
}

@media (min-width: 768px) {
  .room-layout {
    grid-template-columns: minmax(0, 1fr) 340px;
  }
}
</style>
