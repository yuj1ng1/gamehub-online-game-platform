import assert from 'node:assert/strict'
import test from 'node:test'
import { createPinia, setActivePinia } from 'pinia'

import type { GameSnapshot, MinesweeperProgress, MinesweeperSnapshot } from '../ws/gameProtocol'
import type { ChatMessage, Downstream, RoomSnapshot } from '../ws/protocol'
import { useRoomStore } from './room'

const ROOM_CODE = '384920'
const INSTANCE_ID = '11111111-2222-3333-4444-555555555555'
const MATCH_NO = 'M20261127_384920_0001'

function buildRoomSnapshot(matchNo: string | null = MATCH_NO): RoomSnapshot {
  return {
    roomCode: ROOM_CODE,
    roomInstanceId: INSTANCE_ID,
    gameCode: 'MINESWEEPER',
    roomName: '扫雷竞速测试房',
    state: matchNo ? 'PLAYING' : 'WAITING',
    isPrivate: false,
    allowSpectate: true,
    maxPlayers: 2,
    ruleConfig: { difficulty: 'BEGINNER' },
    hostActorId: 'U_1',
    seats: [
      {
        seatNo: 0,
        actorId: 'U_1',
        nickname: '选手甲',
        avatarCode: 'avatar_01',
        ready: true,
        connectionStatus: 'ONLINE',
        graceDeadlineTs: null,
        eliminated: false,
      },
      {
        seatNo: 1,
        actorId: 'U_2',
        nickname: '选手乙',
        avatarCode: 'avatar_02',
        ready: true,
        connectionStatus: 'ONLINE',
        graceDeadlineTs: null,
        eliminated: false,
      },
    ],
    spectators: [
      {
        actorId: 'G_9',
        nickname: '观战者',
        avatarCode: 'avatar_03',
      },
    ],
    matchNo,
    reason: null,
  }
}

function buildProgress(
  actorId: string,
  revealedSafeCount: number,
  remainingMines = 10,
  mineHits = 0,
): MinesweeperProgress {
  return {
    actorId,
    revealedSafeCount,
    totalSafeCount: 71,
    progressPct: Math.round((revealedSafeCount / 71) * 1000) / 10,
    remainingMines,
    mineHits,
    status: 'RACING',
    elapsedMs: 12_000,
    freezeUntilTs: null,
  }
}

function buildMinesweeperViewerSnapshot(
  matchNo: string,
  alphaSafeCount: number,
): MinesweeperSnapshot {
  return {
    gameCode: 'MINESWEEPER',
    matchNo,
    difficulty: 'BEGINNER',
    rows: 9,
    cols: 9,
    deadlineTs: 1_800_000_000_000,
    sprint: false,
    playerNames: { U_1: '选手甲', U_2: '选手乙' },
    progress: [
      buildProgress('U_1', alphaSafeCount, 8, 1),
      buildProgress('U_2', 15, 9, 0),
    ],
  }
}

function envelope<T extends Downstream['type']>(
  type: T,
  seq: number | null,
  data: Extract<Downstream, { type: T }>['data'],
  reqId: string | null = null,
): Downstream {
  return {
    v: 1,
    type,
    reqId,
    roomCode: ROOM_CODE,
    seq,
    serverTs: 1_795_000_000_000,
    code: 0,
    msg: 'OK',
    data,
  } as Downstream
}

test('ROOM_SYNC 返回同 seq 的 ROOM_SNAPSHOT 与 GAME_SNAPSHOT 时观战快照正常生效', () => {
  setActivePinia(createPinia())
  const store = useRoomStore()
  const readGame = (): GameSnapshot | null => store.gameSnapshot
  store.reset(ROOM_CODE)

  store.apply(envelope('ROOM_SNAPSHOT', 18, buildRoomSnapshot(), 'c_1'))
  assert.equal(store.syncing, true)
  assert.equal(readGame(), null)

  store.apply(envelope('GAME_SNAPSHOT', 18, buildMinesweeperViewerSnapshot(MATCH_NO, 32), 'c_1'))
  assert.equal(store.syncing, false)
  const synced = readGame()
  assert.equal(synced?.gameCode, 'MINESWEEPER')
  if (synced?.gameCode === 'MINESWEEPER') {
    assert.equal(synced.myBoard, undefined)
    assert.equal(synced.progress[0].revealedSafeCount, 32)
  }
})

