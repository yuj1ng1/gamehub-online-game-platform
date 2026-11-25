<script setup lang="ts">
import PageTabs from '../components/PageTabs.vue'

const boards = [
  { id: 'GOMOKU', name: '五子棋风云榜' },
  { id: 'DRAW_GUESS', name: '你画我猜积分榜' },
  { id: 'UNDERCOVER', name: '谁是卧底推理榜' },
  { id: 'MINESWEEPER_BEGINNER', name: '扫雷初级竞速榜' },
  { id: 'MINESWEEPER_INTERMEDIATE', name: '扫雷中级竞速榜' },
] as const
</script>

<template>
  <main class="page">
    <header class="page-heading">
      <h1>排行榜</h1>
    </header>
    <section class="panel" aria-label="游戏排行榜">
      <PageTabs
        id="leaderboards"
        label="选择排行榜"
        :tabs="boards"
      >
        <p class="board-status">榜单服务接入后将在此显示排名。</p>
      </PageTabs>
    </section>
  </main>
</template>

<style scoped>
.board-status {
  color: var(--text-secondary);
}
</style>
