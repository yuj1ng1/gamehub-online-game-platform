<script setup lang="ts">
import { ArrowLeft, RotateCcw } from '@lucide/vue'
import { NButton, NModal } from 'naive-ui'
import { computed } from 'vue'

import type { MatchOutcome, MatchSettled } from '../../ws/gameProtocol'
import PlayerAvatar from '../identity/PlayerAvatar.vue'

const props = defineProps<{
  settled: MatchSettled
  actorId: string
  host: boolean
  disabled: boolean
}>()
const show = defineModel<boolean>('show', { required: true })
defineEmits<{ playAgain: []; leave: [] }>()

const outcomeLabels: Record<MatchOutcome, string> = {
  WIN: '获胜',
  LOSE: '惜败',
  DRAW: '平局',
  DNF: '无成绩',
}
const won = computed(() => props.settled.outcomeByActor[props.actorId])
const status = computed(() => {
  if (!props.settled.isValidMatch) {
    return 'INVALID'
  }
  if (won.value) {
    return won.value
  }
  return props.settled.standings.every((player) => player.outcome === 'DRAW') ? 'DRAW' : 'SPECTATOR'
})
const headline = computed(() => {
  if (status.value === 'INVALID') {
    return '无效局'
  }
  if (status.value === 'SPECTATOR') {
    return '对局结束'
  }
  return outcomeLabels[status.value]
})
const reasons: Record<string, string> = {
  FIVE_IN_A_ROW: '连成五子',
  BOARD_FULL: '棋盘已满',
  AGREED_DRAW: '双方同意求和',
  SURRENDER: '一方认输',
  STEP_TIMEOUT: '行动方步时到期',
  BOTH_OFFLINE: '有效超时时双方均离线',
  ACTIVE_LEAVE: '一方主动离房',
  GRACE_TIMEOUT: '离线宽限期已满',
  INSUFFICIENT_ONLINE_PLAYERS: '在座在线玩家不足两人',
  ROUNDS_COMPLETED: '作画轮次已完成',
}
</script>

<template>
  <NModal v-model:show="show" preset="card" class="dialog-card" title="对局结算">
    <div class="result-banner" :data-status="status">
      <strong>{{ headline }}</strong>
      <span v-if="settled.reason && reasons[settled.reason]">{{ reasons[settled.reason] }}</span>
      <span v-if="!settled.isValidMatch">本局不计战绩。</span>
    </div>
    <p v-if="settled.stepCount !== null" class="steps">共 {{ settled.stepCount }} 手</p>
    <table class="standings">
      <thead>
        <tr>
          <th scope="col">名次</th>
          <th scope="col">玩家</th>
          <th scope="col">{{ settled.gameCode === 'DRAW_GUESS' ? '积分' : '执子' }}</th>
          <th scope="col">结果</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="player in settled.standings" :key="player.actorId">
          <td>{{ settled.isValidMatch ? player.rankNo : '—' }}</td>
          <td>
            <div class="player">
              <PlayerAvatar :code="player.avatarCode" :size="25" />
              <div>
                <strong>{{ player.nickname }}</strong>
                <small v-if="player.platformRole === 'GUEST'">游客</small>
                <small v-if="player.forfeit">已判离</small>
              </div>
            </div>
          </td>
          <td>
            {{ settled.gameCode === 'DRAW_GUESS' ? player.scoreValue : player.inGameRole === 'BLACK' ? '黑' : '白' }}
          </td>
          <td>{{ outcomeLabels[player.outcome] }}</td>
        </tr>
      </tbody>
    </table>
    <p v-if="host && settled.gameCode === 'GOMOKU'" class="steps">原席续局将自动互换黑白棋。</p>
    <div class="dialog-actions">
      <NButton secondary :disabled="disabled" @click="$emit('leave')">
        <template #icon><ArrowLeft :size="16" aria-hidden="true" /></template>
        返回大厅
      </NButton>
      <NButton v-if="host" type="primary" :disabled="disabled" @click="$emit('playAgain')">
        <template #icon><RotateCcw :size="16" aria-hidden="true" /></template>
        再来一局
      </NButton>
    </div>
  </NModal>
</template>

<style scoped>
.result-banner {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 4px var(--space-2);
  padding: var(--space-3);
  color: var(--text-primary);
  background: var(--bg-muted);
  border-radius: var(--radius-control);
}

.result-banner strong {
  font-size: 21px;
}

.result-banner[data-status='WIN'] {
  color: #854D0E;
  background: #FEF3C7;
}

.result-banner[data-status='INVALID'] {
  color: #991B1B;
  background: var(--status-danger-soft);
}

.steps {
  margin-block: var(--space-2);
  color: var(--text-secondary);
}

.standings {
  width: 100%;
  margin-block: var(--space-2);
  border-collapse: collapse;
  font-size: 13px;
  text-align: left;
}

.standings th,
.standings td {
  padding: 5px 7px;
  border-bottom: 1px solid var(--border-subtle);
}

.standings th {
  color: var(--text-secondary);
  white-space: nowrap;
}

.player {
  display: flex;
  align-items: center;
  gap: 5px;
  overflow-wrap: anywhere;
}

.player small {
  margin-left: 5px;
  color: var(--text-secondary);
}
</style>
