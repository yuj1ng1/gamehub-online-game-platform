import { defineStore } from 'pinia'
import { computed, ref, shallowRef, watch } from 'vue'

import { unpackGameSnapshot } from '../ws/gameProtocol'
import type { GameSnapshot, MatchSettled } from '../ws/gameProtocol'
import type { ChatMessage, Downstream, RoomSnapshot, Seat } from '../ws/protocol'
import { useAuthStore } from './auth'
import { finishMinesweeper, updateDrawGuess, updateGomoku, updateMinesweeper, updateUndercover } from './gameState'

const CHAT_HISTORY_LIMIT = 100

/** 房间公开快照、当前舞台快照与聊天未读状态，仅接收当前路由房间的事件。 */
export const useRoomStore = defineStore('room', () => {
  const auth = useAuthStore()
  const roomCode = ref<string | null>(null)
  const snapshot = shallowRef<RoomSnapshot | null>(null)
  const graceLimitSeconds = shallowRef<Record<string, number>>({})
  const gameSnapshot = shallowRef<GameSnapshot | null>(null)
  const gameSyncVersion = ref(0)
  const settlement = shallowRef<MatchSettled | null>(null)
  const messages = shallowRef<ChatMessage[]>([])
  const unread = ref(0)
  const chatVisible = ref(false)
  const syncing = ref(true)
  const exit = shallowRef<{ reason: string; closed: boolean; dismissed?: boolean } | null>(null)
  const graceDeadlines = new Map<string, number>()
  let instanceId: string | null = null
  let lastSeq = -1

  const chatChannel = computed<ChatMessage['channel']>(() => {
    const current = snapshot.value
    if (current?.state !== 'PLAYING' || !['DRAW_GUESS', 'UNDERCOVER'].includes(current.gameCode)) {
      return 'PUBLIC'
    }
    const me = current.seats.find((seat) => seat.actorId === auth.session?.actorId)
    return me && !me.eliminated ? 'PUBLIC' : 'SPECTATOR'
  })
  const visibleMessages = computed(() => messages.value.filter((message) => message.channel === chatChannel.value))
  watch(chatChannel, () => unread.value = 0, { flush: 'sync' })

  function computeGraceLimit(deadlineTs: number, serverTs: number) {
    return Math.ceil(Math.max(0, deadlineTs - serverTs) / 1000)
  }

  function clearGraceLimits() {
    graceDeadlines.clear()
    graceLimitSeconds.value = {}
  }

  /**
   * 按权威帧时间刷新各席位宽限显示上限。
   * 同一 graceDeadlineTs 只降不升以防止读数回弹，在线或离席席位自动移除。
   */
  function syncGraceLimits(seats: Seat[], serverTs: number) {
    const current = graceLimitSeconds.value
    const nextLimits: Record<string, number> = {}
    const nextDeadlines = new Map<string, number>()

    for (const seat of seats) {
      if (seat.connectionStatus === 'ONLINE' || seat.graceDeadlineTs == null) {
        continue
      }
      const limit = computeGraceLimit(seat.graceDeadlineTs, serverTs)
      const previousLimit = graceDeadlines.get(seat.actorId) === seat.graceDeadlineTs
        ? current[seat.actorId]
        : undefined
      nextDeadlines.set(seat.actorId, seat.graceDeadlineTs)
      nextLimits[seat.actorId] = previousLimit === undefined ? limit : Math.min(previousLimit, limit)
    }

    graceDeadlines.clear()
    nextDeadlines.forEach((deadline, actorId) => graceDeadlines.set(actorId, deadline))
    graceLimitSeconds.value = nextLimits
  }

  function setSeatGraceLimit(
    actorId: string,
    deadlineTs: number,
    serverTs: number,
  ) {
    const limit = computeGraceLimit(deadlineTs, serverTs)
    const previousLimit = graceDeadlines.get(actorId) === deadlineTs
      ? graceLimitSeconds.value[actorId]
      : undefined
    graceDeadlines.set(actorId, deadlineTs)
    graceLimitSeconds.value = {
      ...graceLimitSeconds.value,
      [actorId]: previousLimit === undefined ? limit : Math.min(previousLimit, limit),
    }
  }

  function removeSeatGraceLimit(actorId: string) {
    if (!graceDeadlines.has(actorId) && !(actorId in graceLimitSeconds.value)) {
      return
    }
    graceDeadlines.delete(actorId)
    const nextLimits = { ...graceLimitSeconds.value }
    delete nextLimits[actorId]
    graceLimitSeconds.value = nextLimits
  }

  function reset(code: string | null = null) {
    roomCode.value = code
    instanceId = null
    lastSeq = -1
    snapshot.value = null
    clearGraceLimits()
    gameSnapshot.value = null
    settlement.value = null
    messages.value = []
    unread.value = 0
    exit.value = null
    syncing.value = true
  }

  function showChat(visible: boolean) {
    chatVisible.value = visible
    if (visible) {
      unread.value = 0
    }
  }

  function setRoom(data: RoomSnapshot, serverTs: number) {
    if (data.matchNo !== snapshot.value?.matchNo) {
      gameSnapshot.value = null
      settlement.value = null
    }
    // 先刷新席位宽限上限再更新快照，确保同步重算首帧立即读取到权威上限。
    syncGraceLimits(data.seats, serverTs)
    snapshot.value = data
  }

  function addChat(message: ChatMessage) {
    messages.value = [...messages.value.slice(1 - CHAT_HISTORY_LIMIT), message]
    if (message.channel === chatChannel.value && !chatVisible.value) {
      unread.value += 1
    }
  }

  function apply(frame: Downstream) {
    if (!roomCode.value || frame.roomCode !== roomCode.value || exit.value) {
      return
    }

    if (frame.type === 'ROOM_SNAPSHOT') {
      if (instanceId !== frame.data.roomInstanceId) {
        instanceId = frame.data.roomInstanceId
        lastSeq = -1
        messages.value = []
        gameSnapshot.value = null
        settlement.value = null
        unread.value = 0
        clearGraceLimits()
      }
      if (frame.seq !== null && frame.seq < lastSeq) {
        return
      }
      lastSeq = frame.seq ?? lastSeq
      setRoom(frame.data, frame.serverTs)
      // 对局中要等同一次 ROOM_SYNC 的本人视角快照，才允许继续发指令。
      syncing.value = frame.data.matchNo !== null
      return
    }

    // 定向快照与玩法事件会让其他成员看到 seq 跳号，按单调性接收即可。
    if (!snapshot.value || (frame.seq !== null && frame.seq <= lastSeq)) {
      return
    }
    if (
      frame.data &&
      typeof frame.data === 'object' &&
      'roomInstanceId' in frame.data &&
      frame.data.roomInstanceId !== instanceId
    ) {
      return
    }
    lastSeq = frame.seq ?? lastSeq

    switch (frame.type) {
      case 'ROOM_UPDATED':
      case 'ROOM_STATE_CHANGED':
        if (frame.data.reason === 'LEFT' && !('seats' in frame.data)) {
          exit.value = { reason: 'LEFT', closed: false }
        } else if ('seats' in frame.data) {
          setRoom(frame.data, frame.serverTs)
        }
        break
      case 'ROOM_PLAYER_OFFLINE':
      case 'ROOM_PLAYER_RECONNECTED':
        if (frame.type === 'ROOM_PLAYER_OFFLINE' && frame.data.graceDeadlineTs != null) {
          setSeatGraceLimit(
            frame.data.actorId,
            frame.data.graceDeadlineTs,
            frame.serverTs,
          )
        } else {
          removeSeatGraceLimit(frame.data.actorId)
        }
        snapshot.value = {
          ...snapshot.value,
          seats: snapshot.value.seats.map((seat) => seat.actorId === frame.data.actorId
            ? {
                ...seat,
                connectionStatus: frame.type === 'ROOM_PLAYER_OFFLINE' ? 'OFFLINE_GRACE' : 'ONLINE',
                graceDeadlineTs: frame.data.graceDeadlineTs,
              }
            : seat),
        }
        break
      case 'ROOM_HOST_CHANGED':
        snapshot.value = { ...snapshot.value, hostActorId: frame.data.newHostActorId }
        break
      case 'ROOM_CLOSED':
        exit.value = { reason: frame.data.reason, closed: true }
        break
      case 'ROOM_FORCE_DISMISSED':
        exit.value = { reason: frame.data.reason, closed: true, dismissed: true }
        break
      case 'CHAT_MESSAGE':
        addChat(frame.data)
        break
      case 'GAME_SNAPSHOT':
        if (frame.data.matchNo === snapshot.value.matchNo && frame.data.gameCode === snapshot.value.gameCode) {
          gameSnapshot.value = unpackGameSnapshot(frame.data)
          gameSyncVersion.value += 1
          syncing.value = false
        }
        break
      case 'GAME_EVENT':
        if (gameSnapshot.value?.gameCode === 'GOMOKU') {
          gameSnapshot.value = updateGomoku(gameSnapshot.value, frame.data)
        } else if (gameSnapshot.value?.gameCode === 'DRAW_GUESS') {
          gameSnapshot.value = updateDrawGuess(gameSnapshot.value, frame.data)
          if (frame.data.eventType === 'DRAW_PLAYER_GUESSED') {
            const { actorId, nickname, scoreGain } = frame.data
            addChat({
              msgId: 'guess-' + frame.seq,
              channel: chatChannel.value,
              senderActorId: actorId,
              nickname,
              avatarCode: snapshot.value.seats.find((seat) => seat.actorId === actorId)?.avatarCode ?? '',
              content: '猜中了答案（+' + scoreGain + ' 分）',
              ts: frame.serverTs,
              system: true,
            })
          }
        } else if (gameSnapshot.value?.gameCode === 'UNDERCOVER') {
          gameSnapshot.value = updateUndercover(
            gameSnapshot.value,
            frame.data,
            auth.session?.actorId,
          )
          if (frame.data.eventType === 'UNDERCOVER_PLAYER_ELIMINATED') {
            const { actorId } = frame.data
            snapshot.value = {
              ...snapshot.value,
              seats: snapshot.value.seats.map((seat) => seat.actorId === actorId ? { ...seat, eliminated: true } : seat),
            }
          }
        } else if (gameSnapshot.value?.gameCode === 'MINESWEEPER') {
          gameSnapshot.value = updateMinesweeper(gameSnapshot.value, frame.data)
        }
        break
      case 'MATCH_SETTLED':
        if (frame.data.matchNo !== snapshot.value.matchNo || frame.data.gameCode !== snapshot.value.gameCode) {
          break
        }
        settlement.value = frame.data
        if (gameSnapshot.value?.gameCode === 'GOMOKU') {
          gameSnapshot.value = {
            ...gameSnapshot.value,
            currentTurnColor: null,
            turnDeadlineTs: null,
            pendingNegotiation: null,
            winningLine: frame.data.winningLine,
          }
        } else if (gameSnapshot.value?.gameCode === 'DRAW_GUESS') {
          gameSnapshot.value = { ...gameSnapshot.value, phase: 'FINISHED', deadlineTs: null, candidateWords: null }
        } else if (gameSnapshot.value?.gameCode === 'UNDERCOVER') {
          gameSnapshot.value = {
            ...gameSnapshot.value,
            myWord: '',
            hasWord: undefined,
            statusHint: undefined,
          }
        } else if (gameSnapshot.value?.gameCode === 'MINESWEEPER') {
          gameSnapshot.value = finishMinesweeper(gameSnapshot.value, frame.data.paceComparison ?? [])
        }
        break
    }
  }

  return {
    roomCode,
    snapshot,
    graceLimitSeconds,
    gameSnapshot,
    gameSyncVersion,
    settlement,
    chatChannel,
    visibleMessages,
    unread,
    syncing,
    exit,
    reset,
    showChat,
    apply,
  }
})
