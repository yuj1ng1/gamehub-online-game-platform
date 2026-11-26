import { computed, onMounted, onUnmounted, ref, toValue, watch } from 'vue'
import type { MaybeRefOrGetter } from 'vue'

import { useWsStore } from '../stores/ws'

/**
 * 接收 Unix 毫秒截止时刻，返回校准后的服务端时间与剩余毫秒。
 * 组件卸载时清理自己的刷新定时器。
 */
export function useServerCountdown(deadlineTs?: MaybeRefOrGetter<number | null | undefined>) {
  const ws = useWsStore()
  const localNow = ref(Date.now())
  let timer: number | undefined

  function refreshNow() {
    localNow.value = Date.now()
  }

  // 截止时刻可能在两次刷新之间变化，首帧要用当前时间计算剩余时长。
  watch(
    () => toValue(deadlineTs),
    refreshNow,
    { flush: 'sync' },
  )
  onMounted(() => {
    timer = window.setInterval(refreshNow, 250)
  })
  onUnmounted(() => window.clearInterval(timer))

  const serverNow = computed(() => localNow.value + ws.clockOffsetMs)
  const remainingMs = computed(() => Math.max(0, (toValue(deadlineTs) ?? serverNow.value) - serverNow.value))
  return { serverNow, remainingMs }
}
