import { defineStore } from 'pinia'
import { computed, ref, shallowRef, watch } from 'vue'

import { unpackGameSnapshot } from '../ws/gameProtocol'
import type { GameSnapshot, MatchSettled } from '../ws/gameProtocol'
import type { ChatMessage, Downstream, RoomSnapshot } from '../ws/protocol'
import { useAuthStore } from './auth'
import { updateDrawGuess, updateGomoku } from './gameState'

const CHAT_HISTORY_LIMIT = 100

/** 房间公开快照、当前舞台快照与聊天未读状态，仅接收当前路由房间的事件。 */
export const useRoomStore = defineStore('room', () => {
  const auth = useAuthStore()
  const roomCode = ref<string | null>(null)
  const snapshot = shallowRef<RoomSnapshot | null>(null)
  const gameSnapshot = shallowRef<GameSnapshot | null>(null)
  const gameSyncVersion = ref(0)
  const settlement = shallowRef<MatchSettled | null>(null)
  const messages = shallowRef<ChatMessage[]>([])
  const unread = ref(0)
  const chatVisible = ref(false)
  const syncing = ref(true)
  const exit = shallowRef<{ reason: string; closed: boolean } | null>(null)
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

  function reset(code: string | null = null) {
    roomCode.value = code
    instanceId = null
    lastSeq = -1
    snapshot.value = null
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

  function setRoom(data: RoomSnapshot) {
    if (data.matchNo !== snapshot.value?.matchNo) {
      gameSnapshot.value = null
      settlement.value = null
    }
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
      }
      if (frame.seq !== null && frame.seq < lastSeq) {
        return
      }
      lastSeq = frame.seq ?? lastSeq
      setRoom(frame.data)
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
          setRoom(frame.data)
        }
        break
      case 'ROOM_PLAYER_OFFLINE':
      case 'ROOM_PLAYER_RECONNECTED':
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
      case 'ROOM_FORCE_DISMISSED':
        exit.value = { reason: frame.data.reason, closed: true }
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
        }
        break
    }
  }

  return {
    roomCode,
    snapshot,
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
