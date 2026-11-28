import { defineStore } from 'pinia'
import { computed, ref, shallowRef, watch } from 'vue'

import { unpackGameSnapshot } from '../ws/gameProtocol'
import type { GameEvent, GameSnapshot, MatchSettled } from '../ws/gameProtocol'
import type { ChatMessage, Downstream, RoomSnapshot, Seat } from '../ws/protocol'
import { useAuthStore } from './auth'
import { finishMinesweeper, updateDrawGuess, updateGomoku, updateMinesweeper, updateUndercover } from './gameState'

const CHAT_HISTORY_LIMIT = 100
const PENDING_GAME_EVENT_LIMIT = 32
const CHAT_CACHE_PREFIX = 'juwan.room.chat:'

interface BufferedGameEvent {
  seq: number | null
  event: GameEvent
  serverTs: number
}

interface CachedRoomChat {
  roomInstanceId: string
  messages: ChatMessage[]
}

function getSessionStore(): Storage | null {
  try {
    return typeof sessionStorage !== 'undefined' ? sessionStorage : null
  } catch {
    return null
  }
}

function chatCacheKey(actorId: string | undefined) {
  return CHAT_CACHE_PREFIX + (actorId || 'anonymous')
}

function readCachedMessages(
  actorId: string | undefined,
  expectedInstanceId: string,
): ChatMessage[] {
  const storage = getSessionStore()
  if (!storage) {
    return []
  }
  try {
    const raw = storage.getItem(chatCacheKey(actorId))
    if (!raw) {
      return []
    }
    const parsed = JSON.parse(raw) as Partial<CachedRoomChat>
    if (parsed.roomInstanceId !== expectedInstanceId || !Array.isArray(parsed.messages)) {
      return []
    }
    return parsed.messages.slice(-CHAT_HISTORY_LIMIT)
  } catch {
    return []
  }
}

function writeCachedMessages(
  actorId: string | undefined,
  currentInstanceId: string | null,
  list: ChatMessage[],
) {
  const storage = getSessionStore()
  if (!storage || !currentInstanceId) {
    return
  }
  try {
    const payload: CachedRoomChat = {
      roomInstanceId: currentInstanceId,
      messages: list.slice(-CHAT_HISTORY_LIMIT),
    }
    storage.setItem(chatCacheKey(actorId), JSON.stringify(payload))
  } catch {
    // 浏览器隐私模式配额受限时降级为仅依赖服务端 recentMessages 恢复。
  }
}

function removeCachedMessages(actorId: string | undefined) {
  const storage = getSessionStore()
  if (!storage) {
    return
  }
  try {
    storage.removeItem(chatCacheKey(actorId))
  } catch {
    // 忽略存储访问异常。
  }
}

