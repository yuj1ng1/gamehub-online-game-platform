<script setup lang="ts">
import { useMessage } from 'naive-ui'
import { onMounted, onUnmounted, ref, watch } from 'vue'

import { useWsStore } from '../../stores/ws'
import { brushWidths } from '../../ws/gameProtocol'
import type { Brush, DrawGuessCommand, DrawStroke, Point } from '../../ws/gameProtocol'

const props = defineProps<{
  strokes: DrawStroke[]
  totalReceivedPoints: number
  lastStrokeId: number
  enabled: boolean
  brush: Brush
  syncKey: string
  send: (command: DrawGuessCommand) => string | null
}>()

const MAX_POINTS = 8000
const FLUSH_INTERVAL_MS = 40
const surface = ref<HTMLCanvasElement | null>(null)
const ws = useWsStore()
const toast = useMessage()
const inflight = new Map<string, DrawStroke>()
let buffered: DrawStroke[] = []
let active: { pointerId: number; brush: Brush; id: number; last: Point | null } | null = null
let nextStrokeId = 0
let submittedPoints = 0
let frame = 0
let flushTimer: number | undefined
let observer: ResizeObserver | undefined
let cache: HTMLCanvasElement
let cachedStrokes: DrawStroke[] | null = null

const unsubscribe = ws.subscribe((reply) => {
  const batch = reply.reqId ? inflight.get(reply.reqId) : undefined
  if (!batch || !reply.reqId) {
    return
  }
  if (reply.type === 'ERROR_ACK') {
    toast.warning(reply.msg)
    const failedId = batch.strokeId
    const kept = buffered.filter((entry) => entry.strokeId !== failedId)
    submittedPoints -= buffered.reduce((size, entry) => size + entry.points.length, 0)
      - kept.reduce((size, entry) => size + entry.points.length, 0)
    buffered = kept
    if (active?.id === failedId) {
      finishPointer(active.pointerId)
    }
  }
  inflight.delete(reply.reqId)
  submittedPoints -= batch.points.length
  queuePaint()
})

onMounted(() => {
  cache = document.createElement('canvas')
  observer = new ResizeObserver(queuePaint)
  if (surface.value) {
    observer.observe(surface.value)
  }
  window.addEventListener('resize', queuePaint)
  queuePaint()
})
onUnmounted(() => {
  observer?.disconnect()
  unsubscribe()
  window.removeEventListener('resize', queuePaint)
  clearLocal()
  window.cancelAnimationFrame(frame)
})
watch(() => props.strokes, queuePaint)
watch(() => props.syncKey, () => {
  clearLocal()
  nextStrokeId = props.lastStrokeId
  queuePaint()
})
watch(() => props.enabled, (enabled) => {
  if (!enabled) {
    clearLocal()
    queuePaint()
  }
})

function clearLocal() {
  if (active) {
    finishPointer(active.pointerId)
  }
  window.clearTimeout(flushTimer)
  flushTimer = undefined
  buffered = []
  inflight.clear()
  submittedPoints = 0
}

function queuePaint() {
  if (!frame) {
    frame = window.requestAnimationFrame(paint)
  }
}

function paint() {
  frame = 0
  const canvas = surface.value
  const context = canvas?.getContext('2d')
  if (!canvas || !context || !cache) {
    return
  }
  const { width, height } = canvas.getBoundingClientRect()
  if (!width || !height) {
    return
  }

  const pixelWidth = Math.round(width * window.devicePixelRatio)
  const pixelHeight = Math.round(height * window.devicePixelRatio)
  if (canvas.width !== pixelWidth || canvas.height !== pixelHeight) {
    canvas.width = cache.width = pixelWidth
    canvas.height = cache.height = pixelHeight
    cachedStrokes = null
  }
  const scaleX = pixelWidth / width
  const scaleY = pixelHeight / height
  const base = cache.getContext('2d')
  if (base && cachedStrokes !== props.strokes) {
    base.setTransform(scaleX, 0, 0, scaleY, 0, 0)
    paintConfirmed(base, width, height)
    cachedStrokes = props.strokes
  }

  context.setTransform(scaleX, 0, 0, scaleY, 0, 0)
  context.drawImage(cache, 0, 0, width, height)
  const tails = new Map<number, Point>()
  for (const draft of [...inflight.values(), ...buffered]) {
    const previous = tails.get(draft.strokeId)
      ?? props.strokes.find((stroke) => stroke.strokeId === draft.strokeId)?.points.at(-1)
    paintStroke(context, draft, width, height, previous)
    const tail = draft.points.at(-1)
    if (tail) {
      tails.set(draft.strokeId, tail)
    }
  }
}

