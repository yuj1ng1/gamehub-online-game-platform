import { defineStore } from 'pinia'
import { computed, shallowRef } from 'vue'

import type { ActiveSession, Profile, Role } from '../api/auth'

const STORAGE_KEY = 'juwan.session'
const roles: ReadonlySet<Role> = new Set(['GUEST', 'USER', 'ADMIN'])

function restore(): ActiveSession | null {
  try {
    const raw = window.sessionStorage.getItem(STORAGE_KEY)
    const value = raw ? JSON.parse(raw) as Partial<ActiveSession> : null
    if (
      !value ||
      typeof value.accessToken !== 'string' ||
      typeof value.actorId !== 'string' ||
      typeof value.nickname !== 'string' ||
      typeof value.avatarCode !== 'string' ||
      typeof value.expiresAt !== 'number' ||
      !value.role ||
      !roles.has(value.role)
    ) {
      return null
    }
    return value as ActiveSession
  } catch {
    return null
  }
}

/** 当前浏览器标签页的身份凭证和公开资料，刷新时恢复并由服务端复核。 */
export const useAuthStore = defineStore('auth', () => {
  const session = shallowRef(restore())
  const token = computed(() => session.value?.accessToken ?? null)
  const role = computed(() => session.value?.role ?? null)

  function setSession(value: ActiveSession | null) {
    session.value = value
    try {
      if (value) {
        window.sessionStorage.setItem(STORAGE_KEY, JSON.stringify(value))
      } else {
        window.sessionStorage.removeItem(STORAGE_KEY)
      }
    } catch {
      // 不可用的存储不会影响当前页已建立的内存会话。
    }
  }

  function applyProfile(profile: Profile) {
    if (session.value?.actorId === profile.actorId) {
      setSession({
        ...session.value,
        nickname: profile.nickname,
        avatarCode: profile.avatarCode,
        muteUntil: profile.muteUntil,
      })
    }
  }

  return {
    session,
    token,
    role,
    setSession,
    applyProfile,
  }
})
