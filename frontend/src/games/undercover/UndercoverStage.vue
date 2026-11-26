<script setup lang="ts">
import { Check, Mic, Radio, Send } from '@lucide/vue'
import { NButton } from 'naive-ui'
import { computed, ref, watch } from 'vue'

import PlayerAvatar from '../../components/identity/PlayerAvatar.vue'
import { useVisualViewport } from '../../composables/useVisualViewport'
import type { UndercoverCommand, UndercoverPlayer, UndercoverSnapshot } from '../../ws/gameProtocol'
import RoleCard from './RoleCard.vue'
import VotePkPanel from './VotePkPanel.vue'
import { factionLabels, phaseLabels, phaseSeconds } from './undercoverLabels'

const props = defineProps<{
  snapshot: UndercoverSnapshot
  actorId: string
  disabled: boolean
  remainingMs: number
  syncVersion: number
  send: (command: UndercoverCommand) => string | null
}>()

const stage = computed(() => props.snapshot.stage)
const me = computed(() => stage.value.players.find((player) => player.actorId === props.actorId))
const speaker = computed(() => stage.value.players.find((player) => player.seatNo === stage.value.currentSpeakerSeat))
const speaking = computed(() => stage.value.phase === 'SPEAKING' || stage.value.phase === 'PK_SPEAKING')
const myTurn = computed(() => !!me.value?.alive && speaking.value && speaker.value?.actorId === props.actorId)
const voting = computed(() => stage.value.phase === 'VOTING' || stage.value.phase === 'PK_VOTING')
const canVote = computed(() => stage.value.eligibleVoterActorIds.includes(props.actorId) && !me.value?.voted)
const selectedVote = ref<string | null>(null)
const draft = ref('')
const input = ref<HTMLInputElement | null>(null)
const focused = ref(false)
const { keyboardHeight } = useVisualViewport(focused)
const speechLength = computed(() => Array.from(draft.value.trim()).length)
const displayedSeconds = computed(() => Math.min(
  phaseSeconds[stage.value.phase],
  Math.ceil(props.remainingMs / 1000),
))
const ringProgress = computed(() => {
  const fullMs = phaseSeconds[stage.value.phase] * 1000
  return fullMs > 0 ? Math.min(100, props.remainingMs / fullMs * 100) + '%' : '0%'
})

watch(() => stage.value.phaseEpoch, () => {
  selectedVote.value = null
  draft.value = ''
  if (!myTurn.value) {
    input.value?.blur()
  }
})
watch(keyboardHeight, (height) => {
  if (height) {
    // 以可视视口变化为准，键盘弹出后把当前发言输入移回可见区域。
    input.value?.scrollIntoView({ block: 'center' })
  }
}, { flush: 'post' })

function selectable(player: UndercoverPlayer) {
  return (voting.value && canVote.value && player.alive && player.actorId !== props.actorId
    && (stage.value.phase !== 'PK_VOTING' || stage.value.pkCandidateActorIds.includes(player.actorId)))
}

function speak() {
  if (myTurn.value && !props.disabled && props.remainingMs > 0 && speechLength.value >= 1 && speechLength.value <= 60) {
    props.send({ cmd: 'SUBMIT_SPEECH', content: draft.value })
  }
}

function vote(targetActorId: string | null) {
  if (canVote.value && !props.disabled && props.remainingMs > 0) {
    props.send({ cmd: 'SUBMIT_VOTE', targetActorId })
  }
}
</script>

