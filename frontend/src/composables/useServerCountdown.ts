import { computed, onMounted, onUnmounted, ref, toValue } from 'vue'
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

  onMounted(() => {
    timer = window.setInterval(() => {
      localNow.value = Date.now()
    }, 250)
  })
  onUnmounted(() => window.clearInterval(timer))

  const serverNow = computed(() => localNow.value + ws.clockOffsetMs)
  const remainingMs = computed(() => Math.max(0, (toValue(deadlineTs) ?? serverNow.value) - serverNow.value))
  return { serverNow, remainingMs }
}
