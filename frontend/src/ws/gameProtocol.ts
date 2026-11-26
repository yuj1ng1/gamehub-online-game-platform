import type { PlayerIdentity } from './protocol'

export type StoneColor = 'BLACK' | 'WHITE'
export type BoardCell = 0 | 1 | 2
export type Point = [x: number, y: number]
export type NegotiationKind = 'UNDO' | 'DRAW'

export interface Move {
  stepNo: number
  color: StoneColor
  x: number
  y: number
}

export interface Negotiation {
  requestId: string
  kind: NegotiationKind
  fromActorId: string
  expireTs: number
}

export interface GomokuSnapshot {
  gameCode: 'GOMOKU'
  matchNo: string
  board: BoardCell[][]
  stepCount: number
  lastMove: Move | null
  blackActorId: string
  whiteActorId: string
  currentTurnColor: StoneColor | null
  turnDeadlineTs: number | null
  stepLimitSec: 30 | 45 | 60
  undoRemain: Record<string, number>
  drawRemain: Record<string, number>
  pendingNegotiation: Negotiation | null
  winningLine: Point[]
}

export const brushWidths = {
  XS: 0.003,
  S: 0.006,
  M: 0.011,
  L: 0.020,
  XL: 0.034,
} as const
export type BrushWidth = keyof typeof brushWidths
export const brushLevels = ['XS', 'S', 'M', 'L', 'XL'] as const satisfies readonly BrushWidth[]

export interface Brush {
  tool: 'PEN' | 'ERASER'
  widthLevel: BrushWidth
  color: string
}

export interface DrawStroke extends Brush {
  strokeId: number
  widthRatio: number
  points: Point[]
}

export type DrawPhase = 'PICKING_WORD' | 'DRAWING' | 'SUB_SETTLING' | 'WAITING_FOR_PLAYERS' | 'FINISHED'

interface DrawSnapshotFields {
  gameCode: 'DRAW_GUESS'
  matchNo: string
  phase: DrawPhase
  roundNo: number
  subRoundNo: number
  maxRounds: number
  playerCount: number
  drawerActorId: string | null
  deadlineTs: number | null
  candidateWords: string[] | null
  selectedWord: string | null
  wordLength: number | null
  hintCategory: string | null
  playerNames: Record<string, string>
  scores: Record<string, number>
  guessedActorIds: string[]
  roundScores: Record<string, number>
  totalReceivedPoints: number
  lastStrokeId: number
}

/** 笔迹全量快照以整数元组传输，增量仍使用归一化坐标和分开的画笔属性。 */
type CompactStroke = [strokeId: number, packedBrush: number, ...packedPoints: number[]]
type DrawGuessWireSnapshot = DrawSnapshotFields & { strokeStack: CompactStroke[] }

export type UndercoverFaction = 'CIVILIAN' | 'UNDERCOVER' | 'BLANK'
export type UndercoverPhase = 'READING_WORD' | 'SPEAKING' | 'VOTING' | 'PK_SPEAKING' | 'PK_VOTING' | 'FINISHED'

export interface UndercoverPlayer extends PlayerIdentity {
  seatNo: number
  alive: boolean
  voted: boolean
  speech: string | null
  pkSpeech: string | null
  /** 仅出局后公开阵营。 */
  eliminatedRole?: UndercoverFaction
}

export interface UndercoverVoteReveal {
  roundNo: number
  pk: boolean
  votes: { voter: string; target: string | null }[]
  voteCounts: Record<string, number>
}

export interface UndercoverTable {
  phase: UndercoverPhase
  deadlineTs: number | null
  phaseEpoch: number
  roundNo: number
  currentSpeakerSeat: number | null
  players: UndercoverPlayer[]
  pkCandidateActorIds: string[]
  eligibleVoterActorIds: string[]
  lastVoteReveal: UndercoverVoteReveal | null
  consecutivePeaceRounds: number
}

/** 场上快照仅含本人底词，旁观快照仅含空词及提示。 */
interface UndercoverWordCard {
  myWord: string
  hasWord?: boolean
  statusHint?: string
}

export interface UndercoverSnapshot extends UndercoverWordCard {
  gameCode: 'UNDERCOVER'
  matchNo: string
  stage: UndercoverTable
}

