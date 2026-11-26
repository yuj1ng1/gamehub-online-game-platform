<script setup lang="ts">
import { ArrowLeft, ChartNoAxesCombined, ImageDown, RotateCcw } from '@lucide/vue'
import { NButton, NModal } from 'naive-ui'
import { computed, ref, shallowRef } from 'vue'

import type { SharePoster } from '../../composables/useShareCardPoster'
import PaceCompareModal from '../../games/minesweeper/PaceCompareModal.vue'
import { factionLabels } from '../../games/undercover/undercoverLabels'
import { useAuthStore } from '../../stores/auth'
import { formatRaceTime, outcomeLabels } from '../../theme/resultLabels'
import type { MatchSettled, MatchStanding, UndercoverFaction } from '../../ws/gameProtocol'
import PlayerAvatar from '../identity/PlayerAvatar.vue'
import SharePosterPreviewModal from '../share-card/SharePosterPreviewModal.vue'

const props = defineProps<{
  settled: MatchSettled
  actorId: string
  roomCode: string
  host: boolean
  disabled: boolean
}>()
const show = defineModel<boolean>('show', { required: true })
defineEmits<{ playAgain: []; leave: [] }>()
const showPace = ref(false)
const auth = useAuthStore()
const poster = shallowRef<SharePoster | null>(null)
const myStanding = computed(() => props.settled.standings.find((player) => player.actorId === props.actorId))
const canShare = computed(() => auth.role === 'USER' && props.settled.isValidMatch && myStanding.value != null)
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
  FACTION_WON: '已分出获胜阵营',
  THREE_PEACE_ROUNDS: '连续三轮无人出局',
  RACE_COMPLETED: '所有选手已结束竞速',
  RACE_TIMEOUT: '竞速时间已到',
  USER_MUTED: '玩家因禁言判离',
  ACCOUNT_BANNED: '玩家因封禁判离',
}
const metricHeading = computed(() => ({
  GOMOKU: '执子',
  DRAW_GUESS: '积分',
  UNDERCOVER: '阵营',
  MINESWEEPER: '核算用时',
})[props.settled.gameCode])

function metric(player: MatchStanding) {
  switch (props.settled.gameCode) {
    case 'GOMOKU':
      return player.inGameRole === 'BLACK' ? '黑' : '白'
    case 'DRAW_GUESS':
      return player.scoreValue
    case 'UNDERCOVER':
      return factionLabels[player.inGameRole as UndercoverFaction] ?? '—'
    case 'MINESWEEPER':
      return player.durationScoreMs == null ? '未完赛' : formatRaceTime(player.durationScoreMs)
  }
}

function makePoster() {
  const me = myStanding.value
  if (!me) {
    return
  }
  poster.value = {
    type: 'match',
    nickname: me.nickname,
    avatarCode: me.avatarCode,
    gameCode: props.settled.gameCode,
    roomCode: props.roomCode,
    matchNo: props.settled.matchNo,
    outcome: me.outcome,
    score: me.scoreValue,
    durationMs: me.durationScoreMs,
    actualMs: me.actualFinishMs,
    mineHits: me.mineHits,
    players: props.settled.standings.map((player) => ({
      nickname: player.nickname,
      guest: player.platformRole === 'GUEST',
      rankNo: player.rankNo,
      outcome: player.outcome,
    })),
  }
}
</script>

<template>
  <NModal v-model:show="show" preset="card" class="dialog-card" title="对局结算">
    <div class="result-banner" :data-status="status">
      <strong>{{ headline }}</strong>
      <span v-if="settled.reason && reasons[settled.reason]">{{ reasons[settled.reason] }}</span>
      <span v-if="settled.winningFactions?.length">
        {{ settled.winningFactions.map((faction) => factionLabels[faction]).join('与') }}获胜
      </span>
      <span v-if="!settled.isValidMatch">本局不计战绩。</span>
    </div>
    <p v-if="settled.stepCount !== null" class="steps">共 {{ settled.stepCount }} 手</p>
    <div v-if="settled.gameCode === 'UNDERCOVER'" class="word-reveal">
      <p>平民词 <strong>{{ settled.civilianWord }}</strong></p>
      <p>卧底词 <strong>{{ settled.undercoverWord }}</strong></p>
    </div>
    <table v-if="!showPace" class="standings tabular-numbers">
      <thead>
        <tr>
          <th scope="col">名次</th>
          <th scope="col">玩家</th>
          <th scope="col">{{ metricHeading }}</th>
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
          <td>{{ metric(player) }}</td>
          <td>{{ settled.isValidMatch ? outcomeLabels[player.outcome] : '—' }}</td>
        </tr>
      </tbody>
    </table>
    <PaceCompareModal
      v-if="showPace && settled.paceComparison"
      :comparison="settled.paceComparison"
      :standings="settled.standings"
    />
    <NButton
      v-if="settled.paceComparison?.length"
      class="pace-toggle"
      secondary
      :aria-expanded="showPace"
      @click="showPace = !showPace"
    >
      <template #icon><ChartNoAxesCombined :size="16" aria-hidden="true" /></template>
      {{ showPace ? '查看结算排名' : '用时与配速对比' }}
    </NButton>
    <p v-if="host && settled.gameCode === 'GOMOKU'" class="steps">原席续局将自动互换黑白棋。</p>
    <div class="dialog-actions">
      <NButton v-if="canShare" secondary type="primary" @click="makePoster">
        <template #icon><ImageDown :size="16" aria-hidden="true" /></template>
        战绩分享海报
      </NButton>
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
  <SharePosterPreviewModal v-if="poster" v-model="poster" />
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

.word-reveal {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2) var(--space-4);
  margin-block: var(--space-3);
  padding: var(--space-2) var(--space-3);
  color: #4c1d65;
  background: #f5e9fe;
  border-radius: var(--radius-control);
  overflow-wrap: anywhere;
}

.pace-toggle {
  min-height: 44px;
  margin-block: var(--space-2);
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
