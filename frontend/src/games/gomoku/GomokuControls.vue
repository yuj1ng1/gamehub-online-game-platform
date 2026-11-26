<script setup lang="ts">
import { Flag, Handshake, Undo2 } from '@lucide/vue'
import { NButton, NModal } from 'naive-ui'
import { computed, ref, watch } from 'vue'

import PlayerAvatar from '../../components/identity/PlayerAvatar.vue'
import { useServerCountdown } from '../../composables/useServerCountdown'
import type { GomokuCommand, GomokuSnapshot, StoneColor } from '../../ws/gameProtocol'
import type { Seat } from '../../ws/protocol'

const props = defineProps<{
  snapshot: GomokuSnapshot
  actorId: string
  seats: Seat[]
  disabled: boolean
}>()
const emit = defineEmits<{ command: [command: GomokuCommand] }>()
const surrenderOpen = ref(false)
const { remainingMs } = useServerCountdown(() => props.snapshot.turnDeadlineTs)

const sides = computed(() => (['BLACK', 'WHITE'] as const).map((color) => {
  const id = color === 'BLACK' ? props.snapshot.blackActorId : props.snapshot.whiteActorId
  return { id, color, seat: props.seats.find((seat) => seat.actorId === id) }
}))
const playing = computed(() => props.snapshot.currentTurnColor !== null && remainingMs.value > 0)
const canAct = computed(() => playing.value && !props.disabled
  && sides.value.some((side) => side.id === props.actorId))
const undo = computed(() => props.snapshot.undoRemain[props.actorId] ?? 0)
const draw = computed(() => props.snapshot.drawRemain[props.actorId] ?? 0)
const canUndo = computed(() => {
  const last = props.snapshot.lastMove
  return canAct.value && !props.snapshot.pendingNegotiation && undo.value > 0
    && sides.value.find((side) => side.color === last?.color)?.id === props.actorId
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
    <div class="side-cards" aria-label="双方执子和步时">
      <div
        v-for="side in sides"
        :key="side.color"
        class="side"
        :class="{ active: snapshot.currentTurnColor === side.color }"
      >
        <PlayerAvatar v-if="side.seat" :code="side.seat.avatarCode" :size="30" />
        <div class="side-info">
          <p><span class="stone" :data-color="side.color" /> {{ colorLabel(side.color) }}</p>
          <strong>{{ side.seat?.nickname ?? '已离席' }}{{ side.id === actorId ? '（你）' : '' }}</strong>
          <small>悔棋 {{ snapshot.undoRemain[side.id] }}/2 · 求和 {{ snapshot.drawRemain[side.id] }}/2</small>
        </div>
        <span v-if="snapshot.currentTurnColor === side.color" class="step-clock tabular-numbers">
          {{ Math.min(snapshot.stepLimitSec, Math.ceil(remainingMs / 1000)) }}s
        </span>
        <div
          v-if="snapshot.currentTurnColor === side.color"
          class="step-progress"
          :style="{ width: Math.min(100, remainingMs / (snapshot.stepLimitSec * 10)) + '%' }"
        />
      </div>
    </div>

    <div v-if="negotiation && negotiateMs > 0" class="negotiation-card" role="status">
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

    <div v-if="sides.some((side) => side.id === actorId) && snapshot.currentTurnColor" class="action-row">
      <NButton secondary :disabled="!canUndo" @click="$emit('command', { cmd: 'REQUEST_UNDO' })">
        <template #icon><Undo2 :size="17" aria-hidden="true" /></template>
        悔棋 {{ undo }}/2
      </NButton>
      <span :title="snapshot.stepCount < 10 ? '第 10 手后方可求和' : undefined">
        <NButton
          secondary
          :disabled="!canAct || !!negotiation || !draw || snapshot.stepCount < 10"
          @click="$emit('command', { cmd: 'REQUEST_DRAW' })"
        >
          <template #icon><Handshake :size="17" aria-hidden="true" /></template>
          求和 {{ draw }}/2
        </NButton>
      </span>
      <span :title="snapshot.stepCount < 6 ? '第 6 手后方可认输' : undefined">
        <NButton secondary type="error" :disabled="!canAct || snapshot.stepCount < 6" @click="surrenderOpen = true">
          <template #icon><Flag :size="17" aria-hidden="true" /></template>
          认输
        </NButton>
      </span>
    </div>
    <p v-if="snapshot.currentTurnColor" class="step-status">
      第 {{ snapshot.stepCount }} 手 · {{ colorLabel(snapshot.currentTurnColor) }}行动
      <span v-if="snapshot.stepCount < 6 && sides.some((side) => side.id === actorId)"> · 第 6 手后可认输</span>
    </p>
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
.gomoku-controls,
.side-info {
  display: grid;
  min-width: 0;
  gap: var(--space-2);
}

.side-cards {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-2);
}

.side {
  position: relative;
  display: flex;
  min-width: 0;
  align-items: center;
  gap: var(--space-2);
  overflow: hidden;
  padding: var(--space-2);
  background: var(--bg-muted);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-control);
}

.side.active {
  background: var(--game-surface);
  border-color: var(--game-accent);
}

.side-info {
  gap: 1px;
  font-size: 12px;
}

.side-info strong {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.side-info small,
.step-status,
.negotiation-card p {
  color: var(--text-secondary);
  font-size: 12px;
}

.side-info p,
.action-row,
.negotiation-card {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.stone {
  width: 11px;
  height: 11px;
  border: 1px solid #6B6C71;
  border-radius: 50%;
  background: #FFFFFF;
}

.stone[data-color='BLACK'] {
  background: #242427;
}

.step-clock {
  margin-left: auto;
  color: var(--game-accent);
  font-size: 18px;
  font-weight: 700;
}

.step-progress {
  position: absolute;
  bottom: 0;
  left: 0;
  height: 2px;
  background: var(--game-accent);
}

.action-row {
  flex-wrap: wrap;
  justify-content: center;
}

.negotiation-card {
  justify-content: space-between;
  padding: var(--space-2) var(--space-3);
  background: var(--color-primary-soft);
  border-radius: var(--radius-control);
}

.step-status {
  text-align: center;
}
</style>
