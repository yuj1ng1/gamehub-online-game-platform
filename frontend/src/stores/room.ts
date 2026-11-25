import { defineStore } from 'pinia'
import { ref, shallowRef } from 'vue'

import type { ChatMessage, Downstream, RoomSnapshot } from '../ws/protocol'

const CHAT_HISTORY_LIMIT = 100

/** 房间公开快照、当前舞台快照与聊天未读状态，仅接收当前路由房间的事件。 */
export const useRoomStore = defineStore('room', () => {
  const roomCode = ref<string | null>(null)
  const snapshot = shallowRef<RoomSnapshot | null>(null)
  const gameSnapshot = shallowRef<unknown>(null)
  const messages = shallowRef<ChatMessage[]>([])
  const unread = ref(0)
  const chatVisible = ref(false)
  const syncing = ref(true)
  const exit = shallowRef<{ reason: string; closed: boolean } | null>(null)
  let instanceId: string | null = null
  let lastSeq = -1

  function reset(code: string | null = null) {
    roomCode.value = code
    instanceId = null
    lastSeq = -1
    snapshot.value = null
    gameSnapshot.value = null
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
        unread.value = 0
      }
      if (frame.seq !== null && frame.seq < lastSeq) {
        return
      }
      lastSeq = frame.seq ?? lastSeq
      snapshot.value = frame.data
      syncing.value = false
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
          if (frame.data.matchNo !== snapshot.value.matchNo) {
            gameSnapshot.value = null
          }
          snapshot.value = frame.data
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
        messages.value = [...messages.value.slice(1 - CHAT_HISTORY_LIMIT), frame.data]
        if (!chatVisible.value) {
          unread.value += 1
        }
        break
      case 'GAME_SNAPSHOT':
        gameSnapshot.value = frame.data
        break
    }
  }

  return {
    roomCode,
    snapshot,
    gameSnapshot,
    messages,
    unread,
    syncing,
    exit,
    reset,
    showChat,
    apply,
  }
})
