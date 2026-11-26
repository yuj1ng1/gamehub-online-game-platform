<script setup lang="ts">
import { Bomb, Crosshair, Flag, Maximize, ShieldCheck, Timer } from '@lucide/vue'
import { NButton } from 'naive-ui'
import { computed, nextTick, ref } from 'vue'

import type {
  MineCell,
  MinesweeperCommand,
  MinesweeperProgress,
  MinesweeperSnapshot,
  Point,
} from '../../ws/gameProtocol'
import { useMinefieldGestures } from './useMinefieldGestures'

const props = defineProps<{
  snapshot: MinesweeperSnapshot
  actorId: string
  disabled: boolean
  serverNow: number
  remainingSeconds: number
  send: (command: MinesweeperCommand) => string | null
}>()

const viewport = ref<HTMLElement | null>(null)
const focusedCell = ref<Point>([0, 0])
const mode = ref<'REVEAL' | 'TOGGLE_FLAG'>('REVEAL')
let resetPress: { id: number; point: Point } | null = null
const board = computed(() => props.snapshot.myBoard)
const mine = computed(() => props.snapshot.progress.find((player) => player.actorId === props.actorId))
const freezeMs = computed(() => remainingFreeze(mine.value))
const canAct = computed(() => !props.disabled && props.remainingSeconds > 0 && !!board.value && !!mine.value
  && mine.value.status !== 'FINISHED' && mine.value.status !== 'DNF' && freezeMs.value === 0)

const gestures = useMinefieldGestures(
  viewport,
  ([x, y]) => canAct.value && mode.value === 'REVEAL' && board.value?.cells[y][x].state === 'HIDDEN',
  activate,
)

const cellLabels: Record<MineCell['state'], string> = {
  HIDDEN: '未知格',
  FLAGGED: '已插旗',
  REVEALED_SAFE: '安全格',
  EXPLODED_LOCKED: '爆雷锁定',
}

function remainingFreeze(player?: MinesweeperProgress) {
  return Math.min(3000, Math.max(0, (player?.freezeUntilTs ?? props.serverNow) - props.serverNow))
}

function statusText(player: MinesweeperProgress) {
  if (player.status === 'FINISHED') {
    return '已完赛 ' + (player.elapsedMs / 1000).toFixed(1) + ' s'
  }
  if (player.status === 'DNF') {
    return '未完赛（DNF）'
  }
  const ms = remainingFreeze(player)
  return ms > 0 ? '冻结 ' + (ms / 1000).toFixed(1) + ' s' : '竞速中'
}

function canChord(
  x: number,
  y: number,
  number: number,
) {
  const grid = board.value?.cells
  if (!grid || number < 1) {
    return false
  }
  let marked = 0
  let hidden = 0
  for (let ny = Math.max(0, y - 1); ny <= Math.min(grid.length - 1, y + 1); ny++) {
    for (let nx = Math.max(0, x - 1); nx <= Math.min(grid[ny].length - 1, x + 1); nx++) {
      const state = grid[ny][nx].state
      if (state === 'FLAGGED' || state === 'EXPLODED_LOCKED') {
        marked++
      } else if (state === 'HIDDEN') {
        hidden++
      }
    }
  }
  return marked === number && hidden > 0
}

function activate([x, y]: Point, flag: boolean) {
  const cell = board.value?.cells[y][x]
  if (!canAct.value || !cell || cell.state === 'EXPLODED_LOCKED') {
    return
  }
  let cmd: MinesweeperCommand['cmd']
  if (flag) {
    if (cell.state !== 'HIDDEN' && cell.state !== 'FLAGGED') {
      return
    }
    cmd = 'TOGGLE_FLAG'
  } else if (cell.state === 'REVEALED_SAFE') {
    if (!canChord(x, y, cell.number ?? 0)) {
      return
    }
    cmd = 'CHORD'
  } else {
    cmd = mode.value
    if (cmd === 'REVEAL' && cell.state === 'FLAGGED') {
      return
    }
  }
  focusedCell.value = [x, y]
  props.send({
    cmd,
    x,
    y,
  })
}

function moveFocus(event: KeyboardEvent) {
  const delta: Record<string, Point> = {
    ArrowUp: [0, -1],
    ArrowDown: [0, 1],
    ArrowLeft: [-1, 0],
    ArrowRight: [1, 0],
  }
  const move = delta[event.key]
  if (!move) {
    return
  }
  event.preventDefault()
  const [x, y] = focusedCell.value
  focusedCell.value = [
    Math.max(0, Math.min(props.snapshot.cols - 1, x + move[0])),
    Math.max(0, Math.min(props.snapshot.rows - 1, y + move[1])),
  ]
  void nextTick(() => viewport.value?.querySelector<HTMLButtonElement>('button[tabindex="0"]')?.focus())
}

