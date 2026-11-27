<script setup lang="ts">
import { ArrowLeft, ArrowRight, Flag, Handshake, Undo2 } from '@lucide/vue'
import { NButton, NModal } from 'naive-ui'
import { computed, ref, watch } from 'vue'

import PlayerAvatar from '../../components/identity/PlayerAvatar.vue'
import { useServerCountdown } from '../../composables/useServerCountdown'
import type { GomokuCommand, GomokuSnapshot, StoneColor } from '../../ws/gameProtocol'
import type { Seat } from '../../ws/protocol'

const DIAL_RADIUS = 19
const DIAL_CIRCUMFERENCE = 2 * Math.PI * DIAL_RADIUS

const props = defineProps<{
  snapshot: GomokuSnapshot
  actorId: string
  seats: Seat[]
  disabled: boolean
}>()
const emit = defineEmits<{ command: [command: GomokuCommand] }>()
const surrenderOpen = ref(false)
const { remainingMs } = useServerCountdown(() => props.snapshot.turnDeadlineTs)

const blackSide = computed(() => ({
  id: props.snapshot.blackActorId,
  color: 'BLACK' as const,
  seat: props.seats.find((seat) => seat.actorId === props.snapshot.blackActorId),
}))
const whiteSide = computed(() => ({
  id: props.snapshot.whiteActorId,
  color: 'WHITE' as const,
  seat: props.seats.find((seat) => seat.actorId === props.snapshot.whiteActorId),
}))
const isPlayer = computed(() => (
  props.actorId === blackSide.value.id || props.actorId === whiteSide.value.id
))
const playing = computed(() => props.snapshot.currentTurnColor !== null && remainingMs.value > 0)
const canAct = computed(() => playing.value && !props.disabled && isPlayer.value)
const stepSeconds = computed(() => Math.min(
  props.snapshot.stepLimitSec,
  Math.max(0, Math.ceil(remainingMs.value / 1000)),
))
const dialDashoffset = computed(() => {
  if (!props.snapshot.currentTurnColor) {
    return DIAL_CIRCUMFERENCE
  }
  const ratio = Math.max(0, Math.min(1, remainingMs.value / (props.snapshot.stepLimitSec * 1000)))
  return DIAL_CIRCUMFERENCE * (1 - ratio)
})

const undo = computed(() => props.snapshot.undoRemain[props.actorId] ?? 0)
const draw = computed(() => props.snapshot.drawRemain[props.actorId] ?? 0)
const canUndo = computed(() => {
  const last = props.snapshot.lastMove
  const lastOwner = last?.color === 'BLACK' ? blackSide.value.id : whiteSide.value.id
  return canAct.value && !props.snapshot.pendingNegotiation && undo.value > 0
    && Boolean(last) && lastOwner === props.actorId
})
const negotiation = computed(() => props.snapshot.pendingNegotiation)
const { remainingMs: negotiateMs } = useServerCountdown(() => negotiation.value?.expireTs)

watch(playing, (active) => {
  if (!active) {
    surrenderOpen.value = false
  }
})

function colorLabel(color: StoneColor) {
  return color === 'BLACK' ? '黑方' : '白方'
}

function respond(accept: boolean) {
  if (canAct.value && negotiation.value && negotiateMs.value > 0) {
    emit('command', {
      cmd: 'RESPOND_NEGOTIATE',
      requestId: negotiation.value.requestId,
      accept,
    })
  }
}

function surrender() {
  surrenderOpen.value = false
  if (canAct.value && props.snapshot.stepCount >= 6) {
    emit('command', { cmd: 'SURRENDER' })
  }
}
</script>

