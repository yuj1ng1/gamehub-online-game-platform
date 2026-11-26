import { computed, toValue } from 'vue'
import type { MaybeRefOrGetter } from 'vue'

import type { Seat } from '../ws/protocol'
import { useServerCountdown } from './useServerCountdown'

interface GraceCountdown {
  deadline: number | null
  seconds: number
}

/** 为同一房间的座位列表和迷你头像提供按服务端时钟校准的宽限秒数。 */
export function useSeatGraceCountdown(
  seats: MaybeRefOrGetter<readonly Seat[] | undefined>,
  graceLimits: MaybeRefOrGetter<Readonly<Record<string, number>>>,
) {
  // 宽限截止时间变化时同步刷新时钟，避免首帧沿用上一次定时器读数。
  const graceDeadlineSignal = computed(() => toValue(seats)?.reduce(
    (total, seat) => total + (seat.graceDeadlineTs ?? 0),
    0,
  ))
  const { serverNow } = useServerCountdown(graceDeadlineSignal)

  const countdowns = computed<Record<string, GraceCountdown>>((previous) => {
    const now = serverNow.value
    const limits = toValue(graceLimits)
    const current: Record<string, GraceCountdown> = {}

    for (const seat of toValue(seats) ?? []) {
      if (seat.connectionStatus !== 'OFFLINE_GRACE') {
        continue
      }
      const deadline = seat.graceDeadlineTs
      const remaining = Math.max(0, Math.ceil(((deadline ?? now) - now) / 1000))
      const last = previous?.[seat.actorId]
      // 权威帧限制首帧读数，同一次宽限还要防止心跳校时使读数回升。
      const limit = limits[seat.actorId] ?? remaining
      const previousLimit = last?.deadline === deadline ? last.seconds : limit
      current[seat.actorId] = { deadline, seconds: Math.min(remaining, limit, previousLimit) }
    }
    return current
  })

  return (actorId: string) => countdowns.value[actorId]?.seconds ?? 0
}