function beginReset(event: PointerEvent) {
  if (event.pointerType !== 'mouse' && event.isPrimary) {
    resetPress = { id: event.pointerId, point: [event.clientX, event.clientY] }
  }
}

function endReset(event: PointerEvent) {
  const press = resetPress
  resetPress = null
  if (press?.id === event.pointerId
      && Math.hypot(event.clientX - press.point[0], event.clientY - press.point[1]) <= 8) {
    // 拖动或捏合结束后浏览器可能抑制合成 click，触屏短按可直接恢复视野。
    gestures.reset()
  }
}
</script>

<template>
  <div class="minesweeper-stage tabular-numbers">
    <div class="race-scores" aria-label="竞速进度">
      <div v-for="player in snapshot.progress" :key="player.actorId" class="race-racer">
        <div class="racer-heading">
          <strong>{{ snapshot.playerNames[player.actorId] }}</strong>
          <span>{{ player.progressPct.toFixed(1) }}%</span>
        </div>
        <progress :value="player.progressPct" max="100" :aria-label="snapshot.playerNames[player.actorId] + ' 的进度'" />
        <div class="racer-metrics">
          <span>剩余雷 {{ player.remainingMines }}</span>
          <span>踩雷 {{ player.mineHits }}/5</span>
        </div>
        <small :data-status="player.status">{{ statusText(player) }}</small>
      </div>
    </div>

    <p v-if="snapshot.sprint" class="sprint" role="status">
      <Timer :size="18" aria-hidden="true" />
      终局冲刺 · 剩余 {{ Math.min(60, remainingSeconds) }} s
    </p>

    <template v-if="board">
      <div class="mine-toolbar">
        <span><Crosshair :size="15" aria-hidden="true" /> 绿色描边为安全起手格</span>
        <NButton
          secondary
          aria-label="重置 1:1 视野"
          @pointerdown="beginReset"
          @pointerup="endReset"
          @pointercancel="resetPress = null"
          @click="gestures.reset"
        >
          <template #icon><Maximize :size="16" aria-hidden="true" /></template>
          1:1 重置
        </NButton>
      </div>
      <div
        ref="viewport"
        class="board-viewport"
        aria-label="我的扫雷盘面"
        @pointerdown="gestures.pointerDown"
        @pointermove="gestures.pointerMove"
        @pointerup="gestures.pointerEnd($event)"
        @pointercancel="gestures.pointerEnd($event, true)"
        @lostpointercapture="gestures.pointerEnd($event, true)"
        @click.capture="gestures.suppressGestureClick"
        @keydown="moveFocus"
      >
        <div
          class="mine-board"
          :style="{ '--columns': snapshot.cols, transform: gestures.transform.value }"
        >
          <template v-for="(row, y) in board.cells" :key="y">
            <button
              v-for="(cell, x) in row"
              :key="x"
              type="button"
              class="mine-cell"
              :class="{ 'start-cell': x === board.startX && y === board.startY && cell.state === 'HIDDEN' }"
              :data-state="cell.state"
              :data-number="cell.number"
              :data-mine-x="x"
              :data-mine-y="y"
              :tabindex="focusedCell[0] === x && focusedCell[1] === y ? 0 : -1"
              :aria-label="`第 ${y + 1} 行第 ${x + 1} 列 · ${cellLabels[cell.state]}${cell.number ?? ''}`"
              :aria-disabled="!canAct || cell.state === 'EXPLODED_LOCKED'"
              @click="activate([x, y], false)"
              @contextmenu.prevent="activate([x, y], true)"
            >
              <Flag v-if="cell.state === 'FLAGGED'" aria-hidden="true" />
              <Bomb v-else-if="cell.state === 'EXPLODED_LOCKED'" aria-hidden="true" />
              <span v-else-if="cell.number">{{ cell.number }}</span>
            </button>
          </template>
        </div>
        <div v-if="freezeMs > 0" class="freeze-layer" role="status">
          <Bomb :size="25" aria-hidden="true" />
          <strong>踩雷冷却中 {{ (freezeMs / 1000).toFixed(1) }} s</strong>
          <span>每次踩雷计 15 秒罚时</span>
        </div>
      </div>

      <div class="mine-modes" role="group" aria-label="扫雷操作模式">
        <NButton
          :type="mode === 'REVEAL' ? 'primary' : 'default'"
          :aria-pressed="mode === 'REVEAL'"
          @click="mode = 'REVEAL'"
        >
          <template #icon><Crosshair :size="17" aria-hidden="true" /></template>
          翻开模式
        </NButton>
        <NButton
          :type="mode === 'TOGGLE_FLAG' ? 'warning' : 'default'"
          :aria-pressed="mode === 'TOGGLE_FLAG'"
          @click="mode = 'TOGGLE_FLAG'"
        >
          <template #icon><Flag :size="17" aria-hidden="true" /></template>
          插旗模式
        </NButton>
      </div>
      <p v-if="board.firstRevealProtectionAvailable" class="board-hint">
        <ShieldCheck :size="16" aria-hidden="true" />
        首次翻开若踩雷，将自动插旗免罚。
      </p>
    </template>

    <p v-else class="watch-race" role="status">观战中 · 可查看所有选手的公开竞速进度。</p>
  </div>
