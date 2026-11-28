<script setup lang="ts">
import { ArrowRight, CircleUserRound, Crown, Eye, LockKeyhole, Plus } from '@lucide/vue'
import { NButton } from 'naive-ui'
import { computed } from 'vue'

import type { RoomSnapshot } from '../../ws/protocol'
import PlayerAvatar from '../identity/PlayerAvatar.vue'

const props = defineProps<{
  snapshot: RoomSnapshot
  actorId: string
  disabled: boolean
  canInvite?: boolean
  graceSeconds: (actorId: string) => number
}>()

defineEmits<{
  start: []
  edit: []
  ready: [value: boolean]
  returnWaiting: []
  invite: []
  switchRole: [mode: 'join' | 'spectate']
}>()

const seats = computed(() => Array.from(
  { length: props.snapshot.maxPlayers },
  (_, index) => props.snapshot.seats.find((seat) => seat.seatNo === index),
))
const mySeat = computed(() => props.snapshot.seats.find((seat) => seat.actorId === props.actorId))
const host = computed(() => props.snapshot.hostActorId === props.actorId)
const waiting = computed(() => ['WAITING', 'READY'].includes(props.snapshot.state))
const canJoinSeat = computed(() => (
  !mySeat.value
  && waiting.value
  && props.snapshot.seats.length < props.snapshot.maxPlayers
))
const canOfferSpectate = computed(() => (
  Boolean(mySeat.value)
  && props.snapshot.state !== 'PLAYING'
  && props.snapshot.allowSpectate
  && props.snapshot.spectators.length < 6
))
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
            重连中 {{ graceSeconds(seat.actorId) }}s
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
          <NButton
            v-if="canInvite"
            size="small"
            quaternary
            type="primary"
            :disabled="disabled"
            @click="$emit('invite')"
          >
            <template #icon><Plus :size="15" aria-hidden="true" /></template>
            邀请好友
          </NButton>
          <NButton
            v-else-if="canJoinSeat"
            size="small"
            quaternary
            type="primary"
            :disabled="disabled"
            @click="$emit('switchRole', 'join')"
          >
            <template #icon><ArrowRight :size="15" aria-hidden="true" /></template>
            入座
          </NButton>
          <span v-else class="empty-seat">空座位</span>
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

    <span
      v-if="canOfferSpectate"
      class="switch-spectate-wrap"
      :title="snapshot.seats.length <= 1 ? '房内至少需保留 1 名在座玩家' : undefined"
    >
      <NButton
        secondary
        block
        class="switch-spectate-btn"
        :disabled="disabled || snapshot.seats.length <= 1"
        @click="$emit('switchRole', 'spectate')"
      >
        <template #icon><Eye :size="16" aria-hidden="true" /></template>
        转为观战
      </NButton>
    </span>

    <div v-if="!mySeat" class="spectating-box">
      <p class="spectating">你正在观战</p>
      <NButton
        v-if="canJoinSeat"
        type="primary"
        block
        class="ready-button"
        :disabled="disabled"
        @click="$emit('switchRole', 'join')"
      >
        <template #icon><ArrowRight :size="17" aria-hidden="true" /></template>
        加入对战席
      </NButton>
    </div>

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
.seats,
.spectating-box {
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
.switch-spectate-btn,
.spectator-list summary {
  min-height: 44px;
}

.switch-spectate-wrap {
  display: block;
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
