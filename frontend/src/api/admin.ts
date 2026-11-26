import type { Role } from './auth'
import { requestData } from './http'
import type { GameCode, RoomState } from './room'
import type { PresenceState } from './social'

export interface PageResult<T> {
  page: number
  size: number
  total: number
  items: T[]
}

export type WordKind = 'draw-guess' | 'undercover'

export interface WordFields {
  category: string
  enabled: boolean
}

export type WordInput = WordFields & ({ wordText: string } | { wordA: string; wordB: string })
export type ManagedWord = WordInput & { id: number; wordLength?: number }

export interface WordFilters {
  keyword?: string
  category?: string
  enabled?: boolean
}

export interface ManagedGame {
  gameCode: GameCode
  gameName: string
  status: 'OPEN' | 'MAINTENANCE'
  sortWeight: number
  announcement: string
  maintenanceMsg: string
}

export interface AdminRoom {
  roomCode: string
  roomInstanceId: string
  roomName: string
  gameCode: GameCode
  gameName: string
  state: RoomState
  seatedNicknames: string[]
  spectatorCount: number
  aliveSeconds: number
}

interface RoomMonitor {
  rooms: AdminRoom[]
  roomCount: number
  onlineSessions: number
}

export interface AdminUser {
  userId: number
  username: string
  nickname: string
  avatarCode: string
  role: Exclude<Role, 'GUEST'>
  status: 'NORMAL' | 'BANNED'
  muteUntil: string | null
  banUntil: string | null
  banReason: string | null
  onlineState: PresenceState
  gameCode: GameCode | null
  gameName: string | null
  playingUndercover: boolean
  totalMatches: number
}

export interface UserFilters {
  keyword?: string
  status?: AdminUser['status']
  role?: AdminUser['role']
}

export type DurationType = '1H' | '24H' | '7D' | 'PERMANENT' | 'NONE'
export type Moderation = 'mute' | 'ban' | 'unban'
export type AuditAction =
  | 'WORD_CHANGE'
  | 'GAME_TOGGLE'
  | 'ROOM_FORCE_DISMISS'
  | 'USER_MUTE'
  | 'USER_BAN'
  | 'USER_UNBAN'
  | 'LEADERBOARD_REFRESH'

interface AuditEntry {
  id: number
  adminUserId: number
  adminUsername: string
  actionType: AuditAction
  targetType: string
  targetId: string
  reason: string
  detailJson: string | null
  createdAt: string
}

const PAGE_SIZE = 20

export function listWords(kind: WordKind, filters: WordFilters, page: number, signal: AbortSignal) {
  return requestData<PageResult<ManagedWord>>({
    url: `/admin/words/${kind}`,
    params: { ...filters, page, size: PAGE_SIZE },
    signal,
  })
}

export function saveWord(kind: WordKind, input: WordInput, id?: number) {
  return requestData<ManagedWord>({
    method: id == null ? 'POST' : 'PUT',
    url: `/admin/words/${kind}${id == null ? '' : '/' + id}`,
    data: input,
  })
}

export function deleteWord(kind: WordKind, id: number) {
  return requestData<null>({ method: 'DELETE', url: `/admin/words/${kind}/${id}` })
}

export function listManagedGames() {
  return requestData<ManagedGame[]>({ url: '/admin/games' })
}

export function updateManagedGame(game: ManagedGame) {
  return requestData<ManagedGame>({
    method: 'PUT',
    url: `/admin/games/${game.gameCode}`,
    data: {
      sortWeight: game.sortWeight,
      announcement: game.announcement,
      status: game.status,
      maintenanceMsg: game.maintenanceMsg,
    },
  })
}

export function monitorRooms() {
  return requestData<RoomMonitor>({ url: '/admin/rooms' })
}

export function dismissRoom(room: AdminRoom, reason: string) {
  return requestData<null>({
    method: 'POST',
    url: `/admin/rooms/${room.roomCode}/dismiss`,
    data: { reason, roomInstanceId: room.roomInstanceId },
  })
}

export function listUsers(filters: UserFilters, page: number, signal: AbortSignal) {
  return requestData<PageResult<AdminUser>>({
    url: '/admin/users',
    params: { ...filters, page, size: PAGE_SIZE },
    signal,
  })
}

export function moderateUser(userId: number, action: Moderation, reason: string, durationType?: DurationType) {
  return requestData<null>({
    method: 'POST',
    url: `/admin/users/${userId}/${action}`,
    data: { reason, durationType },
  })
}

export function listAuditLogs(page: number, signal: AbortSignal) {
  return requestData<PageResult<AuditEntry>>({
    url: '/admin/audit-logs',
    params: { page, size: PAGE_SIZE },
    signal,
  })
}

export function refreshLeaderboards() {
  return requestData<null>({ method: 'POST', url: '/admin/leaderboards/refresh' })
}