export type MineCellState = 'HIDDEN' | 'FLAGGED' | 'REVEALED_SAFE' | 'EXPLODED_LOCKED'
export type MinesweeperStatus = 'RACING' | 'FROZEN' | 'FINISHED' | 'DNF'

export interface MineCell {
  state: MineCellState
  /** 仅揭示的安全格有数字。 */
  number?: number
}

export interface MinesweeperProgress {
  actorId: string
  revealedSafeCount: number
  totalSafeCount: number
  progressPct: number
  remainingMines: number
  mineHits: number
  status: MinesweeperStatus
  elapsedMs: number
  freezeUntilTs: number | null
}

export interface MinesweeperSnapshot {
  gameCode: 'MINESWEEPER'
  matchNo: string
  difficulty: 'BEGINNER' | 'INTERMEDIATE'
  rows: number
  cols: number
  deadlineTs: number | null
  sprint: boolean
  playerNames: Record<string, string>
  progress: MinesweeperProgress[]
  /** 观战视角无盘面字段。 */
  myBoard?: {
    startX: number
    startY: number
    firstRevealProtectionAvailable: boolean
    cells: MineCell[][]
  }
}

export interface RacePace {
  actorId: string
  status: 'FINISHED' | 'DNF'
  elapsedMs: number
  actualFinishMs: number | null
  durationScoreMs: number | null
  penaltyMs: number
  mineHits: number
  revealedSafeCount: number
  totalSafeCount: number
  remainingMines: number
  milestones: Partial<Record<25 | 50 | 75 | 100, number>>
  samples: { elapsedMs: number; progressPct: number }[]
  hitTimestampsMs: number[]
}

export type GameWireSnapshot = GomokuSnapshot | DrawGuessWireSnapshot | UndercoverSnapshot | MinesweeperSnapshot
export type DrawGuessSnapshot = DrawSnapshotFields & { strokeStack: DrawStroke[] }
export type GameSnapshot = GomokuSnapshot | DrawGuessSnapshot | UndercoverSnapshot | MinesweeperSnapshot

export type GomokuCommand =
  | { cmd: 'PLACE_STONE'; x: number; y: number }
  | { cmd: 'REQUEST_UNDO' | 'REQUEST_DRAW' | 'SURRENDER' }
  | { cmd: 'RESPOND_NEGOTIATE'; requestId: string; accept: boolean }

export type DrawGuessCommand =
  | { cmd: 'DRAW_PICK_WORD'; index: number }
  | ({ cmd: 'DRAW_STROKE_APPEND'; strokeId: number; points: Point[] } & Partial<Brush>)
  | { cmd: 'UNDO_STROKE' | 'CLEAR_CANVAS' }

export type UndercoverCommand =
  | { cmd: 'SUBMIT_SPEECH'; content: string }
  | { cmd: 'SUBMIT_VOTE'; targetActorId: string | null }

export type MinesweeperCommand = { cmd: 'REVEAL' | 'TOGGLE_FLAG' | 'CHORD'; x: number; y: number }

export type GameCommand = (GomokuCommand | DrawGuessCommand | UndercoverCommand | MinesweeperCommand) & {
  matchNo?: string
  roundNo?: number
  subRoundNo?: number
  phaseEpoch?: number
}

export type GomokuEvent =
  | ({ eventType: 'STONE_PLACED'; nextTurnColor: StoneColor | null; turnDeadlineTs: number | null } & Move)
  | ({ eventType: 'NEGOTIATE_ASK'; remaining: number } & Negotiation)
  | {
    eventType: 'NEGOTIATE_RESULT'
    requestId: string
    kind: NegotiationKind
    accepted: boolean
    rolledBackMove?: Move
    lastMove?: Move | null
    nextTurnColor?: StoneColor
    turnDeadlineTs?: number
  }

interface DrawRound {
  roundNo: number
  subRoundNo: number
  drawerActorId: string
  deadlineTs: number
}

