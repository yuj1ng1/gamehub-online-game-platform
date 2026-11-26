<script setup lang="ts">
import { ArrowRight, Check, Minus } from '@lucide/vue'
import { NButton } from 'naive-ui'
import { computed } from 'vue'

import type { UndercoverTable } from '../../ws/gameProtocol'

const props = defineProps<{
  stage: UndercoverTable
  actorId: string
  disabled: boolean
}>()
const selected = defineModel<string | null>('selected', { required: true })
defineEmits<{ vote: [target: string | null] }>()

const voting = computed(() => props.stage.phase === 'VOTING' || props.stage.phase === 'PK_VOTING')
const eligible = computed(() => props.stage.eligibleVoterActorIds.includes(props.actorId))
const voted = computed(() => props.stage.players.some((player) => player.actorId === props.actorId && player.voted))
const selectedPlayer = computed(() =>
  props.stage.players.find((player) => player.actorId === selected.value && player.alive),
)
const allInPk = computed(() => props.stage.phase === 'PK_VOTING'
  && props.stage.eligibleVoterActorIds.every((actorId) => props.stage.pkCandidateActorIds.includes(actorId)))

function seatLabel(actorId: string) {
  const seat = props.stage.players.find((player) => player.actorId === actorId)
  return seat ? (seat.seatNo + 1) + '号' : '已离场玩家'
}
</script>

<template>
  <div v-if="stage.pkCandidateActorIds.length" class="pk-banner" role="status">
    <strong>PK 辩解席</strong>
    <span>{{ stage.pkCandidateActorIds.map(seatLabel).join('、') }}</span>
    <p v-if="stage.phase === 'PK_VOTING'">
      {{ allInPk ? '全员互投，不可投自己。' : '台下存活玩家有投票权，只能投给 PK 候选人。' }}
    </p>
  </div>

  <div v-if="voting" class="vote-controls">
    <p v-if="!eligible">本阶段仅可观看投票。</p>
    <p v-else-if="voted" class="voted"><Check :size="16" aria-hidden="true" /> 已提交，等待统一亮票。</p>
    <template v-else>
      <NButton
        type="primary"
        :disabled="disabled || !selectedPlayer"
        @click="$emit('vote', selected)"
      >
        {{ selectedPlayer ? '确认投给 ' + (selectedPlayer.seatNo + 1) + ' 号' : '请选择投票对象' }}
      </NButton>
      <NButton secondary :disabled="disabled" @click="$emit('vote', null)">
        <template #icon><Minus :size="16" aria-hidden="true" /></template>
        弃票
      </NButton>
    </template>
  </div>

  <section v-if="stage.lastVoteReveal" class="reveal-summary" aria-label="亮票公示">
    <h3>第 {{ stage.lastVoteReveal.roundNo }} 轮{{ stage.lastVoteReveal.pk ? ' PK' : '' }}亮票</h3>
    <ul class="tabular-numbers">
      <li v-for="ballot in stage.lastVoteReveal.votes" :key="ballot.voter">
        <span>{{ seatLabel(ballot.voter) }}</span>
        <ArrowRight :size="13" aria-label="投给" />
        <strong>{{ ballot.target ? seatLabel(ballot.target) : '弃票' }}</strong>
      </li>
    </ul>
  </section>
</template>

<style scoped>
.pk-banner,
.reveal-summary {
  padding: var(--space-3);
  border-radius: var(--radius-control);
}

.pk-banner {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-1) var(--space-2);
  color: #5b267d;
  background: #f5e9fe;
}

.pk-banner p {
  flex-basis: 100%;
}

.vote-controls,
.voted,
.reveal-summary ul,
.reveal-summary li {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.vote-controls {
  flex-wrap: wrap;
}

.vote-controls button {
  min-height: 44px;
}

.reveal-summary {
  background: var(--bg-muted);
}

.reveal-summary h3 {
  font-size: 14px;
}

.reveal-summary ul {
  flex-wrap: wrap;
  margin: var(--space-2) 0 0;
  padding: 0;
  list-style: none;
}

.reveal-summary li {
  padding: 4px 8px;
  background: var(--bg-surface);
  border-radius: var(--radius-control);
}
</style>