function paintConfirmed(context: CanvasRenderingContext2D, width: number, height: number) {
  const before = cachedStrokes
  const after = props.strokes
  const tail = after.at(-1)
  const oldTail = before?.at(-1)
  // 实时追加只画新线段。撤销、清屏、缩放或重连全量快照时从白底重绘。
  if (before && tail && after.length === before.length + 1
      && before.every((stroke, index) => after[index] === stroke)) {
    paintStroke(context, tail, width, height)
    return
  }
  if (before && oldTail && tail && after.length === before.length && tail.strokeId === oldTail.strokeId
      && tail.points.length > oldTail.points.length && before.slice(0, -1).every((stroke, i) => after[i] === stroke)
      && tail.points[oldTail.points.length - 1] === oldTail.points.at(-1)) {
    paintStroke(
      context,
      { ...tail, points: tail.points.slice(oldTail.points.length) },
      width,
      height,
      oldTail.points.at(-1),
    )
    return
  }
  context.fillStyle = '#FFFFFF'
  context.fillRect(0, 0, width, height)
  after.forEach((stroke) => paintStroke(context, stroke, width, height))
}

function paintStroke(
  context: CanvasRenderingContext2D,
  stroke: DrawStroke,
  width: number,
  height: number,
  previous?: Point,
) {
  const first = previous ?? stroke.points[0]
  if (!first) {
    return
  }
  context.beginPath()
  context.lineWidth = stroke.widthRatio * width
  context.lineCap = 'round'
  context.lineJoin = 'round'
  context.strokeStyle = stroke.color
  context.fillStyle = stroke.color
  if (!previous && stroke.points.length === 1) {
    context.arc(first[0] * width, first[1] * height, context.lineWidth / 2, 0, Math.PI * 2)
    context.fill()
    return
  }
  context.moveTo(first[0] * width, first[1] * height)
  stroke.points.forEach(([x, y]) => context.lineTo(x * width, y * height))
  context.stroke()
}

function start(event: PointerEvent) {
  const canvas = surface.value
  if (!props.enabled || active || event.button !== 0 || !canvas
      || submittedPoints + props.totalReceivedPoints >= MAX_POINTS) {
    return
  }
  canvas.setPointerCapture(event.pointerId)
  nextStrokeId = Math.max(nextStrokeId, props.lastStrokeId) + 1
  const brush = { ...props.brush }
  if (brush.tool === 'ERASER') {
    brush.color = '#FFFFFF'
  }
  active = { id: nextStrokeId, pointerId: event.pointerId, brush, last: null }
  record(event)
}

function record(event: PointerEvent) {
  const rect = surface.value?.getBoundingClientRect()
  if (!props.enabled || !active || active.pointerId !== event.pointerId || !rect?.width || !rect.height
      || submittedPoints + props.totalReceivedPoints >= MAX_POINTS) {
    return
  }
  const round = (value: number) => Math.round(Math.min(1, Math.max(0, value)) * 1000) / 1000
  const point: Point = [
    round((event.clientX - rect.left) / rect.width),
    round((event.clientY - rect.top) / rect.height),
  ]
  if (active.last?.[0] === point[0] && active.last[1] === point[1]) {
    return
  }

  let batch = buffered.at(-1)
  if (batch?.strokeId !== active.id) {
    batch = {
      strokeId: active.id,
      ...active.brush,
      widthRatio: brushWidths[active.brush.widthLevel],
      points: [],
    }
    buffered.push(batch)
  }
  batch.points.push(point)
  active.last = point
  submittedPoints += 1
  flushTimer ??= window.setTimeout(flush, FLUSH_INTERVAL_MS)
  queuePaint()
}

function finishPointer(pointerId: number) {
  if (active?.pointerId !== pointerId) {
    return
  }
  active = null
  if (surface.value?.hasPointerCapture(pointerId)) {
    surface.value.releasePointerCapture(pointerId)
  }
}

function endStroke(event: PointerEvent) {
  record(event)
  finishPointer(event.pointerId)
}

function flush() {
  window.clearTimeout(flushTimer)
  flushTimer = undefined
  for (const batch of buffered) {
    const { strokeId, points, color, tool, widthLevel } = batch
    const reqId = props.send({
      cmd: 'DRAW_STROKE_APPEND',
      strokeId,
      points,
      color,
      tool,
      widthLevel,
    })
    if (reqId) {
      inflight.set(reqId, batch)
    } else {
      submittedPoints -= points.length
    }
  }
  buffered = []
  queuePaint()
}

function flushAndRelease() {
  if (active) {
    finishPointer(active.pointerId)
  }
  flush()
}

defineExpose({ flushAndRelease })
</script>

<template>
  <canvas
    ref="surface"
    class="draw-surface"
    :class="{ drawing: enabled }"
    aria-label="你画我猜 4 比 3 画板"
    @touchstart.prevent
    @pointerdown="start"
    @pointermove="record"
    @pointerup="endStroke"
    @pointercancel="finishPointer($event.pointerId)"
    @lostpointercapture="finishPointer($event.pointerId)"
  />
</template>

<style scoped>
.draw-surface {
  display: block;
  width: 100%;
  aspect-ratio: 4 / 3;
  background: #FFFFFF;
  touch-action: none;
  user-select: none;
}

.drawing {
  cursor: crosshair;
}
</style>