<template>
  <div class="gomoku-controls">
    <!-- 紧凑单行三段式对弈顶栏：左黑方 — 中央醒目圆形步时表盘 — 右白方 -->
    <div class="duel-bar" aria-label="双方执子和步时">
      <div
        class="duel-side side-black"
        :class="{ active: snapshot.currentTurnColor === 'BLACK' }"
      >
        <PlayerAvatar v-if="blackSide.seat" :code="blackSide.seat.avatarCode" :size="30" />
        <span class="stone" data-color="BLACK" aria-hidden="true" />
        <div class="side-meta">
          <strong :title="blackSide.seat?.nickname ?? '已离席'">
            {{ blackSide.seat?.nickname ?? '已离席' }}
          </strong>
          <small>{{ blackSide.id === actorId ? '执黑 · 你' : '黑方' }}</small>
        </div>
      </div>

      <div
        class="duel-clock-hub tabular-numbers"
        :class="{ urgent: playing && stepSeconds <= 10, finished: !snapshot.currentTurnColor }"
        role="timer"
        :aria-label="snapshot.currentTurnColor
          ? `${colorLabel(snapshot.currentTurnColor)}行动，剩余 ${stepSeconds} 秒`
          : `本局结束，共 ${snapshot.stepCount} 手`"
      >
        <ArrowLeft
          :size="15"
          class="turn-pointer"
          :class="{ active: snapshot.currentTurnColor === 'BLACK' }"
          aria-hidden="true"
        />
        <div class="clock-circle">
          <svg viewBox="0 0 44 44" aria-hidden="true">
            <circle class="dial-track" cx="22" cy="22" :r="DIAL_RADIUS" />
            <circle
              v-if="snapshot.currentTurnColor"
              class="dial-progress"
              cx="22"
              cy="22"
              :r="DIAL_RADIUS"
              :stroke-dasharray="DIAL_CIRCUMFERENCE"
              :stroke-dashoffset="dialDashoffset"
            />
          </svg>
          <span v-if="snapshot.currentTurnColor" class="clock-value">{{ stepSeconds }}s</span>
          <span v-else class="clock-ended">终局</span>
        </div>
        <ArrowRight
          :size="15"
          class="turn-pointer"
          :class="{ active: snapshot.currentTurnColor === 'WHITE' }"
          aria-hidden="true"
        />
      </div>

      <div
        class="duel-side side-white"
        :class="{ active: snapshot.currentTurnColor === 'WHITE' }"
      >
        <div class="side-meta">
          <strong :title="whiteSide.seat?.nickname ?? '已离席'">
            {{ whiteSide.seat?.nickname ?? '已离席' }}
          </strong>
          <small>{{ whiteSide.id === actorId ? '你 · 执白' : '白方' }}</small>
        </div>
        <span class="stone" data-color="WHITE" aria-hidden="true" />
        <PlayerAvatar v-if="whiteSide.seat" :code="whiteSide.seat.avatarCode" :size="30" />
      </div>
    </div>

    <div v-if="negotiation && negotiateMs > 0" class="negotiation-card tabular-numbers" role="status">
      <div>
        <strong>
          {{ negotiation.fromActorId === actorId ? '已发出' : '收到' }}
          {{ negotiation.kind === 'UNDO' ? '悔棋' : '求和' }}请求
        </strong>
        <p>还有 {{ Math.min(10, Math.ceil(negotiateMs / 1000)) }} 秒自动拒绝，步时继续。</p>
      </div>
      <div v-if="canAct && negotiation.fromActorId !== actorId" class="action-row">
        <NButton secondary size="small" @click="respond(false)">拒绝</NButton>
        <NButton type="primary" size="small" @click="respond(true)">同意</NButton>
      </div>
    </div>

    <slot />

    <div v-if="snapshot.currentTurnColor" class="gomoku-footer tabular-numbers">
      <p class="step-status">
        第 {{ snapshot.stepCount }} 手 · {{ colorLabel(snapshot.currentTurnColor) }}行动
        <span v-if="snapshot.stepCount < 6 && isPlayer"> · 第 6 手后可认输</span>
      </p>

      <div v-if="isPlayer" class="action-row">
        <NButton size="small" secondary :disabled="!canUndo" @click="$emit('command', { cmd: 'REQUEST_UNDO' })">
          <template #icon><Undo2 :size="16" aria-hidden="true" /></template>
          悔棋 {{ undo }}/2
        </NButton>
        <span :title="snapshot.stepCount < 10 ? '第 10 手后方可求和' : undefined">
          <NButton
            size="small"
            secondary
            :disabled="!canAct || !!negotiation || !draw || snapshot.stepCount < 10"
            @click="$emit('command', { cmd: 'REQUEST_DRAW' })"
          >
            <template #icon><Handshake :size="16" aria-hidden="true" /></template>
            求和 {{ draw }}/2
          </NButton>
        </span>
        <span :title="snapshot.stepCount < 6 ? '第 6 手后方可认输' : undefined">
          <NButton
            size="small"
            secondary
            type="error"
            :disabled="!canAct || snapshot.stepCount < 6"
            @click="surrenderOpen = true"
          >
            <template #icon><Flag :size="16" aria-hidden="true" /></template>
            认输
          </NButton>
        </span>
      </div>
    </div>
  </div>

  <NModal v-model:show="surrenderOpen" preset="card" class="dialog-card" title="确认认输">
    <p>确认后本局结束，对手获胜。</p>
    <div class="dialog-actions">
      <NButton @click="surrenderOpen = false">继续对局</NButton>
      <NButton type="error" :disabled="!canAct" @click="surrender">确认认输</NButton>
    </div>
  </NModal>