<template>
  <div class="undercover-stage">
    <p v-if="me && !me.alive && stage.phase !== 'FINISHED'" class="spectator-banner" role="status">
      <Radio :size="17" aria-hidden="true" />
      您已出局，聊天已切换至旁观隔离频道。
    </p>
    <RoleCard
      :key="syncVersion"
      :my-word="snapshot.myWord"
      :has-word="stage.phase === 'FINISHED' ? undefined : snapshot.hasWord"
      :status-hint="stage.phase === 'FINISHED' ? undefined : snapshot.statusHint"
    />

    <header class="phase-heading">
      <h2>第 {{ stage.roundNo }} 轮 · {{ phaseLabels[stage.phase] }}</h2>
      <span v-if="stage.deadlineTs !== null" class="tabular-numbers">{{ displayedSeconds }} s</span>
    </header>

    <div class="deduction-seats" aria-label="推理席位">
      <component
        :is="selectable(player) ? 'button' : 'article'"
        v-for="player in stage.players"
        :key="player.actorId"
        :type="selectable(player) ? 'button' : undefined"
        :aria-pressed="selectable(player) ? selectedVote === player.actorId : undefined"
        :disabled="selectable(player) && (disabled || remainingMs <= 0) ? true : undefined"
        class="deduction-seat"
        :class="{
          speaking: speaker?.actorId === player.actorId,
          eliminated: !player.alive,
          selected: selectedVote === player.actorId && selectable(player),
          candidate: stage.pkCandidateActorIds.includes(player.actorId),
        }"
        @click="selectable(player) && (selectedVote = player.actorId)"
      >
        <span
          class="seat-portrait"
          :style="speaker?.actorId === player.actorId ? { '--turn-progress': ringProgress } : undefined"
        >
          <PlayerAvatar :code="player.avatarCode" :size="31" />
        </span>
        <span class="seat-identity">
          <strong :title="player.nickname">{{ player.nickname }}</strong>
          <small>
            <span>{{ player.seatNo + 1 }} 号</span>
            <span v-if="player.eliminatedRole" class="eliminated-badge">
              出局 · {{ factionLabels[player.eliminatedRole] }}
            </span>
            <template v-else-if="speaker?.actorId === player.actorId">
              <Mic :size="13" aria-hidden="true" /> 发言中
            </template>
            <template v-else-if="player.voted"><Check :size="13" aria-hidden="true" /> 已投票</template>
            <span v-else>{{ player.actorId === actorId ? '本人' : '在场' }}</span>
          </small>
        </span>
        <span v-if="player.pkSpeech || player.speech" class="speech">{{ player.pkSpeech || player.speech }}</span>
      </component>
    </div>

    <form v-if="speaking && me?.alive" class="speech-form" @submit.prevent="speak">
      <input
        ref="input"
        v-model="draft"
        class="form-control"
        aria-label="发言内容"
        :placeholder="myTurn ? '描述你的线索（1～60 字）' : '等待 ' + ((speaker?.seatNo ?? 0) + 1) + ' 号发言'"
        :disabled="!myTurn || disabled || remainingMs <= 0"
        :aria-invalid="speechLength > 60"
        @focus="focused = true"
        @blur="focused = false"
      />
      <small v-if="myTurn" class="tabular-numbers">{{ speechLength }}/60</small>
      <NButton
        attr-type="submit"
        type="primary"
        aria-label="提交发言"
        :disabled="!myTurn || disabled || remainingMs <= 0 || speechLength < 1 || speechLength > 60"
      >
        <Send :size="17" aria-hidden="true" />
      </NButton>
    </form>

    <VotePkPanel
      v-model:selected="selectedVote"
      :stage="stage"
      :actor-id="actorId"
      :disabled="disabled || remainingMs <= 0"
      @vote="vote"
    />
  </div>
</template>

<style scoped>
.undercover-stage,
.deduction-seats {
  display: grid;
  align-content: start;
  min-width: 0;
  gap: var(--space-3);
}

.deduction-seats {
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 170px), 1fr));
}

.phase-heading,
.speech-form,
.spectator-banner,
.seat-identity small {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.phase-heading {
  justify-content: space-between;
}

.phase-heading h2 {
  font-size: 16px;
}

.spectator-banner {
  padding: var(--space-2) var(--space-3);
  color: #075985;
  background: var(--channel-spectator-soft);
  border-radius: var(--radius-control);
}

.spectator-banner svg {
  flex: none;
}

.deduction-seat {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  align-items: center;
  gap: var(--space-2);
  min-height: 68px;
  padding: var(--space-2);
  color: var(--text-primary);
  background: var(--bg-surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-control);
  font: inherit;
  text-align: start;
}

button.deduction-seat {
  cursor: pointer;
  border-color: #c9a9e2;
}

button.deduction-seat:not(:disabled):hover,
.deduction-seat.selected,
.deduction-seat.speaking {
  border-color: #7943a8;
  box-shadow: inset 0 0 0 1px #7943a8;
}

.deduction-seat.candidate,
.deduction-seat.speaking {
  background: #faf4fe;
}

.deduction-seat.eliminated {
  color: var(--text-secondary);
  background: var(--bg-muted);
}

.seat-portrait {
  display: grid;
  width: 39px;
  height: 39px;
  place-items: center;
  border-radius: 50%;
  background: conic-gradient(#7943a8 var(--turn-progress, 0%), #ede5f6 0);
}

.seat-identity {
  display: grid;
  gap: 3px;
  min-width: 0;
}

.seat-identity strong {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.seat-identity small,
.speech {
  color: var(--text-secondary);
}

.seat-identity small {
  flex-wrap: wrap;
  gap: 2px 5px;
}

.eliminated-badge {
  padding-inline: 4px;
  background: #ece7f4;
  border-radius: 4px;
}

.speech {
  grid-column: 1 / -1;
  font-size: 13px;
  overflow-wrap: anywhere;
}

.speech-form input {
  min-width: 0;
  scroll-margin-block: 20px 88px;
}

.speech-form button {
  min-width: 44px;
  min-height: 44px;
}

@media (max-width: 767.98px) {
  .deduction-seats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: var(--space-2);
  }
}
</style>
