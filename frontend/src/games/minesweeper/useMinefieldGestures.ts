import { computed, onUnmounted, ref } from 'vue'
import type { Ref } from 'vue'

import type { Point } from '../../ws/gameProtocol'

interface Drag {
  origin: Point
  pan: Point
  cell: Point | null
}

interface Pinch {
  distance: number
  zoom: number
  anchor: Point
}

/**
 * 管理雷区的触屏长按、拖动及缩放。收到容器与点击回调后返回指针处理器和变换样式，
 * 组件卸载时取消尚未执行的长按。
 */
export function useMinefieldGestures(
  viewport: Ref<HTMLElement | null>,
  canHold: (point: Point) => boolean,
  activate: (point: Point, hold: boolean) => void,
) {
  const zoom = ref(1)
  const pan = ref<Point>([0, 0])
  const pointers = new Map<number, Point>()
  let drag: Drag | null = null
  let pinch: Pinch | null = null
  let holdTimer: number | undefined
  let suppressUntil = 0

  const transform = computed(() => `translate(${pan.value[0]}px, ${pan.value[1]}px) scale(${zoom.value})`)

  function cancelHold() {
    window.clearTimeout(holdTimer)
  }

  function reset() {
    zoom.value = 1
    pan.value = [0, 0]
  }

  function updatePan(x: number, y: number) {
    const size = viewport.value?.clientWidth ?? 0
    const limit = size * (1 - zoom.value)
    pan.value = [
      Math.min(0, Math.max(limit, x)),
      Math.min(0, Math.max(limit, y)),
    ]
  }

  function pinchShape() {
    const [first, second] = pointers.values()
    return {
      x: (first[0] + second[0]) / 2,
      y: (first[1] + second[1]) / 2,
      distance: Math.max(1, Math.hypot(first[0] - second[0], first[1] - second[1])),
    }
  }

  function startPinch() {
    const { x, y, distance } = pinchShape()
    drag = null
    pinch = {
      distance,
      zoom: zoom.value,
      anchor: [(x - pan.value[0]) / zoom.value, (y - pan.value[1]) / zoom.value],
    }
  }

  function position(event: PointerEvent): Point {
    const box = viewport.value?.getBoundingClientRect()
    return [event.clientX - (box?.left ?? 0), event.clientY - (box?.top ?? 0)]
  }

  function pointerDown(event: PointerEvent) {
    if (event.pointerType === 'mouse') {
      suppressUntil = 0
      return
    }
    if (!viewport.value) {
      return
    }

    event.preventDefault()
    const current = position(event)
    pointers.set(event.pointerId, current)
    viewport.value.setPointerCapture(event.pointerId)
    cancelHold()
    if (pointers.size > 1) {
      startPinch()
      return
    }

    const cell = (event.target as Element).closest<HTMLElement>('[data-mine-x][data-mine-y]')
    const point: Point | null = cell ? [Number(cell.dataset.mineX), Number(cell.dataset.mineY)] : null
    drag = {
      origin: current,
      pan: pan.value,
      cell: point,
    }
    if (point && canHold(point)) {
      holdTimer = window.setTimeout(() => {
        if (!drag?.cell || !canHold(drag.cell)) {
          return
        }
        // 长按成功后消费本次点击，松手时不会再发送 REVEAL。
        drag.cell = null
        activate(point, true)
        navigator.vibrate?.(25)
      }, 250)
    }
  }

  function pointerMove(event: PointerEvent) {
    if (!pointers.has(event.pointerId)) {
      return
    }

    const current = position(event)
    pointers.set(event.pointerId, current)
    if (pinch && pointers.size >= 2) {
      const { x, y, distance } = pinchShape()
      zoom.value = Math.min(2.5, Math.max(1, pinch.zoom * distance / pinch.distance))
      updatePan(x - pinch.anchor[0] * zoom.value, y - pinch.anchor[1] * zoom.value)
      return
    }

    if (!drag) {
      return
    }
    const dx = current[0] - drag.origin[0]
    const dy = current[1] - drag.origin[1]
    if (Math.hypot(dx, dy) > 8) {
      cancelHold()
      drag.cell = null
    }
    if (drag.cell === null) {
      updatePan(drag.pan[0] + dx, drag.pan[1] + dy)
    }
  }

  function pointerEnd(event: PointerEvent, cancelled = false) {
    if (!pointers.has(event.pointerId)) {
      return
    }
    if (!cancelled) {
      pointerMove(event)
    }
    const point = drag?.cell
    pointers.delete(event.pointerId)
    cancelHold()
    suppressUntil = performance.now() + 450
    if (pointers.size >= 2) {
      startPinch()
      return
    }

    pinch = null
    if (pointers.size === 1) {
      // 捏合松开一指后仅允许继续平移，剩余手指松开不得变成点击。
      drag = {
        origin: pointers.values().next().value!,
        pan: pan.value,
        cell: null,
      }
    } else {
      drag = null
      if (!cancelled && point) {
        activate(point, false)
      }
    }
  }

  function suppressGestureClick(event: MouseEvent) {
    if (event.detail !== 0 && performance.now() < suppressUntil) {
      event.preventDefault()
      event.stopPropagation()
    }
  }

  onUnmounted(cancelHold)

  return {
    transform,
    reset,
    pointerDown,
    pointerMove,
    pointerEnd,
    suppressGestureClick,
  }
}
