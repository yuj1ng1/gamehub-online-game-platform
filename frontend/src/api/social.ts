import { requestData } from './http'
import type { GameCode, RoomAdmission } from './room'

export type PresenceState = 'OFFLINE' | 'LOBBY_IDLE' | 'ROOM_WAITING' | 'IN_GAME'
export type FriendDecision = 'ACCEPT' | 'REJECT'

export interface Friend {
  userId: number
  nickname: string
  avatarCode: string
  onlineState: PresenceState
  gameCode: GameCode | null
  gameName: string | null
}

export interface FriendRequest {
  requestId: number
  fromUserId: number
  fromNickname: string
  fromAvatarCode: string
  updatedAt: string
}

export interface FriendSearchResult {
  userId: number
  username: string
  nickname: string
  avatarCode: string
  relation: 'NONE' | 'PENDING' | 'ACCEPTED'
}

export interface RoomInvite {
  inviteToken: string
  roomCode: string
  gameCode: GameCode
  gameName: string
  fromNickname: string
  fromAvatarCode: string
  expiresAt: number
}

export const presenceLabels: Record<PresenceState, string> = {
  OFFLINE: '离线',
  LOBBY_IDLE: '大厅空闲',
  ROOM_WAITING: '房间等待中',
  IN_GAME: '对局中',
}

export function listFriends() {
  return requestData<Friend[]>({ url: '/friends' })
}

export function listFriendRequests() {
  return requestData<FriendRequest[]>({ url: '/friends/requests' })
}

export function searchFriend(keyword: string) {
  return requestData<FriendSearchResult | null>({
    url: '/friends/search',
    params: { keyword },
  })
}

export function requestFriend(targetUserId: number) {
  return requestData<{ requestId: number }>({
    method: 'POST',
    url: '/friends/requests',
    data: { targetUserId },
  })
}

export function handleFriendRequest(requestId: number, action: FriendDecision) {
  return requestData<null>({
    method: 'POST',
    url: `/friends/requests/${requestId}/handle`,
    data: { action },
  })
}

export function deleteFriend(userId: number) {
  return requestData<null>({ method: 'DELETE', url: `/friends/${userId}` })
}

export function sendRoomInvite(friendUserId: number) {
  return requestData<null>({
    method: 'POST',
    url: '/invites',
    data: { friendUserId },
  })
}

export function acceptRoomInvite(token: string) {
  return requestData<RoomAdmission>({
    method: 'POST',
    url: `/invites/${encodeURIComponent(token)}/accept`,
  })
}
