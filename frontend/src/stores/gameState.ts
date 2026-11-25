import type { BoardCell, DrawGuessSnapshot, DrawStroke, GameEvent, GomokuSnapshot } from '../ws/gameProtocol'

/** 依据服务端确认的事件更新棋面，原快照仍可被组件安全比较。 */
export function updateGomoku(snapshot: GomokuSnapshot, event: GameEvent): GomokuSnapshot {
  switch (event.eventType) {
    case 'STONE_PLACED': {
      const { stepNo, color, x, y, nextTurnColor, turnDeadlineTs } = event
      return {
        ...snapshot,
        board: updateCell(snapshot.board, x, y, color === 'BLACK' ? 1 : 2),
        lastMove: { stepNo, color, x, y },
        stepCount: stepNo,
        currentTurnColor: nextTurnColor,
        turnDeadlineTs,
      }
    }
    case 'NEGOTIATE_ASK': {
      const quota = event.kind === 'UNDO' ? 'undoRemain' : 'drawRemain'
      return {
        ...snapshot,
        [quota]: { ...snapshot[quota], [event.fromActorId]: event.remaining },
        pendingNegotiation: event,
      }
    }
    case 'NEGOTIATE_RESULT': {
      const undone = event.rolledBackMove
      if (!event.accepted || !undone) {
        return { ...snapshot, pendingNegotiation: null }
      }
      return {
        ...snapshot,
        pendingNegotiation: null,
        board: updateCell(snapshot.board, undone.x, undone.y, 0),
        stepCount: undone.stepNo - 1,
        lastMove: event.lastMove ?? null,
        currentTurnColor: event.nextTurnColor ?? null,
        turnDeadlineTs: event.turnDeadlineTs ?? null,
      }
    }
    default:
      return snapshot
  }
}

function updateCell(board: BoardCell[][], x: number, y: number, next: BoardCell) {
  const changed = board.slice()
  changed[x] = board[x].slice()
  changed[x][y] = next
  return changed
}

/** 管理画猜阶段清理、公开得分和服务端确认的可见笔迹。 */
export function updateDrawGuess(snapshot: DrawGuessSnapshot, event: GameEvent): DrawGuessSnapshot {
  switch (event.eventType) {
    case 'DRAW_ROUND_PICKING':
      return {
        ...resetDrawRound(snapshot),
        phase: 'PICKING_WORD',
        drawerActorId: event.drawerActorId,
        roundNo: event.roundNo,
        subRoundNo: event.subRoundNo,
        deadlineTs: event.deadlineTs,
      }
    case 'DRAW_CANDIDATE_WORDS':
      return { ...snapshot, candidateWords: event.words, deadlineTs: event.deadlineTs }
    case 'DRAW_ROUND_STARTED':
      return {
        ...snapshot,
        phase: 'DRAWING',
        drawerActorId: event.drawerActorId,
        roundNo: event.roundNo,
        subRoundNo: event.subRoundNo,
        deadlineTs: event.deadlineTs,
        candidateWords: null,
        wordLength: event.wordLength,
        hintCategory: event.hintCategory,
      }
    case 'DRAW_WORD_SELECTED':
      return { ...snapshot, selectedWord: event.selectedWord }
    case 'DRAW_HINT_REVEALED':
      return { ...snapshot, hintCategory: event.hintCategory }
    case 'DRAW_STROKE_APPEND':
      return {
        ...snapshot,
        strokeStack: appendStroke(snapshot.strokeStack, event),
        totalReceivedPoints: event.totalReceivedPoints,
        lastStrokeId: event.strokeId,
      }
    case 'DRAW_STROKE_UNDONE':
      return { ...snapshot, strokeStack: snapshot.strokeStack.filter((stroke) => stroke.strokeId !== event.strokeId) }
    case 'DRAW_CANVAS_CLEARED':
      return { ...snapshot, strokeStack: [] }
    case 'DRAW_PLAYER_GUESSED':
      return {
        ...snapshot,
        guessedActorIds: [...snapshot.guessedActorIds, event.actorId],
        scores: { ...snapshot.scores, [event.actorId]: (snapshot.scores[event.actorId] ?? 0) + event.scoreGain },
      }
    case 'DRAW_ROUND_SETTLED':
      return {
        ...snapshot,
        phase: 'SUB_SETTLING',
        deadlineTs: event.deadlineTs,
        candidateWords: null,
        selectedWord: event.selectedWord,
        roundScores: event.roundScores,
        scores: event.scores,
      }
    case 'DRAW_WAITING_FOR_PLAYERS':
      return { ...resetDrawRound(snapshot), phase: 'WAITING_FOR_PLAYERS', deadlineTs: event.deadlineTs }
    default:
      return snapshot
  }
}

function resetDrawRound(snapshot: DrawGuessSnapshot): DrawGuessSnapshot {
  return {
    ...snapshot,
    drawerActorId: null,
    selectedWord: null,
    candidateWords: null,
    wordLength: null,
    hintCategory: null,
    strokeStack: [],
    guessedActorIds: [],
    roundScores: {},
    totalReceivedPoints: 0,
    lastStrokeId: 0,
  }
}

function appendStroke(strokes: DrawStroke[], appended: DrawStroke) {
  const tail = strokes.at(-1)
  if (!tail || tail.strokeId !== appended.strokeId) {
    return [...strokes, appended]
  }
  return [...strokes.slice(0, -1), { ...tail, points: [...tail.points, ...appended.points] }]
}