</template>

<style scoped>
.gomoku-controls {
  display: grid;
  min-width: 0;
  gap: var(--space-2);
}

.duel-bar {
  display: grid;
  min-height: 50px;
  grid-template-columns: minmax(0, 1fr) auto minmax(0, 1fr);
  align-items: center;
  gap: var(--space-2);
  padding: 4px 10px;
  background: var(--bg-muted);
  border: 1px solid var(--border-subtle);
  border-radius: 10px;
}

.duel-side {
  display: flex;
  min-width: 0;
  min-height: 42px;
  align-items: center;
  gap: 8px;
  padding: 3px 8px;
  border: 1px solid transparent;
  border-radius: var(--radius-control);
  transition:
    background-color var(--motion-duration) var(--motion-ease),
    border-color var(--motion-duration) var(--motion-ease);
}

.side-black {
  justify-self: stretch;
}

.side-white {
  justify-self: stretch;
  justify-content: flex-end;
  text-align: right;
}

.duel-side.active {
  background: var(--game-surface);
  border-color: var(--game-accent);
  box-shadow: 0 1px 4px rgb(180 83 9 / 12%);
}

.side-meta {
  display: grid;
  min-width: 0;
  line-height: 1.25;
}

.side-meta strong {
  overflow: hidden;
  font-size: 13px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.side-meta small {
  color: var(--text-secondary);
  font-size: 11px;
  white-space: nowrap;
}

.duel-side.active .side-meta small {
  color: var(--game-accent);
  font-weight: 600;
}

.stone {
  width: 13px;
  height: 13px;
  flex: none;
  border-radius: 50%;
  border: 1px solid #8c8275;
  background: radial-gradient(circle at 35% 32%, #ffffff, #d9d3c7);
  box-shadow: 0 1px 2px rgb(15 23 42 / 18%);
}

.stone[data-color='BLACK'] {
  border-color: #18181b;
  background: radial-gradient(circle at 35% 32%, #63666f, #141518);
}

.duel-clock-hub {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.turn-pointer {
  color: var(--border-strong);
  opacity: .38;
  transition: opacity var(--motion-duration), transform var(--motion-duration), color var(--motion-duration);
}

.turn-pointer.active {
  color: var(--game-accent);
  opacity: 1;
}

.duel-clock-hub.urgent .turn-pointer.active {
  color: var(--status-danger);
}

.clock-circle {
  position: relative;
  display: grid;
  width: 44px;
  height: 44px;
  place-items: center;
  background: var(--bg-surface);
  border-radius: 50%;
  box-shadow: 0 1px 4px rgb(15 23 42 / 8%);
}

.clock-circle svg {
  position: absolute;
  inset: 0;
  width: 44px;
  height: 44px;
  transform: rotate(-90deg);
}

.dial-track,
.dial-progress {
  fill: none;
  stroke-width: 3.2;
}

.dial-track {
  stroke: #e2e8f0;
}

.dial-progress {
  stroke: var(--game-accent);
  stroke-linecap: round;
}

.duel-clock-hub.urgent .dial-progress {
  stroke: var(--status-danger);
}

.clock-value {
  position: relative;
  color: var(--game-accent);
  font-size: 13px;
  font-weight: 750;
  line-height: 1;
}

.duel-clock-hub.urgent .clock-value {
  color: var(--status-danger);
}

.clock-ended {
  position: relative;
  color: var(--text-secondary);
  font-size: 11px;
  font-weight: 650;
}

.gomoku-footer,
.action-row,
.negotiation-card {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.gomoku-footer {
  flex-wrap: wrap;
  justify-content: space-between;
  padding-top: 2px;
}

.action-row {
  flex-wrap: wrap;
  justify-content: center;
}

.negotiation-card {
  justify-content: space-between;
  padding: 6px var(--space-3);
  background: var(--color-primary-soft);
  border-radius: var(--radius-control);
}

.step-status,
.negotiation-card p {
  color: var(--text-secondary);
  font-size: 12px;
}

@media (max-width: 767.98px) {
  .duel-bar {
    min-height: 48px;
    gap: 4px;
    padding: 3px 6px;
  }

  .duel-side {
    min-height: 40px;
    gap: 6px;
    padding: 2px 5px;
  }

  .clock-circle,
  .clock-circle svg {
    width: 42px;
    height: 42px;
  }

  .gomoku-footer {
    justify-content: center;
  }

  .action-row :deep(.n-button) {
    min-height: 44px;
  }
}
</style>
