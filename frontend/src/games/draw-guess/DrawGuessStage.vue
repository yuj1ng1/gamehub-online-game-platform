<script setup lang="ts">
import { Check, Clock3, Pencil } from '@lucide/vue'
import { NButton } from 'naive-ui'
import { computed, ref } from 'vue'

import { useServerCountdown } from '../../composables/useServerCountdown'
import type { Brush, DrawGuessCommand, DrawGuessSnapshot } from '../../ws/gameProtocol'
import BrushPaletteBar from './BrushPaletteBar.vue'
import DrawCanvas from './DrawCanvas.vue'
import GuessHintBar from './GuessHintBar.vue'

const props = defineProps<{
  snapshot: DrawGuessSnapshot
  actorId: string
  syncVersion: number
  disabled: boolean
  send: (command: DrawGuessCommand) => string | null
}>()

const canvas = ref<InstanceType<typeof DrawCanvas> | null>(null)
const brush = ref<Brush>({ tool: 'PEN', widthLevel: 'M', color: '#000000' })
const { remainingMs } = useServerCountdown(() => props.snapshot.deadlineTs)
const seconds = computed(() => Math.ceil(remainingMs.value / 1000))
const drawer = computed(() => props.snapshot.drawerActorId === props.actorId)
const showTools = computed(() => drawer.value && props.snapshot.phase === 'DRAWING')
const canAct = computed(() => drawer.value && !props.disabled && remainingMs.value > 0)
const syncKey = computed(() => [
  props.snapshot.matchNo,
  props.snapshot.roundNo,
  props.snapshot.subRoundNo,
  props.syncVersion,
].join('/'))
const drawerName = computed(() => props.snapshot.drawerActorId
  ? props.snapshot.playerNames[props.snapshot.drawerActorId]
  : null)

function editCanvas(cmd: 'UNDO_STROKE' | 'CLEAR_CANVAS') {
  if (canAct.value) {
    canvas.value?.flushAndRelease()
    props.send({ cmd })
  }
}
</script>

<template>
  <div class="draw-stage">
    <GuessHintBar :snapshot="snapshot" :actor-id="actorId" />

    <div class="paper">
      <DrawCanvas
        ref="canvas"
        :strokes="snapshot.strokeStack"
        :total-received-points="snapshot.totalReceivedPoints"
        :last-stroke-id="snapshot.lastStrokeId"
        :enabled="showTools && canAct"
        :brush="brush"
        :sync-key="syncKey"
        :send="send"
      />

      <div v-if="snapshot.phase === 'PICKING_WORD'" class="phase-layer">
        <section class="phase-card" :aria-label="drawer ? '选择作画词' : '等待画手选词'">
          <div class="phase-heading">
            <Pencil :size="18" aria-hidden="true" />
            <strong>{{ drawer ? '选一个词开始作画' : drawerName + ' 正在选词' }}</strong>
            <span class="tabular-numbers">{{ seconds }}s</span>
          </div>
          <progress :value="Math.min(10000, remainingMs)" max="10000" aria-label="选词剩余时间" />
          <div v-if="drawer && snapshot.candidateWords" class="word-options">
            <NButton
              v-for="(word, index) in snapshot.candidateWords"
              :key="word"
              secondary
              type="primary"
              :disabled="!canAct"
              @click="send({ cmd: 'DRAW_PICK_WORD', index })"
            >
              {{ word }}
            </NButton>
          </div>
          <p v-if="drawer" class="phase-note">10 秒内未选择将使用第一个词。</p>
        </section>
      </div>

      <div v-else-if="snapshot.phase === 'SUB_SETTLING'" class="phase-layer">
        <section class="phase-card" aria-label="本轮得分">
          <div class="phase-heading">
            <Check :size="18" aria-hidden="true" />
            <strong>{{ snapshot.selectedWord ? '谜底 ' + snapshot.selectedWord : '画手离线，本轮结束' }}</strong>
            <span class="tabular-numbers">{{ seconds }}s</span>
          </div>
          <ul class="round-scores">
            <li v-for="(gain, id) in snapshot.roundScores" :key="id">
              <span :title="snapshot.playerNames[id]">{{ snapshot.playerNames[id] }}</span>
              <strong>+{{ gain }}</strong>
            </li>
          </ul>
        </section>
      </div>

      <div v-else-if="snapshot.phase === 'WAITING_FOR_PLAYERS'" class="phase-layer">
        <section class="phase-card" role="status">
          <div class="phase-heading">
            <Clock3 :size="18" aria-hidden="true" />
            <strong>等待玩家重连</strong>
            <span class="tabular-numbers">{{ seconds }}s</span>
          </div>
          <p class="phase-note">至少两名在座玩家在线后继续作画。</p>
        </section>
      </div>
    </div>

    <BrushPaletteBar
      v-if="showTools"
      v-model="brush"
      :points="snapshot.totalReceivedPoints"
      :can-undo="snapshot.strokeStack.length > 0"
      :disabled="!canAct"
      @undo="editCanvas('UNDO_STROKE')"
      @clear="editCanvas('CLEAR_CANVAS')"
    />
    <ul class="total-scores" aria-label="本局累计得分">
      <li v-for="(name, id) in snapshot.playerNames" :key="id" :class="{ guessed: snapshot.guessedActorIds.includes(id) }">
        <span :title="name">{{ name }}</span>
        <Check v-if="snapshot.guessedActorIds.includes(id)" :size="15" aria-label="已猜中" />
        <strong class="tabular-numbers">{{ snapshot.scores[id] ?? 0 }} 分</strong>
      </li>
    </ul>
  </div>
