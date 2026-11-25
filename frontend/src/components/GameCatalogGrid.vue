<script setup lang="ts">
import {
  Flag,
  Grid3X3,
  MessagesSquare,
  Paintbrush,
} from '@lucide/vue'

const games = [
  {
    code: 'GOMOKU',
    name: '五子棋',
    players: '2 人',
    description: '15 × 15 棋盘，先连成五子获胜。',
    icon: Grid3X3,
    color: 'var(--game-gomoku)',
  },
  {
    code: 'DRAW_GUESS',
    name: '你画我猜',
    players: '2–6 人',
    description: '轮流画出提示，其他玩家猜词得分。',
    icon: Paintbrush,
    color: 'var(--game-draw-guess)',
  },
  {
    code: 'UNDERCOVER',
    name: '谁是卧底',
    players: '3–6 人',
    description: '根据每轮描述和投票找出卧底。',
    icon: MessagesSquare,
    color: 'var(--game-undercover)',
  },
  {
    code: 'MINESWEEPER',
    name: '同图扫雷',
    players: '2–4 人',
    description: '在同一张雷图上比拼完赛用时。',
    icon: Flag,
    color: 'var(--game-minesweeper)',
  },
]
</script>

<template>
  <ul class="game-grid">
    <li
      v-for="game in games"
      :key="game.code"
      class="game-card"
      :style="{ '--game-accent': game.color }"
    >
      <component :is="game.icon" :size="23" class="game-icon" aria-hidden="true" />
      <h2>{{ game.name }}</h2>
      <small class="tabular-numbers">{{ game.players }}</small>
      <p>{{ game.description }}</p>
    </li>
  </ul>
</template>

<style scoped>
.game-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-3);
  margin: 0;
  padding: 0;
  list-style: none;
}

.game-card {
  display: grid;
  align-content: start;
  gap: var(--space-1);
  padding: var(--space-4);
  background: var(--bg-surface);
  border: 1px solid var(--border-subtle);
  border-top: 3px solid var(--game-accent);
  border-radius: var(--radius-card);
}

.game-icon {
  margin-bottom: var(--space-2);
  color: var(--game-accent);
}

.game-card small,
.game-card p {
  color: var(--text-secondary);
}

.game-card small {
  font-size: 12px;
}

.game-card p {
  margin-top: var(--space-1);
}

@media (min-width: 768px) {
  .game-grid {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}
</style>
