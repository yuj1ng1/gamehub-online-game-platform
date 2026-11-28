import type { BanDetails } from '../api/auth'
import type { GameCode, RoomRules, RoomState } from '../api/room'
import type { FriendRequest, RoomInvite } from '../api/social'
import type { GameCommand, GameEvent, GameWireSnapshot, MatchSettled } from './gameProtocol'

export interface PlayerIdentity {
  actorId: string
  nickname: string
  avatarCode: string
}

export interface Seat extends PlayerIdentity {
  seatNo: number
  ready: boolean
  connectionStatus: 'ONLINE' | 'OFFLINE_GRACE'
  graceDeadlineTs: number | null
  eliminated: boolean
}

export interface RoomSnapshot extends RoomRules {
  roomCode: string
  roomInstanceId: string
  gameCode: GameCode
  state: RoomState
  isPrivate: boolean
  hostActorId: string | null
  seats: Seat[]
  spectators: PlayerIdentity[]
  matchNo: string | null
  reason: string | null
  phaseDeadlineTs?: number | null
  recentMessages?: ChatMessage[]
}

export interface ChatMessage {
  msgId: string
  channel: 'PUBLIC' | 'SPECTATOR'
  senderActorId: string
  nickname: string
  avatarCode: string
  content: string
  ts: number
  system?: boolean
}

interface Presence {
  roomInstanceId: string
  actorId: string
  seatNo: number
  graceDeadlineTs: number | null
}

export interface WsInputs {
  /** 任意状态可发送心跳，ROOM_SYNC 仅对当前已加入的房间生效。 */
  PING: Record<string, never>
  ROOM_SYNC: { roomCode: string }
  /** 等待期仅非房主可准备，改规则与开局由房主发起。 */
  ROOM_READY_SET: { ready: boolean }
  ROOM_UPDATE_RULES: RoomRules
  ROOM_START_GAME: Record<string, never>
  ROOM_RETURN_WAITING: Record<string, never>
  ROOM_LEAVE: Record<string, never>
  /** 发送纯文本，频道与接收范围由服务端按当前视角裁定。 */
  CHAT_SEND: { content: string }
  GAME_CMD: GameCommand
}

interface WsOutputs {
  /** 下发给当前连接，时钟校准也可使用完整快照的 serverTs。 */
  PONG: { serverTs: number }
  SYS_SESSION_KICKED: { reason: string }
  SYS_ACCOUNT_BANNED: BanDetails
  ROOM_SNAPSHOT: RoomSnapshot
  ROOM_UPDATED: RoomSnapshot
  ROOM_STATE_CHANGED: RoomSnapshot | { reason: 'LEFT'; roomInstanceId: string }
  ROOM_PLAYER_OFFLINE: Presence
  ROOM_PLAYER_RECONNECTED: Presence
  ROOM_HOST_CHANGED: { roomInstanceId: string; newHostActorId: string; reason: string }
  ROOM_CLOSED: { roomInstanceId: string; reason: 'IDLE_TIMEOUT' | 'EMPTY_SEATS' }
  ROOM_FORCE_DISMISSED: { roomInstanceId: string; reason: string }
  SOCIAL_FRIEND_REQUEST: FriendRequest
  SOCIAL_ROOM_INVITE: RoomInvite
  CHAT_MESSAGE: ChatMessage
  /** 局内快照总是按接收者视角单独发送。 */
  GAME_SNAPSHOT: GameWireSnapshot
  /** 卧底发词与扫雷格子增量定向发送，舞台状态和竞速进度公开。 */
  GAME_EVENT: GameEvent
  /** 终局才公开卧底词对与阵营，以及扫雷成绩和配速。 */
  MATCH_SETTLED: MatchSettled
  ERROR_ACK: { reqId: string | null; code: number; msg: string; detail?: unknown }
}

/** 第 04 册 v1 上行信封，data 的结构随指令类型确定。 */
export interface ClientEnvelope<K extends keyof WsInputs> {
  v: 1
  type: K
  reqId: string
  ts: number
  data: WsInputs[K]
}

interface ServerEnvelope<K extends keyof WsOutputs> {
  v: 1
  type: K
  reqId: string | null
  roomCode: string | null
  seq: number | null
  serverTs: number
  code: number
  msg: string
  data: WsOutputs[K]
}

export type Downstream = { [K in keyof WsOutputs]: ServerEnvelope<K> }[keyof WsOutputs]

const outputTypes = {
  PONG: true,
  SYS_SESSION_KICKED: true,
  SYS_ACCOUNT_BANNED: true,
  ROOM_SNAPSHOT: true,
  ROOM_UPDATED: true,
  ROOM_STATE_CHANGED: true,
  ROOM_PLAYER_OFFLINE: true,
  ROOM_PLAYER_RECONNECTED: true,
  ROOM_HOST_CHANGED: true,
  ROOM_CLOSED: true,
  ROOM_FORCE_DISMISSED: true,
  SOCIAL_FRIEND_REQUEST: true,
  SOCIAL_ROOM_INVITE: true,
  CHAT_MESSAGE: true,
  GAME_SNAPSHOT: true,
  GAME_EVENT: true,
  MATCH_SETTLED: true,
  ERROR_ACK: true,
} satisfies Record<keyof WsOutputs, true>

/** 在 transport 层校验信封字段，局内载荷使用按事件类型区分的协议。 */
export function decodeEnvelope(raw: unknown): Downstream | null {
  if (typeof raw !== 'string') {
    return null
  }

  try {
    const value: unknown = JSON.parse(raw)
    if (!value || typeof value !== 'object' || Array.isArray(value)) {
      return null
    }
    const frame = value as Record<string, unknown>
    if (
      frame.v !== 1 ||
      typeof frame.type !== 'string' ||
      !Object.hasOwn(outputTypes, frame.type) ||
      (frame.reqId !== null && typeof frame.reqId !== 'string') ||
      (frame.roomCode !== null && typeof frame.roomCode !== 'string') ||
      (frame.seq !== null && !Number.isSafeInteger(frame.seq)) ||
      !Number.isSafeInteger(frame.serverTs) ||
      !Number.isInteger(frame.code) ||
      typeof frame.msg !== 'string' ||
      !Object.hasOwn(frame, 'data')
    ) {
      return null
    }
    return value as Downstream
  } catch {
    return null
  }
}
