import { requestData } from './http'

export type GameCode = 'GOMOKU' | 'DRAW_GUESS' | 'UNDERCOVER' | 'MINESWEEPER'
export type RoomState = 'WAITING' | 'READY' | 'PLAYING' | 'SETTLING' | 'DESTROYED'
export type RoomFilter = 'WAITING' | 'PLAYING'

export interface RuleConfig {
  stepLimitSec?: 30 | 45 | 60
  maxRounds?: 1 | 2 | 3 | null
  undercoverCount?: 1 | 2
  enableBlankRole?: boolean
  difficulty?: 'BEGINNER' | 'INTERMEDIATE'
}

export interface GameSummary {
  gameCode: GameCode
  gameName: string
  minPlayers: number
  maxPlayers: number
  status: 'OPEN' | 'MAINTENANCE'
  defaultConfig: RuleConfig & { maxPlayers?: number }
  announcement: string
  maintenanceMsg: string
}

export interface RoomRules {
  roomName: string
  allowSpectate: boolean
  maxPlayers: number
  ruleConfig: RuleConfig
}

export interface CreateRoomInput extends RoomRules {
  gameCode: GameCode
  isPrivate: boolean
  roomPassword?: string
}

export interface RoomSummary extends RoomRules {
  roomCode: string
  gameCode: GameCode
  state: RoomState
  seatedCount: number
  spectatorCount: number
  canSpectate: boolean
  hostNickname: string | null
}

export interface RoomAdmission {
  roomCode: string
  roomInstanceId: string
  seatNo: number
}

export interface CurrentRoom {
  roomCode: string
  seatRole: 'SEATED' | 'SPECTATING'
  roomState: RoomState
}

export function listGames() {
  return requestData<GameSummary[]>({ url: '/games' })
}

export function listRooms(gameCode?: GameCode, state?: RoomFilter, signal?: AbortSignal) {
  return requestData<RoomSummary[]>({
    url: '/rooms',
    params: { gameCode, state },
    signal,
  })
}

export function createRoom(input: CreateRoomInput) {
  return requestData<RoomAdmission>({
    method: 'POST',
    url: '/rooms',
    data: input,
  })
}

export function enterRoom(roomCode: string, mode: 'join' | 'spectate', password?: string) {
  return requestData<RoomAdmission>({
    method: 'POST',
    url: '/rooms/' + encodeURIComponent(roomCode) + '/' + mode,
    data: password === undefined ? {} : { password },
  })
}

export function getCurrentRoom() {
  return requestData<CurrentRoom | null>({ url: '/rooms/current' })
}
