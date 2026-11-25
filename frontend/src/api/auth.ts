import { requestData } from './http'

export type Role = 'GUEST' | 'USER' | 'ADMIN'

export interface BanDetails {
  banReason: string | null
  banUntil: string | null
}

export interface GuestInput {
  nickname: string
  avatarCode: string
}

export interface LoginInput {
  username: string
  password: string
}

export interface RegisterInput extends LoginInput, GuestInput {}

export interface ActiveSession extends GuestInput {
  actorId: string
  role: Role
  accessToken: string
  expiresAt: number
  muteUntil: string | null
  activeRoomCode: string | null
}

export interface Profile extends GuestInput {
  actorId: string
  userId: number
  username: string
  role: Exclude<Role, 'GUEST'>
  muteUntil: string | null
}

export function enterAsGuest(input: GuestInput) {
  return requestData<ActiveSession>({
    method: 'POST',
    url: '/auth/guest',
    data: input,
  })
}

export function login(input: LoginInput) {
  return requestData<ActiveSession>({
    method: 'POST',
    url: '/auth/login',
    data: input,
  })
}

export function register(input: RegisterInput) {
  return requestData<null>({
    method: 'POST',
    url: '/auth/register',
    data: input,
  })
}

export function logout() {
  return requestData<null>({
    method: 'POST',
    url: '/auth/logout',
  })
}

export function getProfile() {
  return requestData<Profile>({ url: '/users/me' })
}

export function updateProfile(input: Partial<GuestInput>) {
  return requestData<Profile>({
    method: 'PATCH',
    url: '/users/me',
    data: input,
  })
}

export function changePassword(oldPassword: string, newPassword: string) {
  return requestData<null>({
    method: 'PUT',
    url: '/users/me/password',
    data: { oldPassword, newPassword },
  })
}
