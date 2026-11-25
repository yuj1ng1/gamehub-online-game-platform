<script setup lang="ts">
import { Lightbulb, Pencil } from '@lucide/vue'
import { computed } from 'vue'

import type { DrawGuessSnapshot } from '../../ws/gameProtocol'

const props = defineProps<{ snapshot: DrawGuessSnapshot; actorId: string }>()
const drawerName = computed(() => props.snapshot.drawerActorId
  ? props.snapshot.playerNames[props.snapshot.drawerActorId]
  : null)
</script>

<template>
  <div class="hint-bar">
    <div class="round-meta">
      <span>第 {{ snapshot.roundNo }}/{{ snapshot.maxRounds }} 轮</span>
      <span>第 {{ snapshot.subRoundNo }}/{{ snapshot.playerCount }} 位画手</span>
      <strong v-if="drawerName">
        <Pencil :size="15" aria-hidden="true" />
        {{ snapshot.drawerActorId === actorId ? '你在作画' : drawerName }}
      </strong>
    </div>
    <div v-if="snapshot.phase === 'DRAWING'" class="clues" role="status">
      <strong v-if="snapshot.selectedWord" class="secret-word">{{ snapshot.selectedWord }}</strong>
      <template v-else-if="snapshot.wordLength">
        <div class="letter-slots" aria-hidden="true">
          <span v-for="letter in snapshot.wordLength" :key="letter" />
        </div>
        <span>{{ snapshot.wordLength }} 字</span>
      </template>
      <span v-if="snapshot.hintCategory" class="category">
        <Lightbulb :size="15" aria-hidden="true" /> 分类 {{ snapshot.hintCategory }}
      </span>
    </div>
  </div>
</template>

<style scoped>
.hint-bar,
.round-meta,
.round-meta strong,
.clues,
.category,
.letter-slots {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.hint-bar {
  min-height: 38px;
  flex-wrap: wrap;
  justify-content: space-between;
}

.round-meta {
  flex-wrap: wrap;
  color: var(--text-secondary);
  font-size: 13px;
}

.round-meta strong {
  color: var(--text-primary);
  overflow-wrap: anywhere;
}

.clues {
  flex-wrap: wrap;
  font-size: 13px;
}

.secret-word,
.category {
  padding: 4px 10px;
  border-radius: 999px;
}

.secret-word {
  color: #166534;
  background: var(--status-success-soft);
  font-size: 16px;
}

.category {
  color: #92400E;
  background: var(--status-warning-soft);
}

.letter-slots {
  gap: 3px;
}

.letter-slots span {
  width: 13px;
  height: 17px;
  border-bottom: 1px dashed var(--text-secondary);
}
</style>
