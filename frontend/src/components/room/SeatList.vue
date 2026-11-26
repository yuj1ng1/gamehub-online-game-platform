<script setup lang="ts">
import { CircleUserRound, Crown, LockKeyhole } from '@lucide/vue'
import { NButton } from 'naive-ui'
import { computed } from 'vue'

import type { RoomState } from '../../api/room'
import { useServerCountdown } from '../../composables/useServerCountdown'
import type { RoomSnapshot } from '../../ws/protocol'
import PlayerAvatar from '../identity/PlayerAvatar.vue'

const GRACE_LIMIT_SECONDS: Partial<Record<RoomState, number>> = {
  WAITING: 15,
  READY: 15,
  PLAYING: 45,
  SETTLING: 15,
}

const props = defineProps<{
  snapshot: RoomSnapshot
  actorId: string
  disabled: boolean
}>()

defineEmits<{
  start: []
  edit: []
  ready: [value: boolean]
  returnWaiting: []
}>()

// 任一席位宽限截止时间变化时同步刷新本地时钟，避免沿用上一轮定时器旧读数。
const graceDeadlineSignal = computed(() => props.snapshot.seats.reduce(
  (total, seat) => total + (seat.graceDeadlineTs ?? 0),
  0,
))
const { serverNow } = useServerCountdown(graceDeadlineSignal)
const seats = computed(() => Array.from(
  { length: props.snapshot.maxPlayers },
  (_, index) => props.snapshot.seats.find((seat) => seat.seatNo === index),
))
const mySeat = computed(() => props.snapshot.seats.find((seat) => seat.actorId === props.actorId))
const host = computed(() => props.snapshot.hostActorId === props.actorId)
const waiting = computed(() => ['WAITING', 'READY'].includes(props.snapshot.state))

function graceSeconds(deadline: number | null) {
  const seconds = Math.max(0, Math.ceil(((deadline ?? serverNow.value) - serverNow.value) / 1000))
  // 心跳下行延迟会让估算的服务端时钟偏慢，按当前房态宽限上限钳制首帧显示。
  const limit = GRACE_LIMIT_SECONDS[props.snapshot.state]
  return limit === undefined ? seconds : Math.min(seconds, limit)
}
</script>

<template>
  <section class="seat-section" aria-label="座位与房间控制">
    <div class="seat-heading">
      <h2>玩家座位</h2>
      <span class="tabular-numbers">{{ snapshot.seats.length }}/{{ snapshot.maxPlayers }}</span>
    </div>

    <ol class="seats">
      <li v-for="(seat, index) in seats" :key="index" class="seat">
        <span class="seat-number tabular-numbers">{{ index + 1 }}</span>
        <template v-if="seat">
          <PlayerAvatar :code="seat.avatarCode" :size="32" />
          <span class="nickname" :title="seat.nickname">
            {{ seat.nickname }}<small v-if="seat.actorId === actorId">（你）</small>
          </span>
          <span
            v-if="seat.actorId === snapshot.hostActorId"
            class="host"
            aria-label="房主"
            title="房主"
          >
            <Crown :size="17" aria-hidden="true" />
          </span>
          <span v-if="seat.connectionStatus === 'OFFLINE_GRACE'" class="tag warning tabular-numbers">
            重连中 {{ graceSeconds(seat.graceDeadlineTs) }}s
          </span>
          <span v-else-if="seat.eliminated" class="tag">已出局</span>
          <span v-else-if="seat.actorId === snapshot.hostActorId || !waiting" class="tag success">在线</span>
          <span v-else class="tag" :class="{ success: seat.ready }">{{ seat.ready ? '已准备' : '未准备' }}</span>
        </template>
        <template v-else>
          <CircleUserRound
            :size="32"
            stroke-width="1.3"
            class="empty-avatar"
            aria-hidden="true"
          />
          <span class="empty-seat">空座位</span>
        </template>
      </li>
    </ol>

    <div v-if="host && waiting" class="room-controls">
      <NButton secondary :disabled="disabled" @click="$emit('edit')">修改规则</NButton>
      <NButton
        type="primary"
        :disabled="disabled || snapshot.state !== 'READY'"
        :title="snapshot.state === 'READY' ? undefined : '等待人数达到要求且所有玩家就绪'"
        @click="$emit('start')"
      >
        开始游戏
      </NButton>
    </div>
    <NButton
      v-else-if="waiting && mySeat"
      type="primary"
      block
      class="ready-button"
      :secondary="mySeat.ready"
      :disabled="disabled"
      @click="$emit('ready', !mySeat.ready)"
    >
      {{ mySeat.ready ? '取消准备' : '准备' }}
    </NButton>
    <NButton
      v-else-if="host && snapshot.state === 'SETTLING'"
      :disabled="disabled"
      block
      type="primary"
      @click="$emit('returnWaiting')"
    >
      返回等待
    </NButton>
    <p v-if="!mySeat" class="spectating">你正在观战</p>
    <details class="spectator-list">
      <summary>观战席 <span class="tabular-numbers">{{ snapshot.spectators.length }}/6</span></summary>
      <ul v-if="snapshot.spectators.length">
        <li v-for="spectator in snapshot.spectators" :key="spectator.actorId">
          <PlayerAvatar :code="spectator.avatarCode" :size="26" />
          {{ spectator.nickname }}
        </li>
      </ul>
      <p v-else>当前没有观战玩家</p>
    </details>

    <p v-if="snapshot.isPrivate" class="private-note">
      <LockKeyhole :size="15" aria-hidden="true" /> 私有房
    </p>
  </section>
</template>

<style scoped>
.seat-section,
.seats {
  display: grid;
  gap: var(--space-2);
}

.seat-heading,
.seat,
.room-controls,
.private-note {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.seat-heading {
  justify-content: space-between;
}

.seat-heading span,
.empty-seat,
.private-note,
.spectator-list {
  color: var(--text-secondary);
}

.seats,
.spectator-list ul {
  margin: 0;
  padding: 0;
  list-style: none;
}

.seat {
  min-height: 44px;
  padding: 4px 6px;
  background: var(--bg-muted);
  border-radius: var(--radius-control);
}

.seat-number {
  width: 13px;
  flex: none;
  color: var(--text-secondary);
  font-size: 12px;
  text-align: center;
}

.nickname {
  min-width: 0;
  overflow: hidden;
  margin-right: auto;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.nickname small {
  color: var(--text-secondary);
  font-weight: 400;
}

.host {
  display: inline-flex;
  flex: none;
  color: #a16207;
}

.tag {
  flex: none;
  padding: 2px 6px;
  color: var(--text-secondary);
  background: var(--bg-surface);
  border-radius: 9999px;
  font-size: 11px;
}

.tag.success {
  color: #166534;
  background: var(--status-success-soft);
}

.tag.warning {
  color: #854d0e;
  background: var(--status-warning-soft);
}

.empty-avatar {
  flex: none;
  color: #64748b;
}

.room-controls .n-button {
  flex: 1;
}

.room-controls .n-button,
.ready-button,
.spectator-list summary {
  min-height: 44px;
}

.spectator-list summary {
  align-content: center;
  cursor: pointer;
}

.spectator-list li {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin-block: var(--space-1);
  overflow-wrap: anywhere;
}

.spectating {
  padding: 6px 10px;
  color: #075985;
  background: var(--channel-spectator-soft);
  border-radius: var(--radius-control);
}
</style>