export type DrawGuessEvent =
  | ({ eventType: 'DRAW_ROUND_PICKING' } & DrawRound)
  | { eventType: 'DRAW_CANDIDATE_WORDS'; words: string[]; deadlineTs: number }
  | ({ eventType: 'DRAW_ROUND_STARTED'; wordLength: number; hintCategory: null } & DrawRound)
  | { eventType: 'DRAW_WORD_SELECTED'; selectedWord: string }
  | { eventType: 'DRAW_HINT_REVEALED'; hintCategory: string }
  | ({ eventType: 'DRAW_STROKE_APPEND'; totalReceivedPoints: number } & DrawStroke)
  | { eventType: 'DRAW_STROKE_UNDONE'; strokeId: number }
  | { eventType: 'DRAW_CANVAS_CLEARED' }
  | { eventType: 'DRAW_GUESS_HIT'; scoreGain: number; totalScore: number; rankOrder: number }
  | { eventType: 'DRAW_PLAYER_GUESSED'; actorId: string; nickname: string; rankOrder: number; scoreGain: number }
  | ({
    eventType: 'DRAW_ROUND_SETTLED'
    selectedWord: string | null
    drawerOffline: boolean
    roundScores: Record<string, number>
    scores: Record<string, number>
  } & DrawRound)
  | { eventType: 'DRAW_WAITING_FOR_PLAYERS'; deadlineTs: number }

export type UndercoverEvent =
  | ({ eventType: 'UNDERCOVER_WORD_DEALT' } & UndercoverWordCard)
  | { eventType: 'UNDERCOVER_STAGE_UPDATED'; stage: UndercoverTable }
  | ({ eventType: 'UNDERCOVER_VOTES_REVEALED' } & UndercoverVoteReveal)
  | {
    eventType: 'UNDERCOVER_PLAYER_ELIMINATED'
    actorId: string
    seatNo: number
    role: UndercoverFaction
    forfeit: boolean
    reason: string
  }

export type MinesweeperEvent =
  | {
    /** 格子变化定向发给盘面所有者。 */
    eventType: 'MINESWEEPER_CELLS_CHANGED'
    changedCells: (MineCell & { x: number; y: number })[]
    firstRevealProtectionAvailable: boolean
    protectionTriggered: boolean
    progress: MinesweeperProgress
  }
  | ({ eventType: 'MINESWEEPER_PROGRESS' } & MinesweeperProgress)
  | { eventType: 'MINESWEEPER_FINAL_COUNTDOWN'; deadlineTs: number }

export type GameEvent = GomokuEvent | DrawGuessEvent | UndercoverEvent | MinesweeperEvent

export type MatchOutcome = 'WIN' | 'LOSE' | 'DRAW' | 'DNF'

export interface MatchStanding extends PlayerIdentity {
  seatNo: number
  platformRole: 'GUEST' | 'USER' | 'ADMIN'
  inGameRole: string | null
  rankNo: number
  outcome: MatchOutcome
  scoreValue: number
  forfeit: boolean
  durationScoreMs?: number
  mineHits?: number
  actualFinishMs?: number
}

export interface MatchSettled {
  roomInstanceId: string
  gameCode: GameSnapshot['gameCode']
  matchNo: string
  endType: 'NORMAL' | 'EARLY_END' | 'INVALID'
  isValidMatch: boolean
  winnerActorId: string | null
  outcomeByActor: Record<string, MatchOutcome>
  standings: MatchStanding[]
  winningLine: Point[]
  stepCount: number | null
  reason: string | null
  /** 卧底词对及扫雷配速仅随终局发送。 */
  civilianWord?: string
  undercoverWord?: string
  winningFactions?: UndercoverFaction[]
  paceComparison?: RacePace[]
}

/** 以千分位还原笔迹，画板再按当前 CSS 宽高映射到实际像素。 */
export function unpackGameSnapshot(snapshot: GameWireSnapshot): GameSnapshot {
  if (snapshot.gameCode !== 'DRAW_GUESS') {
    return snapshot
  }
  return {
    ...snapshot,
    strokeStack: snapshot.strokeStack.map(([strokeId, packedBrush, ...packedPoints]) => {
      const flags = packedBrush % 10
      const widthLevel = brushLevels[flags % 5]
      return {
        strokeId,
        tool: flags >= 5 ? 'ERASER' : 'PEN',
        color: '#' + Math.floor(packedBrush / 10).toString(16).padStart(6, '0').toUpperCase(),
        widthLevel,
        widthRatio: brushWidths[widthLevel],
        points: packedPoints.map((packed): Point => [
          Math.floor(packed / 1001) / 1000,
          (packed % 1001) / 1000,
        ]),
      }
    }),
  }
}
