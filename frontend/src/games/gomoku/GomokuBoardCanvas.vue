<script setup lang="ts">
import { Crosshair } from '@lucide/vue'
import { NButton } from 'naive-ui'
import { onMounted, onUnmounted, ref, watch } from 'vue'

import type { GomokuSnapshot, Point, StoneColor } from '../../ws/gameProtocol'

const props = defineProps<{
  snapshot: GomokuSnapshot
  mobile: boolean
  canPlace: boolean
}>()
const emit = defineEmits<{ place: [point: Point] }>()

const SIZE = 15
const INSET = 0.065
const STEP = (1 - 2 * INSET) / (SIZE - 1)
const STARS: Point[] = [[3, 3], [11, 3], [7, 7], [3, 11], [11, 11]]
const surface = ref<HTMLCanvasElement | null>(null)
const aim = ref<Point | null>(null)
const hover = ref<Point | null>(null)
let observer: ResizeObserver | undefined
let frame = 0

onMounted(() => {
  observer = new ResizeObserver(queuePaint)
  if (surface.value) {
    observer.observe(surface.value)
  }
  window.addEventListener('resize', queuePaint)
  queuePaint()
})
onUnmounted(() => {
  observer?.disconnect()
  window.removeEventListener('resize', queuePaint)
  window.cancelAnimationFrame(frame)
})

watch([() => props.snapshot.board, aim, hover], queuePaint)
watch([() => props.canPlace, () => props.mobile], () => {
  aim.value = null
  hover.value = null
})

function queuePaint() {
  if (!frame) {
    frame = window.requestAnimationFrame(paint)
  }
}

function ratio(index: number) {
  return INSET + index * STEP
}

function paint() {
  frame = 0
  const canvas = surface.value
  const context = canvas?.getContext('2d')
  if (!canvas || !context) {
    return
  }
  const cssSize = canvas.getBoundingClientRect().width
  if (!cssSize) {
    return
  }

  const pixels = Math.round(cssSize * window.devicePixelRatio)
  if (canvas.width !== pixels || canvas.height !== pixels) {
    canvas.width = pixels
    canvas.height = pixels
  }
  const scale = pixels / cssSize
  context.setTransform(scale, 0, 0, scale, 0, 0)
  context.fillStyle = '#E8C48B'
  context.fillRect(0, 0, cssSize, cssSize)

  const toPixel = (index: number) => ratio(index) * cssSize
  const start = toPixel(0)
  const end = toPixel(SIZE - 1)
  context.strokeStyle = '#594027'
  context.lineWidth = 1
  context.beginPath()
  for (let i = 0; i < SIZE; i += 1) {
    const coordinate = toPixel(i)
    context.moveTo(start, coordinate)
    context.lineTo(end, coordinate)
    context.moveTo(coordinate, start)
    context.lineTo(coordinate, end)
  }
  context.stroke()
  STARS.forEach(([x, y]) => dot(context, toPixel(x), toPixel(y), cssSize * 0.007, '#594027'))

  const radius = cssSize * STEP * 0.46
  props.snapshot.board.forEach((column, x) => column.forEach((cell, y) => {
    if (cell) {
      stone(context, toPixel(x), toPixel(y), radius, cell === 1 ? 'BLACK' : 'WHITE')
    }
  }))
  const last = props.snapshot.lastMove
  if (last) {
    dot(context, toPixel(last.x), toPixel(last.y), Math.max(2.4, radius * 0.24), '#DC2626')
  }
  if (hover.value && props.canPlace && props.snapshot.currentTurnColor) {
    context.globalAlpha = 0.42
    stone(
      context,
      toPixel(hover.value[0]),
      toPixel(hover.value[1]),
      radius,
      props.snapshot.currentTurnColor,
    )
    context.globalAlpha = 1
  }
  if (aim.value && props.canPlace) {
    const [x, y] = aim.value.map(toPixel)
    const extent = radius * 1.05
    context.lineWidth = 2
    context.strokeStyle = '#B91C1C'
    context.beginPath()
    context.moveTo(x - extent, y)
    context.lineTo(x + extent, y)
    context.moveTo(x, y - extent)
    context.lineTo(x, y + extent)
    context.stroke()
  }
}

function dot(context: CanvasRenderingContext2D, x: number, y: number, radius: number, fill: string | CanvasGradient) {
  context.beginPath()
  context.arc(x, y, radius, 0, Math.PI * 2)
  context.fillStyle = fill
  context.fill()
}