</template>

<style scoped>
.draw-stage {
  display: grid;
  width: min(100%, 690px);
  justify-self: center;
  align-content: start;
  gap: var(--space-2);
  min-width: 0;
}

.paper {
  position: relative;
  overflow: hidden;
  border: 1px solid var(--border-strong);
  border-radius: var(--radius-control);
}

.phase-layer {
  position: absolute;
  inset: 0;
  display: grid;
  place-items: center;
  padding: var(--space-2);
  background: rgb(241 245 249 / 76%);
  backdrop-filter: blur(3px);
}

.phase-card {
  width: min(100%, 420px);
  max-height: 100%;
  overflow: auto;
  display: grid;
  gap: var(--space-2);
  padding: clamp(8px, 3vw, 20px);
  background: var(--bg-surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-card);
  box-shadow: 0 4px 18px rgb(15 23 42 / 10%);
}

.phase-heading,
.round-scores li,
.total-scores li {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.phase-heading svg {
  flex: none;
  color: var(--game-accent);
}

.phase-heading strong {
  overflow-wrap: anywhere;
}

.phase-heading span {
  flex: none;
  margin-left: auto;
  color: var(--text-secondary);
}

.phase-card progress {
  width: 100%;
  height: 7px;
  accent-color: var(--game-accent);
}

.word-options {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--space-2);
}

.word-options .n-button {
  min-height: 49px;
  padding: 6px 4px;
}

.word-options :deep(.n-button__content) {
  white-space: normal;
  overflow-wrap: anywhere;
}

.phase-note {
  font-size: 12px;
  color: var(--text-secondary);
}

.round-scores,
.total-scores {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--space-2);
  margin: 0;
  padding: 0;
  list-style: none;
}

.round-scores li,
.total-scores li {
  padding: 4px 8px;
  font-size: 13px;
  background: var(--bg-muted);
  border-radius: var(--radius-control);
}

.round-scores li span,
.total-scores li span {
  overflow: hidden;
  margin-right: auto;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.round-scores li strong,
.total-scores li strong {
  white-space: nowrap;
}

.round-scores li strong,
.total-scores .guessed {
  color: #166534;
  background: var(--status-success-soft);
}

@media (max-width: 767.98px) {
  .round-scores,
  .total-scores {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