/** 按 msgId 保序合并去重并按时间戳稳定排序，保留最新 100 条房间聊天。 */
function mergeChatMessages(
  existing: ChatMessage[],
  incoming: ChatMessage[],
): ChatMessage[] {
  if (!incoming.length) {
    return existing.slice(-CHAT_HISTORY_LIMIT)
  }
  if (!existing.length) {
    return incoming.slice(-CHAT_HISTORY_LIMIT)
  }

  const byId = new Map<string, ChatMessage>()
  for (const item of existing) {
    byId.set(item.msgId, item)
  }
  for (const item of incoming) {
    if (!byId.has(item.msgId)) {
      byId.set(item.msgId, item)
    }
  }
  return Array.from(byId.values())
    .sort((left, right) => left.ts - right.ts)
    .slice(-CHAT_HISTORY_LIMIT)
}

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
  let gameSnapshotSeq = -1
  let pendingGameEvents: BufferedGameEvent[] = []

  const chatChannel = computed<ChatMessage['channel']>(() => {
    const current = snapshot.value
    if (current?.state !== 'PLAYING' || !['DRAW_GUESS', 'UNDERCOVER'].includes(current.gameCode)) {
      return 'PUBLIC'
    }
    const me = current.seats.find((seat) => seat.actorId === auth.session?.actorId)
    return me && !me.eliminated ? 'PUBLIC' : 'SPECTATOR'
  })
  const visibleMessages = computed<ChatMessage[]>(
    () => messages.value.filter((message) => message.channel === chatChannel.value),
  )
  watch(chatChannel, () => unread.value = 0, { flush: 'sync' })

  function computeGraceLimit(deadlineTs: number, serverTs: number) {
    return Math.ceil(Math.max(0, deadlineTs - serverTs) / 1000)
  }

  function clearGraceLimits() {
    graceDeadlines.clear()
    graceLimitSeconds.value = {}
  }

  function clearMatchTrackers() {
    gameSnapshot.value = null
    settlement.value = null
    gameSnapshotSeq = -1
    pendingGameEvents = []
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
    clearMatchTrackers()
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
    const previousMatchNo = snapshot.value?.matchNo
    if (data.matchNo !== previousMatchNo) {
      clearMatchTrackers()
      // 对局切换或返回等待态时清除上一局遗留的旁观隔离频道消息，保留公屏聊天。
      if (previousMatchNo !== undefined && messages.value.some((msg) => msg.channel === 'SPECTATOR')) {
        messages.value = messages.value.filter((msg) => msg.channel !== 'SPECTATOR')
        writeCachedMessages(
          auth.session?.actorId,
          instanceId,
          messages.value,
        )
      }
    }
    // 先刷新席位宽限上限再更新快照，确保同步重算首帧立即读取到权威上限。
    syncGraceLimits(data.seats, serverTs)
    snapshot.value = data
  }

  function addChat(message: ChatMessage) {
    if (messages.value.some((item) => item.msgId === message.msgId)) {
      return
    }
    messages.value = [...messages.value.slice(1 - CHAT_HISTORY_LIMIT), message]
    writeCachedMessages(
      auth.session?.actorId,
      instanceId,
      messages.value,
    )
    if (message.channel === chatChannel.value && !chatVisible.value) {
      unread.value += 1
    }
  }

  function applyGameEvent(
    current: GameSnapshot,
    roomSnap: RoomSnapshot,
    event: GameEvent,
    seq: number | null,
    serverTs: number,
  ): GameSnapshot {
    if (current.gameCode === 'GOMOKU') {
      return updateGomoku(current, event)
    }
    if (current.gameCode === 'DRAW_GUESS') {
      const next = updateDrawGuess(current, event)
      if (event.eventType === 'DRAW_PLAYER_GUESSED') {
        const { actorId, nickname, scoreGain } = event
        addChat({
          msgId: 'guess-' + (seq ?? serverTs),
          channel: chatChannel.value,
          senderActorId: actorId,
          nickname,
          avatarCode: roomSnap.seats.find((seat) => seat.actorId === actorId)?.avatarCode ?? '',
          content: '猜中了答案（+' + scoreGain + ' 分）',
          ts: serverTs,
          system: true,
        })
      }
      return next
    }
    if (current.gameCode === 'UNDERCOVER') {
      const next = updateUndercover(
        current,
        event,
        auth.session?.actorId,
      )
      if (event.eventType === 'UNDERCOVER_PLAYER_ELIMINATED') {
        const { actorId } = event
        if (snapshot.value) {
          snapshot.value = {
            ...snapshot.value,
            seats: snapshot.value.seats.map((seat) => seat.actorId === actorId
              ? { ...seat, eliminated: true }
              : seat),
          }
        }
      }
      return next
    }
    return updateMinesweeper(current, event)
  }

  function apply(frame: Downstream) {
    if (!roomCode.value || frame.roomCode !== roomCode.value || exit.value) {
      return
    }

    if (frame.type === 'ROOM_SNAPSHOT') {
      const actorId = auth.session?.actorId
      if (instanceId !== frame.data.roomInstanceId) {
        instanceId = frame.data.roomInstanceId
        lastSeq = -1
        unread.value = 0
        clearGraceLimits()
        clearMatchTrackers()
        // 刷新或重新打开同一房间实例时，合并本地同实例缓存与服务端成员聊天快照。
        const cached = readCachedMessages(actorId, instanceId)
        messages.value = mergeChatMessages(cached, frame.data.recentMessages ?? [])
      } else if (frame.data.recentMessages) {
        messages.value = mergeChatMessages(messages.value, frame.data.recentMessages)
      }
      if (frame.seq !== null && frame.seq < lastSeq) {
        return
      }
      if (frame.seq !== null) {
        lastSeq = Math.max(lastSeq, frame.seq)
      }
      setRoom(frame.data, frame.serverTs)
      writeCachedMessages(
        actorId,
        instanceId,
        messages.value,
      )
      // 仅在当前对局尚未持有匹配 GAME_SNAPSHOT 时标记同步中，防止重同步期间广播交错将已就绪舞台锁死。
      syncing.value = frame.data.matchNo !== null && gameSnapshot.value?.matchNo !== frame.data.matchNo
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
    if (!snapshot.value) {
      return
    }

    if (frame.type === 'GAME_SNAPSHOT') {
      if (frame.data.matchNo !== snapshot.value.matchNo || frame.data.gameCode !== snapshot.value.gameCode) {
        return
      }
      // ROOM_SYNC 可能与 ROOM_SNAPSHOT 共用 seq，或期间穿插 300ms 扫雷进度广播提前推高 lastSeq；
      // 首次装入本局快照时不因 lastSeq 丢弃，已有快照时仅拒绝低于 gameSnapshotSeq 的旧快照以防状态回滚。
      if (gameSnapshot.value !== null && frame.seq !== null && frame.seq < gameSnapshotSeq) {
        syncing.value = false
        return
      }

      let nextGame = unpackGameSnapshot(frame.data)
      let appliedSeq = frame.seq ?? gameSnapshotSeq
      if (pendingGameEvents.length > 0) {
        const buffered = pendingGameEvents
          .filter((item) => frame.seq === null || (item.seq !== null && item.seq > frame.seq))
          .sort((left, right) => (left.seq ?? 0) - (right.seq ?? 0))
        pendingGameEvents = []
        for (const item of buffered) {
          nextGame = applyGameEvent(
            nextGame,
            snapshot.value,
            item.event,
            item.seq,
            item.serverTs,
          )
          if (item.seq !== null) {
            appliedSeq = Math.max(appliedSeq, item.seq)
          }
        }
      }

      gameSnapshot.value = nextGame
      gameSnapshotSeq = Math.max(gameSnapshotSeq, appliedSeq)
      if (frame.seq !== null) {
        lastSeq = Math.max(lastSeq, frame.seq, appliedSeq)
      }
      gameSyncVersion.value += 1
      syncing.value = false
      return
    }

    if (frame.type === 'MATCH_SETTLED') {
      if (frame.data.matchNo !== snapshot.value.matchNo || frame.data.gameCode !== snapshot.value.gameCode) {
        return
      }
      if (settlement.value?.matchNo === frame.data.matchNo && frame.seq !== null && frame.seq <= lastSeq) {
        return
      }
      if (frame.seq !== null) {
        lastSeq = Math.max(lastSeq, frame.seq)
        gameSnapshotSeq = Math.max(gameSnapshotSeq, frame.seq)
      }
      pendingGameEvents = []
      syncing.value = false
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
        gameSnapshot.value = {
          ...gameSnapshot.value,
          phase: 'FINISHED',
          deadlineTs: null,
          candidateWords: null,
        }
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
      return
    }

    if (frame.type === 'GAME_EVENT') {
      if (frame.seq !== null && frame.seq <= lastSeq) {
        return
      }
      if (snapshot.value.matchNo !== null && gameSnapshot.value === null) {
        // 对局快照尚未到达前先暂存增量帧，待 GAME_SNAPSHOT 落地后按 seq 补齐，避免进度丢失。
        lastSeq = frame.seq ?? lastSeq
        pendingGameEvents = [
          ...pendingGameEvents.slice(1 - PENDING_GAME_EVENT_LIMIT),
          { seq: frame.seq, event: frame.data, serverTs: frame.serverTs },
        ]
        return
      }
      if (!gameSnapshot.value || (frame.seq !== null && frame.seq <= gameSnapshotSeq)) {
        lastSeq = frame.seq === null ? lastSeq : Math.max(lastSeq, frame.seq)
        return
      }

      lastSeq = frame.seq ?? lastSeq
      if (frame.seq !== null) {
        gameSnapshotSeq = Math.max(gameSnapshotSeq, frame.seq)
      }
      gameSnapshot.value = applyGameEvent(
        gameSnapshot.value,
        snapshot.value,
        frame.data,
        frame.seq,
        frame.serverTs,
      )
      return
    }

    // 定向快照与玩法事件会让其他成员看到 seq 跳号，按单调性接收即可。
    if (frame.seq !== null && frame.seq <= lastSeq) {
      return
    }
    lastSeq = frame.seq ?? lastSeq

    switch (frame.type) {
      case 'ROOM_UPDATED':
      case 'ROOM_STATE_CHANGED':
        if (frame.data.reason === 'LEFT' && !('seats' in frame.data)) {
          removeCachedMessages(auth.session?.actorId)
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
        removeCachedMessages(auth.session?.actorId)
        exit.value = { reason: frame.data.reason, closed: true }
        break
      case 'ROOM_FORCE_DISMISSED':
        removeCachedMessages(auth.session?.actorId)
        exit.value = { reason: frame.data.reason, closed: true, dismissed: true }
        break
      case 'CHAT_MESSAGE':
        addChat(frame.data)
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