</template>

<style scoped>
.minesweeper-stage,
.race-scores {
  display: grid;
  align-content: start;
  gap: var(--space-3);
  min-width: 0;
}

.race-scores {
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 132px), 1fr));
}

.race-racer {
  display: grid;
  min-width: 0;
  gap: 3px;
  padding: var(--space-2);
  background: var(--game-surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-control);
}

.racer-heading,
.racer-metrics,
.mine-toolbar,
.mine-toolbar span,
.board-hint,
.sprint {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.racer-heading,
.racer-metrics,
.mine-toolbar {
  justify-content: space-between;
}

.racer-heading strong {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.racer-metrics,
.board-hint,
.mine-toolbar {
  color: var(--text-secondary);
  font-size: 12px;
}

.race-racer progress {
  width: 100%;
  height: 7px;
  accent-color: #0e7490;
}

.race-racer small[data-status='DNF'],
.race-racer small[data-status='FROZEN'] {
  color: #9f2424;
}

.sprint {
  padding: var(--space-2) var(--space-3);
  color: #991b1b;
  background: var(--status-danger-soft);
  border-radius: var(--radius-control);
  font-weight: 650;
}

.board-viewport {
  position: relative;
  isolation: isolate;
  overflow: hidden;
  width: 100%;
  max-width: 520px;
  aspect-ratio: 1;
  justify-self: center;
  background: #e2e8f0;
  border-radius: var(--radius-control);
  touch-action: none;
  user-select: none;
  -webkit-touch-callout: none;
}

.mine-board {
  display: grid;
  width: 100%;
  height: 100%;
  grid-template-columns: repeat(var(--columns), minmax(0, 1fr));
  grid-auto-rows: minmax(0, 1fr);
  transform-origin: 0 0;
}

.mine-cell {
  display: grid;
  min-width: 0;
  min-height: 0;
  place-items: center;
  padding: 0;
  color: #334155;
  background: #dbe4ed;
  border: 1px solid #adbccc;
  box-shadow: inset 1px 1px #f1f5f9;
  font: inherit;
  font-weight: 750;
  cursor: pointer;
}

.mine-cell:focus-visible {
  outline-offset: -2px;
  z-index: 1;
}

.mine-cell.start-cell {
  border: 2px solid #15803d;
  background: #dcfce7;
}

.mine-cell[data-state='FLAGGED'] {
  color: #9a3412;
  background: #ffedd5;
}

.mine-cell[data-state='REVEALED_SAFE'] {
  background: #f8fafc;
  box-shadow: inset 0 1px 2px rgb(15 23 42 / 9%);
}

.mine-cell[data-state='EXPLODED_LOCKED'] {
  color: #fff;
  background: #991b1b;
  box-shadow: none;
  cursor: default;
}

.mine-cell svg {
  width: min(70%, 23px);
  height: auto;
}

.mine-cell[data-number='1'] { color: #1d4ed8; }
.mine-cell[data-number='2'] { color: #166534; }
.mine-cell[data-number='3'] { color: #b91c1c; }
.mine-cell[data-number='4'] { color: #1e1b4b; }
.mine-cell[data-number='5'] { color: #78350f; }
.mine-cell[data-number='6'] { color: #115e59; }
.mine-cell[data-number='7'] { color: #111827; }
.mine-cell[data-number='8'] { color: #475569; }

.freeze-layer {
  position: absolute;
  inset: 0;
  display: grid;
  place-content: center;
  justify-items: center;
  gap: 4px;
  color: #7f1d1d;
  background: rgb(254 226 226 / 87%);
}

.freeze-layer strong {
  font-size: clamp(19px, 4vw, 25px);
}

.mine-modes {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-2);
  width: 100%;
  max-width: 520px;
  justify-self: center;
}

.mine-toolbar button,
.mine-modes button {
  min-height: 44px;
}

.board-hint,
.watch-race {
  justify-content: center;
  text-align: center;
}

.watch-race {
  padding: var(--space-4);
  background: var(--game-surface);
  border-radius: var(--radius-control);
}

@media (max-width: 767.98px) {
  .race-scores {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: var(--space-2);
  }

  .mine-cell {
    font-size: 12px;
  }
}
</style>
