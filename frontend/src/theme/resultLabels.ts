import type { MatchOutcome } from '../ws/gameProtocol'

export const outcomeLabels: Record<MatchOutcome, string> = {
  WIN: '获胜',
  LOSE: '惜败',
  DRAW: '平局',
  DNF: '未完赛',
}

export function formatRaceTime(ms: number | null | undefined) {
  return ms == null ? '—' : (ms / 1000).toFixed(3) + ' s'
}

export function formatBusinessTime(time: string | null) {
  if (!time) {
    return '—'
  }
  return time.startsWith('9999-') ? '永久' : time.replace('T', ' ').slice(0, 16)
}