function stone(context: CanvasRenderingContext2D, x: number, y: number, radius: number, color: StoneColor) {
  const light = context.createRadialGradient(x - radius * 0.3, y - radius * 0.35, 0, x, y, radius)
  light.addColorStop(0, color === 'BLACK' ? '#54545A' : '#FFFFFF')
  light.addColorStop(1, color === 'BLACK' ? '#171719' : '#DED9D2')
  context.shadowColor = 'rgb(60 35 21 / 28%)'
  context.shadowOffsetY = Math.max(1, radius * 0.13)
  context.shadowBlur = radius * 0.3
  dot(context, x, y, radius, light)
  context.shadowColor = 'transparent'
}

function coordinate(event: MouseEvent): Point | null {
  const rect = surface.value?.getBoundingClientRect()
  if (!rect?.width || !props.canPlace) {
    return null
  }
  const x = Math.round(((event.clientX - rect.left) / rect.width - INSET) / STEP)
  const y = Math.round(((event.clientY - rect.top) / rect.height - INSET) / STEP)
  return props.snapshot.board[x]?.[y] === 0 ? [x, y] : null
}

function preview(event: PointerEvent) {
  if (!props.mobile && event.pointerType === 'mouse') {
    hover.value = coordinate(event)
  }
}

function select(event: MouseEvent) {
  const point = coordinate(event)
  if (!point) {
    return
  }
  if (!props.mobile || (aim.value?.[0] === point[0] && aim.value[1] === point[1])) {
    place(point)
  } else {
    // 首触只瞄准，点到邻格时可微调。第二次确认才发给服务器。
    aim.value = point
  }
}

function place(point: Point | null) {
  if (point && props.canPlace && props.snapshot.board[point[0]]?.[point[1]] === 0) {
    emit('place', point)
    aim.value = null
    hover.value = null
  }
}

function keyboard(event: KeyboardEvent) {
  if (!props.canPlace) {
    return
  }
  const [x, y] = aim.value ?? [7, 7]
  const moves: Record<string, Point> = {
    ArrowLeft: [Math.max(0, x - 1), y],
    ArrowRight: [Math.min(SIZE - 1, x + 1), y],
    ArrowUp: [x, Math.max(0, y - 1)],
    ArrowDown: [x, Math.min(SIZE - 1, y + 1)],
  }
  if (moves[event.key]) {
    event.preventDefault()
    aim.value = moves[event.key]
  } else if (event.key === 'Enter' || event.key === ' ') {
    event.preventDefault()
    place(aim.value)
  }
}
</script>

<template>
  <div class="board-area">
    <div class="board-frame">
      <canvas
        ref="surface"
        class="board"
        :class="{ interactive: canPlace }"
        :tabindex="canPlace ? 0 : -1"
        aria-label="15 乘 15 五子棋棋盘，可用方向键瞄准，回车落子"
        @pointermove="preview"
        @pointerleave="hover = null"
        @click="select"
        @keydown="keyboard"
      />
      <span
        v-for="[x, y] in snapshot.winningLine"
        :key="x + '-' + y"
        class="winning-ring"
        :style="{ left: (ratio(x) * 100) + '%', top: (ratio(y) * 100) + '%' }"
        aria-hidden="true"
      />
    </div>
    <NButton
      v-if="mobile"
      class="confirm-place"
      type="primary"
      block
      :disabled="!aim || !canPlace"
      @click="place(aim)"
    >
      <template #icon><Crosshair :size="18" aria-hidden="true" /></template>
      确认落子
    </NButton>
  </div>
</template>

<style scoped>
.board-area {
  display: grid;
  width: min(100%, 560px);
  justify-self: center;
  gap: var(--space-2);
}

.board-frame {
  position: relative;
  border: 1px solid #AC793F;
  border-radius: var(--radius-control);
  box-shadow: 0 3px 10px rgb(82 51 25 / 11%);
}

.board {
  display: block;
  width: 100%;
  aspect-ratio: 1;
  border-radius: inherit;
  touch-action: manipulation;
}

.interactive {
  cursor: crosshair;
}

.confirm-place {
  min-height: 48px;
}

.winning-ring {
  position: absolute;
  width: 6%;
  aspect-ratio: 1;
  border: 2px solid #FFD15C;
  border-radius: 50%;
  box-shadow: 0 0 6px #FFEBA9;
  pointer-events: none;
  transform: translate(-50%, -50%);
  animation: winning 400ms ease-in-out infinite;
}

@keyframes winning {
  0%, 100% { opacity: .62; }
  50% { opacity: 1; }
}

@media (prefers-reduced-motion: reduce) {
  .winning-ring { animation: none; }
}
</style>
