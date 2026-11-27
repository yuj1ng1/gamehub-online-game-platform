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
// 预留外层双层立体木框与内嵌阴影槽宽度，落子拾取与五连高亮统一复用该比例。
const INSET = 0.078
const STEP = (1 - 2 * INSET) / (SIZE - 1)
const STARS: Point[] = [[3, 3], [11, 3], [7, 7], [3, 11], [11, 11]]
const surface = ref<HTMLCanvasElement | null>(null)
const aim = ref<Point | null>(null)
const hover = ref<Point | null>(null)
let boardCache: HTMLCanvasElement | null = null
let cachedPixels = 0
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
  boardCache = null
})

watch([() => props.snapshot.board, () => props.snapshot.lastMove, aim, hover], queuePaint)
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

/** 离屏渲染立体暖木外框、内嵌阴影槽、柔和木纹肌理与网格星位，避免悬停预览重算底板。 */
function ensureBoardCache(pixels: number, cssSize: number) {
  if (boardCache && cachedPixels === pixels) {
    return boardCache
  }
  const layer = boardCache ?? document.createElement('canvas')
  layer.width = pixels
  layer.height = pixels
  const ctx = layer.getContext('2d')
  if (!ctx) {
    return null
  }

  const scale = pixels / cssSize
  ctx.setTransform(scale, 0, 0, scale, 0, 0)

  // 1. 外层厚实暖木斜切外框
  const outerRim = ctx.createLinearGradient(0, 0, cssSize, cssSize)
  outerRim.addColorStop(0, '#9E6A38')
  outerRim.addColorStop(0.5, '#7E4F25')
  outerRim.addColorStop(1, '#5F3918')
  ctx.fillStyle = outerRim
  ctx.fillRect(0, 0, cssSize, cssSize)

  const rimWidth = Math.max(8, cssSize * 0.028)
  // 外框左上受光斜面与右下暗部斜面
  ctx.fillStyle = 'rgb(255 236 204 / 18%)'
  ctx.beginPath()
  ctx.moveTo(0, 0)
  ctx.lineTo(cssSize, 0)
  ctx.lineTo(cssSize - rimWidth, rimWidth)
  ctx.lineTo(rimWidth, rimWidth)
  ctx.lineTo(rimWidth, cssSize - rimWidth)
  ctx.lineTo(0, cssSize)
  ctx.closePath()
  ctx.fill()

  ctx.fillStyle = 'rgb(32 16 6 / 26%)'
  ctx.beginPath()
  ctx.moveTo(cssSize, 0)
  ctx.lineTo(cssSize, cssSize)
  ctx.lineTo(0, cssSize)
  ctx.lineTo(rimWidth, cssSize - rimWidth)
  ctx.lineTo(cssSize - rimWidth, cssSize - rimWidth)
  ctx.lineTo(cssSize - rimWidth, rimWidth)
  ctx.closePath()
  ctx.fill()

  // 2. 微内嵌阴影凹槽（Inset Groove）
  const groove = Math.max(2, cssSize * 0.0055)
  const deckX = rimWidth + groove
  const deckSize = cssSize - deckX * 2
  ctx.fillStyle = '#3E240E'
  ctx.fillRect(rimWidth, rimWidth, cssSize - rimWidth * 2, cssSize - rimWidth * 2)

  // 3. 柔和温暖木纹内盘底色
  const wood = ctx.createLinearGradient(deckX, deckX, deckX + deckSize, deckX + deckSize)
  wood.addColorStop(0, '#EED09D')
  wood.addColorStop(0.48, '#E6C084')
  wood.addColorStop(1, '#DCB171')
  ctx.fillStyle = wood
  ctx.fillRect(deckX, deckX, deckSize, deckSize)

  // 细腻低对比度天然木纹曲线，不干扰棋子与网格辨识
  ctx.save()
  ctx.beginPath()
  ctx.rect(deckX, deckX, deckSize, deckSize)
  ctx.clip()
  const grainLines = 38
  for (let i = 0; i < grainLines; i += 1) {
    const baseY = deckX + (i + 0.5) * (deckSize / grainLines)
    const amplitude = cssSize * (0.003 + (i % 3) * 0.0014)
    const phase = i * 0.85
    ctx.strokeStyle = i % 2 === 0 ? 'rgb(142 92 42 / 5.5%)' : 'rgb(255 244 222 / 8%)'
    ctx.lineWidth = Math.max(1, cssSize * (i % 4 === 0 ? 0.0035 : 0.002))
    ctx.beginPath()
    for (let step = 0; step <= 24; step += 1) {
      const gx = deckX + (step / 24) * deckSize
      const gy = baseY + Math.sin((step / 24) * Math.PI * 2.2 + phase) * amplitude
      if (step === 0) {
        ctx.moveTo(gx, gy)
      } else {
        ctx.lineTo(gx, gy)
      }
    }
    ctx.stroke()
  }
  // 盘面四周微内阴影与内缘受光细线
  ctx.strokeStyle = 'rgb(72 42 16 / 28%)'
  ctx.lineWidth = 1.5
  ctx.strokeRect(deckX + 0.75, deckX + 0.75, deckSize - 1.5, deckSize - 1.5)
  ctx.strokeStyle = 'rgb(255 245 225 / 35%)'
  ctx.lineWidth = 1
  ctx.strokeRect(deckX + 2, deckX + 2, deckSize - 4, deckSize - 4)
  ctx.restore()

  // 4. 棋盘网格线（内部细实线 + 外框线加粗 + 外围传统细护线）
  const toPixel = (index: number) => ratio(index) * cssSize
  const start = toPixel(0)
  const end = toPixel(SIZE - 1)
  const gridSpan = end - start

  const guardOffset = Math.max(3, cssSize * 0.007)
  ctx.strokeStyle = 'rgb(83 54 28 / 42%)'
  ctx.lineWidth = Math.max(0.9, cssSize * 0.0016)
  ctx.strokeRect(
    start - guardOffset,
    start - guardOffset,
    gridSpan + guardOffset * 2,
    gridSpan + guardOffset * 2,
  )

  ctx.strokeStyle = '#4B331C'
  ctx.lineWidth = Math.max(1, cssSize * 0.0021)
  ctx.beginPath()
  for (let i = 1; i < SIZE - 1; i += 1) {
    const coordinate = toPixel(i)
    ctx.moveTo(start, coordinate)
    ctx.lineTo(end, coordinate)
    ctx.moveTo(coordinate, start)
    ctx.lineTo(coordinate, end)
  }
  ctx.stroke()

  ctx.strokeStyle = '#3E2813'
  ctx.lineWidth = Math.max(1.8, cssSize * 0.004)
  ctx.strokeRect(start, start, gridSpan, gridSpan)

  // 5. 饱满五枚标准星位点
  const starRadius = Math.max(3, cssSize * 0.0084)
  STARS.forEach(([x, y]) => dot(ctx, toPixel(x), toPixel(y), starRadius, '#3E2813'))

  boardCache = layer
  cachedPixels = pixels
  return layer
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

  const baseLayer = ensureBoardCache(pixels, cssSize)
  context.setTransform(1, 0, 0, 1, 0, 0)
  if (baseLayer) {
    context.drawImage(baseLayer, 0, 0)
  }

  const scale = pixels / cssSize
  context.setTransform(scale, 0, 0, scale, 0, 0)
  const toPixel = (index: number) => ratio(index) * cssSize

  const radius = cssSize * STEP * 0.465
  props.snapshot.board.forEach((column, x) => column.forEach((cell, y) => {
    if (cell) {
      stone(
        context,
        toPixel(x),
        toPixel(y),
        radius,
        cell === 1 ? 'BLACK' : 'WHITE',
      )
    }
  }))

  const last = props.snapshot.lastMove
  if (last) {
    const lx = toPixel(last.x)
    const ly = toPixel(last.y)
    const markerRadius = Math.max(3, radius * 0.27)
    dot(
      context,
      lx,
      ly,
      markerRadius + 1.4,
      last.color === 'BLACK' ? 'rgb(255 255 255 / 90%)' : 'rgb(127 29 29 / 28%)',
    )
    dot(context, lx, ly, markerRadius, '#DC2626')
  }

  if (hover.value && props.canPlace && props.snapshot.currentTurnColor) {
    context.save()
    context.globalAlpha = 0.46
    stone(
      context,
      toPixel(hover.value[0]),
      toPixel(hover.value[1]),
      radius,
      props.snapshot.currentTurnColor,
    )
    context.restore()
  }

  if (aim.value && props.canPlace) {
    const [x, y] = aim.value.map(toPixel)
    const extent = radius * 1.08
    context.lineWidth = 2.2
    context.strokeStyle = '#B91C1C'
    context.beginPath()
    context.moveTo(x - extent, y)
    context.lineTo(x + extent, y)
    context.moveTo(x, y - extent)
    context.lineTo(x, y + extent)
    context.stroke()
    dot(context, x, y, Math.max(2.2, radius * 0.16), '#DC2626')
  }
}