test('300ms 扫雷进度广播穿插提前推高 lastSeq 时 GAME_SNAPSHOT 不被丢弃且保留最新进度', () => {
  setActivePinia(createPinia())
  const store = useRoomStore()
  const readGame = (): GameSnapshot | null => store.gameSnapshot
  store.reset(ROOM_CODE)

  store.apply(envelope('ROOM_SNAPSHOT', 20, buildRoomSnapshot(), 'c_2'))
  // 模拟同步窗口期内 300ms 定时广播先推高 seq=22，随后到达 seq=21 的观战快照
  store.apply(envelope('GAME_EVENT', 22, {
    eventType: 'MINESWEEPER_PROGRESS',
    ...buildProgress('U_1', 45, 7, 1),
  }))
  store.apply(envelope('GAME_SNAPSHOT', 21, buildMinesweeperViewerSnapshot(MATCH_NO, 40), 'c_2'))

  assert.equal(store.syncing, false)
  const initial = readGame()
  assert.equal(initial?.gameCode, 'MINESWEEPER')
  if (initial?.gameCode === 'MINESWEEPER') {
    assert.equal(initial.myBoard, undefined)
    // seq=22 的增量应在 seq=21 快照解包后按序回放，绝不回滚为 40
    assert.equal(initial.progress[0].revealedSafeCount, 45)
  }

  // 后续新的 300ms 广播（seq=23）继续正常推进，旧乱序快照（seq=19）或旧对局快照绝不回滚
  store.apply(envelope('GAME_EVENT', 23, {
    eventType: 'MINESWEEPER_PROGRESS',
    ...buildProgress('U_1', 50, 6, 1),
  }))
  store.apply(envelope('GAME_SNAPSHOT', 19, buildMinesweeperViewerSnapshot(MATCH_NO, 12)))
  store.apply(envelope('GAME_SNAPSHOT', 30, buildMinesweeperViewerSnapshot('M_OLD_MATCH', 1)))

  const latest = readGame()
  assert.equal(latest?.gameCode, 'MINESWEEPER')
  if (latest?.gameCode === 'MINESWEEPER') {
    assert.equal(latest.progress[0].revealedSafeCount, 50)
  }
})

test('刷新或重开同一房间实例时恢复近期聊天且跨局自动清除旧旁观消息', () => {
  setActivePinia(createPinia())
  const store = useRoomStore()
  store.reset(ROOM_CODE)

  const initialRoom = buildRoomSnapshot()
  initialRoom.gameCode = 'UNDERCOVER'
  initialRoom.seats[0].eliminated = true
  store.apply(envelope('ROOM_SNAPSHOT', 10, initialRoom, 'c_1'))

  store.apply(envelope('CHAT_MESSAGE', 11, {
    msgId: 'm_pub_1',
    channel: 'PUBLIC',
    senderActorId: 'U_2',
    nickname: '选手乙',
    avatarCode: 'avatar_02',
    content: '开局前公屏打招呼',
    ts: 1_795_000_001_000,
  }))
  store.apply(envelope('CHAT_MESSAGE', 12, {
    msgId: 'm_spec_1',
    channel: 'SPECTATOR',
    senderActorId: 'G_9',
    nickname: '观战者',
    avatarCode: 'avatar_03',
    content: '旁观推理讨论',
    ts: 1_795_000_002_000,
  }))

  // 模拟离开路由或刷新页面后重新进入同一房间实例，携带服务端 recentMessages 快照恢复
  store.reset(ROOM_CODE)
  const reconnectedRoom: RoomSnapshot = {
    ...initialRoom,
    recentMessages: [
      {
        msgId: 'm_pub_1',
        channel: 'PUBLIC',
        senderActorId: 'U_2',
        nickname: '选手乙',
        avatarCode: 'avatar_02',
        content: '开局前公屏打招呼',
        ts: 1_795_000_001_000,
      },
      {
        msgId: 'm_spec_1',
        channel: 'SPECTATOR',
        senderActorId: 'G_9',
        nickname: '观战者',
        avatarCode: 'avatar_03',
        content: '旁观推理讨论',
        ts: 1_795_000_002_000,
      },
    ],
  }
  store.apply(envelope('ROOM_SNAPSHOT', 15, reconnectedRoom, 'c_2'))

  // 处于卧底 PLAYING 且未匹配到本人存活席位时展示旁观频道消息，且恢复历史不虚增未读数
  assert.equal(store.unread, 0)
  assert.deepEqual(store.visibleMessages.map((item: ChatMessage) => item.msgId), ['m_spec_1'])

  // 对局结束返回 WAITING 时切换回公屏频道，保留公屏历史并清理上一局旁观消息
  const waitingRoom: RoomSnapshot = {
    ...buildRoomSnapshot(null),
    gameCode: 'UNDERCOVER',
  }
  store.apply(envelope('ROOM_STATE_CHANGED', 16, waitingRoom))
  assert.equal(store.chatChannel, 'PUBLIC')
  assert.deepEqual(store.visibleMessages.map((item: ChatMessage) => item.msgId), ['m_pub_1'])
})
