<script setup lang="ts">
import type { GameCode, GameSummary } from '../api/room'
import { gameVisuals } from '../theme/gameVisuals'

defineProps<{
  games: GameSummary[]
  selected: GameCode | null
}>()

defineEmits<{ select: [code: GameCode] }>()
</script>

<template>
  <ul class="game-grid" aria-label="按游戏筛选房间">
    <li v-for="game in games" :key="game.gameCode">
      <button
        type="button"
        class="game-card"
        :class="{ 'is-maintenance': game.status === 'MAINTENANCE' }"
        :aria-pressed="selected === game.gameCode"
        :title="game.status === 'MAINTENANCE' ? game.maintenanceMsg : game.announcement"
        :style="{
          '--game-accent': gameVisuals[game.gameCode].color,
          '--game-surface': gameVisuals[game.gameCode].surface,
        }"
        @click="$emit('select', game.gameCode)"
      >
        <span class="game-heading">
          <span class="game-icon" aria-hidden="true">
            <component :is="gameVisuals[game.gameCode].icon" :size="23" />
          </span>
          <span v-if="game.status === 'MAINTENANCE'" class="maintenance">维护中</span>
        </span>
        <span class="game-title">{{ gameVisuals[game.gameCode].name }}</span>
        <small class="tabular-numbers">
          {{ game.minPlayers === game.maxPlayers ? game.minPlayers : game.minPlayers + '–' + game.maxPlayers }} 人
        </small>
        <span class="game-description">
          {{ game.status === 'MAINTENANCE' ? game.maintenanceMsg : game.announcement }}
        </span>
      </button>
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
  width: 100%;
  height: 100%;
  align-content: start;
  gap: var(--space-1);
  padding: var(--space-4);
  background: var(--bg-surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-card);
  color: var(--text-primary);
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition: transform var(--motion-duration) var(--motion-ease);
}

.game-card:hover {
  transform: translateY(-2px);
}

.game-card[aria-pressed='true'] {
  background: var(--color-primary-soft);
  border-color: var(--color-primary);
}

.game-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 4px;
}

.game-icon {
  display: grid;
  width: 43px;
  height: 43px;
  place-items: center;
  margin-bottom: var(--space-1);
  color: var(--game-accent);
  background: var(--game-surface);
  border-radius: var(--radius-control);
}

.is-maintenance .game-icon {
  filter: saturate(.5);
}

.game-title {
  font-size: 16px;
  font-weight: 650;
}

.maintenance {
  padding: 2px 6px;
  color: #854d0e;
  background: var(--status-warning-soft);
  border-radius: 9999px;
  font-size: 11px;
  white-space: nowrap;
}

.game-card small,
.game-description {
  color: var(--text-secondary);
  font-size: 12px;
}

.game-description {
  display: -webkit-box;
  min-height: 38px;
  overflow: hidden;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
}

@media (min-width: 768px) {
  .game-grid {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}

@media (max-width: 400px) {
  .game-card {
    padding: var(--space-3);
  }
}
</style>