function dot(
  context: CanvasRenderingContext2D,
  x: number,
  y: number,
  radius: number,
  fill: string | CanvasGradient,
) {
  context.beginPath()
  context.arc(x, y, radius, 0, Math.PI * 2)
  context.fillStyle = fill
  context.fill()
}

function stone(
  context: CanvasRenderingContext2D,
  x: number,
  y: number,
  radius: number,
  color: StoneColor,
) {
  const light = context.createRadialGradient(
    x - radius * 0.32,
    y - radius * 0.36,
    radius * 0.06,
    x,
    y,
    radius,
  )
  if (color === 'BLACK') {
    light.addColorStop(0, '#6E727C')
    light.addColorStop(0.36, '#2D3036')
    light.addColorStop(1, '#101114')
  } else {
    light.addColorStop(0, '#FFFFFF')
    light.addColorStop(0.55, '#F5F1E8')
    light.addColorStop(1, '#CFC7BA')
  }

  context.shadowColor = 'rgb(50 28 12 / 34%)'
  context.shadowOffsetX = Math.max(0.6, radius * 0.06)
  context.shadowOffsetY = Math.max(1.2, radius * 0.15)
  context.shadowBlur = radius * 0.32
  dot(context, x, y, radius, light)
  context.shadowColor = 'transparent'
  context.shadowOffsetX = 0
  context.shadowOffsetY = 0
  context.shadowBlur = 0

  // 顶部柔和高光晕与细微棋子轮廓边，增强立体温润感
  const specular = context.createRadialGradient(
    x - radius * 0.34,
    y - radius * 0.36,
    0,
    x - radius * 0.34,
    y - radius * 0.36,
    radius * 0.42,
  )
  specular.addColorStop(0, color === 'BLACK' ? 'rgb(255 255 255 / 26%)' : 'rgb(255 255 255 / 72%)')
  specular.addColorStop(1, 'rgb(255 255 255 / 0%)')
  dot(context, x - radius * 0.06, y - radius * 0.06, radius * 0.9, specular)

  context.beginPath()
  context.arc(x, y, radius - 0.4, 0, Math.PI * 2)
  context.lineWidth = 0.8
  context.strokeStyle = color === 'BLACK' ? 'rgb(255 255 255 / 10%)' : 'rgb(88 67 45 / 26%)'
  context.stroke()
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
  width: min(100%, 660px, calc(100dvh - 230px));
  min-width: min(100%, 320px);
  justify-self: center;
  gap: var(--space-2);
}

.board-frame {
  position: relative;
  border: 2px solid #5B3617;
  border-radius: 10px;
  box-shadow:
    0 10px 24px rgb(68 39 15 / 18%),
    0 2px 6px rgb(68 39 15 / 12%);
}

.board {
  display: block;
  width: 100%;
  aspect-ratio: 1;
  border-radius: 8px;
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
  width: 5.8%;
  aspect-ratio: 1;
  border: 2.5px solid #FFD15C;
  border-radius: 50%;
  box-shadow: 0 0 8px #FFEBA9;
  pointer-events: none;
  transform: translate(-50%, -50%);
  animation: winning 400ms ease-in-out infinite;
}

@keyframes winning {
  0%, 100% { opacity: .62; }
  50% { opacity: 1; }
}

@media (max-width: 767.98px) {
  .board-area {
    width: min(100%, calc(100svh - 240px));
  }
}

@media (prefers-reduced-motion: reduce) {
  .winning-ring { animation: none; }
}
</style>
