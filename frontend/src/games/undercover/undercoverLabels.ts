import type { UndercoverFaction, UndercoverPhase } from '../../ws/gameProtocol'

export const factionLabels: Record<UndercoverFaction, string> = {
  CIVILIAN: '平民',
  UNDERCOVER: '卧底',
  BLANK: '白板',
}

export const phaseLabels: Record<UndercoverPhase, string> = {
  READING_WORD: '看词',
  SPEAKING: '轮流发言',
  VOTING: '投票',
  PK_SPEAKING: 'PK 辩解',
  PK_VOTING: 'PK 投票',
  FINISHED: '对局结束',
}

export const phaseSeconds: Record<UndercoverPhase, number> = {
  READING_WORD: 10,
  SPEAKING: 45,
  VOTING: 20,
  PK_SPEAKING: 25,
  PK_VOTING: 15,
  FINISHED: 0,
}
