import type { MatchOutcome } from '../ws/gameProtocol'
import { requestData } from './http'
import type { GameCode } from './room'

export type BoardType = Exclude<GameCode, 'MINESWEEPER'> | 'MINESWEEPER_BEGINNER' | 'MINESWEEPER_INTERMEDIATE'

export interface StatsCard {
  gameCode: GameCode
  validMatches: number
  winMatches: number
  drawMatches: number
  forfeitMatches: number
  winRate: number
  totalScore: number
  bestBeginnerMs: number | null
  bestIntermediateMs: number | null
}

export interface HistoryPlayer {
  displayNickname: string
  actorType: 'USER' | 'GUEST'
  inGameRole: string
  outcome: MatchOutcome
  rankNo: number
  scoreValue: number
  durationScoreMs: number | null
  mineHits: number | null
  actualFinishMs: number | null
  forfeit: boolean
}

export interface RecentMatch {
  matchNo: string
  gameCode: GameCode
  gameName: string
  roomCode: string
  endTime: string
  endType: 'NORMAL' | 'EARLY_END'
  myOutcome: MatchOutcome
  myRank: number
  myScoreValue: number
  myDurationScoreMs: number | null
  myActualFinishMs: number | null
  myMineHits: number | null
  difficulty: 'BEGINNER' | 'INTERMEDIATE' | null
  participants: HistoryPlayer[]
}

export interface PersonalStats {
  cards: StatsCard[]
  recentMatches: RecentMatch[]
}

export interface Leaderboard {
  boardType: BoardType
  entries: {
    rank: number
    userId: number
    nickname: string
    avatarCode: string
    validMatches: number
    winMatches: number
    metric: number
  }[]
  myRank?: number | null
  myMetric?: number | null
  remaining?: number
}

export function getStats(signal?: AbortSignal) {
  return requestData<PersonalStats>({ url: '/stats/me', signal })
}

export function getLeaderboard(boardType: BoardType, signal?: AbortSignal) {
  return requestData<Leaderboard>({ url: `/leaderboards/${boardType}`, signal })
}
